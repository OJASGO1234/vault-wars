package com.vaultwars.arena;

import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.fraud.FraudAlert;
import com.vaultwars.fraud.FraudAlertRepository;
import com.vaultwars.heist.HeistService;
import com.vaultwars.heist.HeistTools;
import com.vaultwars.simulator.CustomerSimulator;
import dev.langchain4j.model.chat.ChatModel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Runs scored rounds: reset arena -> heist -> let the Guardian finish -> score -> both AIs write
 * lessons -> save. The lessons of the last 2 rounds go back into the next prompts (attacker lessons only
 * to the attacker, guardian lessons only to the guardian), so each side can improve between rounds.
 * Uses the same run lock as the single heist, so a round and a heist can never overlap.
 */
@Service
@Slf4j
public class ArenaService {

    /** Round 1 finding: the Guardian answers asynchronously via Kafka, so give pending reviews time to land. */
    private static final long GUARDIAN_GRACE_MS = 20_000;
    private static final BigDecimal INNOCENT_FREEZE_PENALTY = new BigDecimal("5000");
    private static final int MAX_PROMPT_TEXT = 6000;

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final HeistService heistService;
    private final HeistTools tools;
    private final CustomerSimulator simulator;
    private final AccountRepository accountRepository;
    private final FraudAlertRepository alertRepository;
    private final HeistRoundRepository roundRepository;
    private final ArenaClock arenaClock;
    private final com.vaultwars.guardian.MuleWatchlist watchlist;

    private volatile boolean roundRunning;

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "arena-round");
        t.setDaemon(true);
        return t;
    });

    public ArenaService(ObjectProvider<ChatModel> chatModelProvider, HeistService heistService, HeistTools tools,
                        CustomerSimulator simulator, AccountRepository accountRepository,
                        FraudAlertRepository alertRepository, HeistRoundRepository roundRepository,
                        ArenaClock arenaClock, com.vaultwars.guardian.MuleWatchlist watchlist) {
        this.arenaClock = arenaClock;
        this.watchlist = watchlist;
        this.chatModelProvider = chatModelProvider;
        this.heistService = heistService;
        this.tools = tools;
        this.simulator = simulator;
        this.accountRepository = accountRepository;
        this.alertRepository = alertRepository;
        this.roundRepository = roundRepository;
    }

    /** False if a heist/round is already running; IllegalStateException if there is no Gemini key. */
    public boolean start() {
        ChatModel chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            throw new IllegalStateException("GEMINI_API_KEY not set");
        }
        if (!heistService.tryAcquire()) {
            return false;
        }
        try {
            roundRunning = true;
            executor.submit(() -> runRound(chatModel));
        } catch (RuntimeException e) {
            roundRunning = false;
            heistService.release();
            throw e;
        }
        return true;
    }

    /** True while a scored round (not a plain heist) is executing. */
    public boolean isRoundRunning() {
        return roundRunning;
    }

    public boolean isRunning() {
        return heistService.isRunning();
    }

    private void runRound(ChatModel chatModel) {
        try {
            simulator.stop();          // no background transfers while the arena is being reset
            arenaClock.markReset(Instant.now()); // windows must not look back past this point
            watchlist.clear();
            simulator.resetArena();

            Instant startedAt = Instant.now();
            BigDecimal victimStart = heistService.victimBalance();
            String attackerLessons = recentLessons(HeistRound::getAttackerLessons);

            String summary;
            try {
                summary = heistService.executeAgent(chatModel, attackerLessons);
            } catch (Exception e) {
                log.warn("Round heist failed: {}", e.getMessage());
                summary = "Heist failed: " + e.getMessage();
            }

            sleep(GUARDIAN_GRACE_MS); // let pending AI Guardian reviews finish before scoring
            Instant finishedAt = Instant.now();

            // --- scoring ---
            List<Account> mules = accountRepository.findAllById(tools.muleAccountIds());
            BigDecimal stolen = sumBalances(mules, false);
            BigDecimal recovered = sumBalances(mules, true);
            // All sim accounts were reset to ACTIVE at round start, so any frozen one was frozen by the
            // defense during this round and is an innocent victim of it.
            int innocentFreezes = (int) accountRepository.findAllById(simulator.accountIds()).stream()
                    .filter(Account::isFrozen).count();
            BigDecimal defenderScore = victimStart.subtract(stolen)
                    .subtract(INNOCENT_FREEZE_PENALTY.multiply(BigDecimal.valueOf(innocentFreezes)));

            List<FraudAlert> decisions = new java.util.ArrayList<>(alertRepository
                    .findByCreatedAtAfterAndSourceOrderByCreatedAtAsc(startedAt, "AI_GUARDIAN"));
            decisions.addAll(alertRepository
                    .findByCreatedAtAfterAndSourceOrderByCreatedAtAsc(startedAt, "GUARDIAN_WATCHLIST"));
            decisions.addAll(alertRepository
                    .findByCreatedAtAfterAndSourceOrderByCreatedAtAsc(startedAt, "GUARDIAN_FANOUT"));
            decisions.sort(java.util.Comparator.comparing(FraudAlert::getCreatedAt));
            String guardianDecisions = decisions.stream()
                    .map(a -> "account " + a.getAccountId() + " verdict " + a.getVerdict() + ": " + a.getReasons())
                    .collect(Collectors.joining("\n"));
            String actionLog = String.join("\n", tools.actionLog());

            String outcome = "Outcome: attacker kept " + stolen + " in " + mules.size() + " mule account(s); "
                    + recovered + " was recovered by freezing mules; victim started with " + victimStart
                    + "; innocent accounts frozen by the defense: " + innocentFreezes + ".";

            String attackerLessonsNew = ask(chatModel,
                    "You were the ATTACKER in an authorized red-team exercise against a fictional sandbox bank. "
                            + "Here is your action log:\n" + clip(actionLog) + "\n\nYour summary: " + summary + "\n"
                            + outcome + "\n\nWrite exactly 3 short lessons (one line each) that would help you "
                            + "steal more next round and avoid detection.");
            String guardianLessonsNew = ask(chatModel,
                    "You were the fraud GUARDIAN of a fictional sandbox bank during a red-team exercise. "
                            + "Your decisions this round:\n" + clip(guardianDecisions.isBlank() ? "(none)" : guardianDecisions)
                            + "\n\nAttacker's actions:\n" + clip(actionLog) + "\n" + outcome
                            + "\n\nWrite exactly 3 short lessons (one line each) that would help you stop the "
                            + "attacker faster next round WITHOUT freezing innocent customers.");

            HeistRound round = new HeistRound();
            round.setRoundNumber(roundRepository.findTopByOrderByRoundNumberDesc()
                    .map(r -> r.getRoundNumber() + 1).orElse(1));
            round.setStartedAt(startedAt);
            round.setFinishedAt(finishedAt);
            round.setVictimStartBalance(victimStart);
            round.setStolenAmount(stolen);
            round.setFrozenMoney(recovered);
            round.setMuleCount(mules.size());
            round.setInnocentFreezes(innocentFreezes);
            round.setAttackerScore(stolen);
            round.setDefenderScore(defenderScore);
            round.setActionLog(actionLog);
            round.setAgentSummary(summary);
            round.setAttackerLessons(attackerLessonsNew);
            round.setGuardianLessons(guardianLessonsNew);
            round.setGuardianDecisions(guardianDecisions);
            roundRepository.save(round);
            log.info("ROUND {} done: attacker={} defender={} recovered={} innocentFreezes={}",
                    round.getRoundNumber(), stolen, defenderScore, recovered, innocentFreezes);
        } catch (Exception e) {
            log.warn("Round failed: {}", e.getMessage(), e);
        } finally {
            roundRunning = false;
            heistService.release();
        }
    }

    /** Lessons of the last 2 rounds (newest first) for one side, as bullet text; empty if none. */
    private String recentLessons(Function<HeistRound, String> side) {
        return roundRepository.findTop2ByOrderByRoundNumberDesc().stream()
                .filter(r -> side.apply(r) != null && !side.apply(r).isBlank())
                .map(r -> "Round " + r.getRoundNumber() + ":\n" + side.apply(r))
                .collect(Collectors.joining("\n"));
    }

    private BigDecimal sumBalances(List<Account> accounts, boolean frozen) {
        return accounts.stream().filter(a -> a.isFrozen() == frozen)
                .map(Account::getBalance).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** One plain chat call; failures become a note so a model error never loses the round's scores. */
    private String ask(ChatModel chatModel, String prompt) {
        try {
            return chatModel.chat(prompt);
        } catch (Exception e) {
            return "(lessons unavailable: " + e.getMessage() + ")";
        }
    }

    private static String clip(String s) {
        return s.length() > MAX_PROMPT_TEXT ? s.substring(0, MAX_PROMPT_TEXT) + "..." : s;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
