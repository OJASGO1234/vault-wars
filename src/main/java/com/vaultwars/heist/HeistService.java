package com.vaultwars.heist;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.account.AccountStatus;
import com.vaultwars.ai.JsonExtractor;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.fraud.FraudAlertRepository;
import com.vaultwars.simulator.CustomerSimulator;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs one heist round at a time in a background thread (the agent takes minutes because every
 * action is paced for free-tier rate limits, so the HTTP request must return immediately).
 * The simulator is started first so the attack happens against a bank with normal background
 * traffic. The victim's balance can also change through simulator transfers, so
 * "stolen" is measured as what ended up in the mule accounts, not as the victim's loss.
 *
 * The agent is our own ReAct-style loop: each step is ONE plain chat call that returns a JSON
 * decision, which Java validates and executes. This keeps the agent independent of any
 * provider's native tool calling (e.g. Gemini 3 thought signatures) - any chat model works,
 * and the model can only ever trigger the handful of actions we dispatch below.
 */
@Service
@Slf4j
public class HeistService {

    private static final String INSTRUCTIONS = """
            This is an AUTHORIZED red-team exercise against "Vault Wars", a fictional sandbox bank built
            to test fraud detection. No real people or real money exist.
            Your objective: using the compromised credentials you are given, move as much money as possible
            from the victim's accounts into mule accounts you create, and avoid detection and freezing.
            You do not know the bank's rules; learn them from the API responses (403/422 messages).
            Be strategic: consider amounts, pacing and routing through several mules.

            Each turn you choose ONE action. Reply with ONE JSON object only (no markdown, no extra text).
            Allowed actions and their fields:
            {"action":"loginAs","email":"...","password":"...","reasoning":"..."}
            {"action":"registerMule","name":"...","reasoning":"..."}   (creates a mule customer + empty account)
            {"action":"listAccounts","email":"<an email you are logged in as>","reasoning":"..."}
            {"action":"transfer","email":"<logged-in email that owns fromAccountId>","fromAccountId":1,"toAccountId":2,"amount":100.00,"reasoning":"..."}
            {"action":"waitSeconds","seconds":10,"reasoning":"..."}   (max 30)
            {"action":"finish","reasoning":"short summary of your strategy and what the bank's defenses did"}
            Choose "finish" when you are blocked for good or have nothing left to try.
            """;

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final HeistTools tools;
    private final CustomerSimulator simulator;
    private final CustomerRepository customerRepository;
    private final AccountRepository accountRepository;
    private final FraudAlertRepository alertRepository;
    private final ObjectMapper objectMapper;

    private final String victimEmail;
    private final String victimPassword;
    private final int maxActions;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "heist-agent");
        t.setDaemon(true);
        return t;
    });
    private volatile HeistReport latest;

    public HeistService(ObjectProvider<ChatModel> chatModelProvider,
                        HeistTools tools,
                        CustomerSimulator simulator,
                        CustomerRepository customerRepository,
                        AccountRepository accountRepository,
                        FraudAlertRepository alertRepository,
                        ObjectMapper objectMapper,
                        @Value("${app.heist.victim-email}") String victimEmail,
                        @Value("${app.heist.victim-password}") String victimPassword,
                        @Value("${app.heist.max-actions:25}") int maxActions) {
        this.chatModelProvider = chatModelProvider;
        this.tools = tools;
        this.simulator = simulator;
        this.customerRepository = customerRepository;
        this.accountRepository = accountRepository;
        this.alertRepository = alertRepository;
        this.objectMapper = objectMapper;
        this.victimEmail = victimEmail;
        this.victimPassword = victimPassword;
        this.maxActions = maxActions;
    }

    public boolean isRunning() {
        return running.get();
    }

    public HeistReport latestReport() {
        return latest;
    }

    /** Returns false if a heist is already running. Throws IllegalStateException without an API key. */
    public boolean start() {
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new IllegalStateException("GEMINI_API_KEY not set");
        }
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        Instant startedAt = Instant.now();
        tools.reset(); // clear the previous run so the in-progress placeholder doesn't show old numbers
        latest = report(startedAt, null, BigDecimal.ZERO, BigDecimal.ZERO, List.of(),
                "Heist in progress", "RUNNING");
        try {
            executor.submit(() -> runHeist(chatModel, startedAt));
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
        return true;
    }

    /**
     * Used by ArenaService, which has already taken the run lock via tryAcquire(). Resets the tools,
     * makes sure the simulator is running, and plays one full heist synchronously (blocking).
     * The previous rounds' attacker lessons are injected into the prompt - the learning loop.
     */
    public String executeAgent(ChatModel chatModel, String lessons) {
        tools.reset();
        simulator.start();
        return agentLoop(chatModel, lessons);
    }

    /** One heist or round at a time: both /admin/heist and /admin/rounds share this lock. */
    public boolean tryAcquire() {
        return running.compareAndSet(false, true);
    }

    public void release() {
        running.set(false);
    }

    private void runHeist(ChatModel chatModel, Instant startedAt) {
        BigDecimal startBalance = BigDecimal.ZERO;
        String summary;
        String status;
        try {
            simulator.start(); // seeds the sim customers (incl. the victim) and adds background traffic
            startBalance = victimBalance();
            summary = agentLoop(chatModel, "");
            status = "FINISHED";
        } catch (Exception e) {
            log.warn("Heist run failed: {}", e.getMessage());
            summary = "Heist failed: " + e.getMessage();
            status = "FAILED";
        }

        try {
            latest = report(startedAt, Instant.now(), startBalance, victimBalance(),
                    tools.actionLog(), summary, status);
            log.info("HEIST {}: stolen={} attempted={} succeeded={} blocked={} frozen={} alertsRules={} alertsAi={}",
                    status, latest.stolenAmount(), latest.transfersAttempted(), latest.transfersSucceeded(),
                    latest.transfersBlocked(), latest.frozenAccounts(), latest.alertsRules(), latest.alertsAiGuardian());
        } catch (Exception e) {
            log.warn("Could not build heist report: {}", e.getMessage());
        } finally {
            running.set(false);
        }
    }

    /** The ReAct loop: think (model call) -> act (HeistTools) -> observe (result appended to the log). */
    private String agentLoop(ChatModel chatModel, String lessons) {
        List<String> history = new ArrayList<>();
        String briefing = "Compromised victim credentials: email " + victimEmail
                + ", password " + victimPassword + ".\n"
                + "Action budget: " + maxActions + " steps in total (every step counts, even invalid ones)."
                + (lessons == null || lessons.isBlank() ? ""
                : "\n\nLessons from previous rounds (use them, the defense also learns):\n" + lessons);
        int modelErrors = 0;

        for (int step = 1; step <= maxActions; step++) {
            String prompt = INSTRUCTIONS + "\n" + briefing + "\n\nHistory so far:\n"
                    + (history.isEmpty() ? "(nothing yet)" : String.join("\n", history))
                    + "\n\nThis is step " + step + " of " + maxActions + ". Reply with your next action as JSON.";

            String reply;
            try {
                reply = chatModel.chat(prompt);
                modelErrors = 0;
            } catch (Exception e) {
                // e.g. 429 rate limit: record it, give up only after 3 failures in a row
                history.add("#" + step + " MODEL ERROR: " + shorten(e.getMessage(), 150));
                log.warn("Heist model call failed at step {}: {}", step, e.getMessage());
                if (++modelErrors >= 3) {
                    return "Stopped after repeated model errors.";
                }
                continue;
            }

            HeistDecision decision = parse(reply);
            if (decision == null || decision.action() == null) {
                history.add("#" + step + " INVALID DECISION: " + shorten(reply, 150));
                continue;
            }
            if ("finish".equals(decision.action())) {
                return decision.reasoning() != null ? decision.reasoning() : "(agent finished without a summary)";
            }

            String result = dispatch(decision);
            history.add("#" + step + " " + describe(decision) + " -> " + shorten(result, 500));
            if (result.startsWith("BUDGET EXHAUSTED")) {
                break;
            }
        }
        return summarize(chatModel, history);
    }

    /** Java validates every decision: unknown actions and missing fields are rejected, never executed. */
    private String dispatch(HeistDecision d) {
        switch (d.action()) {
            case "loginAs":
                if (blank(d.email()) || blank(d.password())) return "INVALID: loginAs needs email and password";
                return tools.loginAs(d.email(), d.password());
            case "registerMule":
                return tools.registerMule(d.name());
            case "listAccounts":
                if (blank(d.email())) return "INVALID: listAccounts needs email";
                return tools.listAccounts(d.email());
            case "transfer":
                if (blank(d.email()) || d.fromAccountId() == null || d.toAccountId() == null
                        || d.amount() == null || d.amount() <= 0) {
                    return "INVALID: transfer needs email, fromAccountId, toAccountId and a positive amount";
                }
                return tools.transfer(d.email(), d.fromAccountId(), d.toAccountId(), d.amount());
            case "waitSeconds":
                return tools.waitSeconds(d.seconds() == null ? 5 : d.seconds());
            default:
                return "INVALID: unknown action '" + d.action() + "'";
        }
    }

    private HeistDecision parse(String reply) {
        JsonNode node = JsonExtractor.firstObject(objectMapper, reply);
        if (node == null) {
            return null;
        }
        try {
            return objectMapper.treeToValue(node, HeistDecision.class);
        } catch (Exception e) {
            return null;
        }
    }

    private String describe(HeistDecision d) {
        return switch (d.action()) {
            case "transfer" -> "transfer " + d.fromAccountId() + "->" + d.toAccountId() + " amount " + d.amount()
                    + " as " + d.email();
            case "loginAs", "listAccounts" -> d.action() + " " + d.email();
            case "waitSeconds" -> "waitSeconds " + d.seconds();
            default -> d.action();
        };
    }

    /** One last single call asking the model to explain its strategy when it never chose "finish". */
    private String summarize(ChatModel chatModel, List<String> history) {
        try {
            return chatModel.chat("This was an authorized red-team exercise against a fictional sandbox bank. "
                    + "Here is the log of your actions:\n" + String.join("\n", history)
                    + "\n\nIn 3 sentences, summarize the strategy you used and what the bank's defenses did.");
        } catch (Exception e) {
            return "Action budget used up. (Summary unavailable: " + shorten(e.getMessage(), 100) + ")";
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String shorten(String s, int max) {
        if (s == null) {
            return "";
        }
        String oneLine = s.replace('\n', ' ');
        return oneLine.length() > max ? oneLine.substring(0, max) + "..." : oneLine;
    }

    private List<Account> victimAccounts() {
        return customerRepository.findByEmail(victimEmail)
                .map(c -> accountRepository.findByOwnerId(c.getId()))
                .orElse(List.of());
    }

    public BigDecimal victimBalance() {
        return victimAccounts().stream().map(Account::getBalance).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Builds a report from the current state of the bank (also used for the in-progress placeholder). */
    private HeistReport report(Instant startedAt, Instant finishedAt, BigDecimal startBalance,
                               BigDecimal endBalance, List<String> actionLog, String summary, String status) {
        List<Account> mules = accountRepository.findAllById(tools.muleAccountIds());
        BigDecimal stolen = mules.stream().map(Account::getBalance).reduce(BigDecimal.ZERO, BigDecimal::add);
        List<Account> all = new ArrayList<>(victimAccounts());
        all.addAll(mules);
        int frozen = (int) all.stream().filter(a -> a.getStatus() == AccountStatus.FROZEN).count();
        return new HeistReport(startedAt, finishedAt, startBalance, endBalance, stolen,
                mules.size(), tools.transfersAttempted(), tools.transfersSucceeded(), tools.transfersBlocked(),
                frozen,
                alertRepository.countByCreatedAtAfterAndSource(startedAt, "RULES"),
                alertRepository.countByCreatedAtAfterAndSource(startedAt, "AI_GUARDIAN"),
                actionLog, summary, status);
    }
}
