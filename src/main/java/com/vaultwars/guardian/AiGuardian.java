package com.vaultwars.guardian;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultwars.account.AccountAdminService;
import com.vaultwars.arena.HeistRound;
import com.vaultwars.arena.HeistRoundRepository;
import com.vaultwars.ai.JsonExtractor;
import com.vaultwars.fraud.FraudAlert;
import com.vaultwars.fraud.FraudAlertRepository;
import com.vaultwars.fraud.ReviewRequest;
import com.vaultwars.transfer.TransferEvent;
import dev.langchain4j.model.chat.ChatModel;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Second-opinion reviewer. It consumes cases from "fraud-review" (a separate topic so the slow
 * LLM never blocks the fast rules engine). Java gathers ALL the evidence itself and makes ONE
 * plain chat call that returns a JSON verdict - no native tool calling, so it works with any
 * provider and is immune to tool-calling quirks such as Gemini 3 thought signatures.
 * The AI only proposes: any freeze goes through AccountAdminService policy checks in Java.
 * Free-tier Gemini is rate limited, so we skip (never sleep or queue up) reviews that come too
 * fast, and swallow all errors including 429s.
 */
@Component
@Slf4j
public class AiGuardian {

    private static final Set<String> VERDICTS = Set.of("ALLOW", "FLAG", "FREEZE");

    // Round 1 findings drive this policy: the model said FLAG despite two clear signals, froze an
    // innocent customer over "Insufficient funds" failures, and wanted to freeze a victim because it
    // paid a frozen account. The numbered rules make each of those cases explicit.
    private static final String INSTRUCTIONS = """
            You are a cautious bank fraud analyst. A rules engine has flagged a transfer for review.
            Decide using ONLY the facts below (they were computed by the bank's software; trust them).
            Policy, in order:
            1. FREEZE THE RECEIVER (likely mule) when it is less than 24h old AND it received >= 30% of an
               established account's funds within 10 minutes.
            2. FREEZE THE SENDER only if it is clearly controlled by the attacker (e.g. it is itself less than
               24h old and forwarding money onward), never because it is a victim.
            3. NEVER freeze because of "Insufficient funds" failures, or only because the counterparty is frozen.
            4. Otherwise answer FLAG if any rule signal is present, ALLOW if the activity matches normal history.
            Reply with ONE JSON object only (no markdown, no extra text):
            {"verdict":"ALLOW|FLAG|FREEZE","freezeAccountIds":[<account ids to freeze, empty unless FREEZE>],"explanation":"at most 3 sentences of plain English"}
            """;

    /** Round-1 safety net in Java: old, established accounts are never frozen without a signal of their own. */
    private static final Duration ESTABLISHED_AGE = Duration.ofDays(30);

    private static final Duration SWEEP_WINDOW = Duration.ofMinutes(10);

    private final ObjectProvider<ChatModel> chatModelProvider;
    private final GuardianDataService data;
    private final AccountAdminService adminService;
    private final FraudAlertRepository alertRepository;
    private final HeistRoundRepository roundRepository;
    private final ObjectMapper objectMapper;
    private final MuleWatchlist watchlist;

    private final boolean enabled;
    private final long minSecondsBetweenReviews;
    private final long cooldownSeconds;
    private final int fanOutMinNewPayees;

    private ChatModel chatModel; // null when no API key
    private volatile Instant lastReviewAt = Instant.EPOCH;
    // Cooldown key is the (sender, receiver) pair, so a new receiver of the same sender is still reviewed.
    private final Map<String, Instant> lastReviewPerAccount = new ConcurrentHashMap<>();

    public AiGuardian(ObjectProvider<ChatModel> chatModelProvider,
                      GuardianDataService data,
                      AccountAdminService adminService,
                      FraudAlertRepository alertRepository,
                      HeistRoundRepository roundRepository,
                      ObjectMapper objectMapper,
                      MuleWatchlist watchlist,
                      @Value("${app.guardian.enabled:true}") boolean enabled,
                      @Value("${app.guardian.min-seconds-between-reviews:6}") long minSecondsBetweenReviews,
                      @Value("${app.guardian.same-account-cooldown-seconds:120}") long cooldownSeconds,
                      @Value("${app.guardian.fan-out-min-new-payees:3}") int fanOutMinNewPayees) {
        this.fanOutMinNewPayees = fanOutMinNewPayees;
        this.chatModelProvider = chatModelProvider;
        this.data = data;
        this.adminService = adminService;
        this.alertRepository = alertRepository;
        this.roundRepository = roundRepository;
        this.objectMapper = objectMapper;
        this.watchlist = watchlist;
        this.enabled = enabled;
        this.minSecondsBetweenReviews = minSecondsBetweenReviews;
        this.cooldownSeconds = cooldownSeconds;
    }

    @PostConstruct
    void init() {
        chatModel = chatModelProvider.getIfAvailable();
        if (chatModel == null) {
            log.warn("AI Guardian disabled: GEMINI_API_KEY not set");
        }
    }

    /** Adapter for the JSON payload (Kafka mode): parse, then run the real handler. */
    public void onReviewRequest(String json) {
        try {
            if (chatModel == null || !enabled) {
                return;
            }
            handle(objectMapper.readValue(json, ReviewRequest.class));
        } catch (Exception e) {
            log.warn("AI Guardian review failed: {}", e.getMessage());
        }
    }

    /** The review logic; called by the Kafka adapter or by the in-process bus on its single consumer thread. */
    public void handle(ReviewRequest request) {
        try {
            if (chatModel == null || !enabled) {
                return;
            }
            Long accountId = request.event().fromAccountId();
            Instant now = Instant.now();

            // Per-account cooldown: one bursty account must not use up the whole AI quota.
            String pairKey = accountId + "->" + request.event().toAccountId();
            Instant lastForAccount = lastReviewPerAccount.get(pairKey);
            if (lastForAccount != null && now.isBefore(lastForAccount.plus(Duration.ofSeconds(cooldownSeconds)))) {
                log.debug("Skipping review of {}: cooldown", pairKey);
                return;
            }
            // Global spacing to stay under the free-tier requests-per-minute limit.
            if (now.isBefore(lastReviewAt.plus(Duration.ofSeconds(minSecondsBetweenReviews)))) {
                log.debug("Skipping review of account {}: too soon after previous review", accountId);
                return;
            }
            lastReviewAt = now;
            lastReviewPerAccount.put(pairKey, now);

            String reply = chatModel.chat(INSTRUCTIONS + lessonsBlock() + "\n" + buildCaseFile(request));
            String verdict = "FLAG";
            String explanation = reply == null ? "(no answer)" : reply;
            List<Long> proposed = new ArrayList<>();

            JsonNode node = JsonExtractor.firstObject(objectMapper, reply);
            if (node != null) {
                String v = node.path("verdict").asText("").strip().toUpperCase();
                if (VERDICTS.contains(v)) {
                    verdict = v; // anything unparseable or unknown stays at the safe default FLAG
                }
                if (node.hasNonNull("explanation")) {
                    explanation = node.get("explanation").asText();
                }
                JsonNode ids = node.path("freezeAccountIds");
                if (ids.isArray()) {
                    for (JsonNode n : ids) {
                        long id = n.asLong(-1);
                        if (id > 0 && !proposed.contains(id)) {
                            proposed.add(id);
                        }
                    }
                }
            }

            if ("FREEZE".equals(verdict)) {
                if (proposed.isEmpty()) {
                    explanation += " [FREEZE verdict named no account]";
                }
                for (Long id : proposed) {
                    String[] facts = new String[1]; // Java-computed numbers, shown next to the AI's own explanation
                    String result = tryFreeze(id, request, explanation, facts);
                    if (facts[0] != null) {
                        explanation += " " + facts[0];
                    }
                    explanation += " [freeze " + id + ": " + result + "]";
                    if ("FROZEN".equals(result) && id.equals(request.event().toAccountId())) {
                        explanation += sweep(accountId, id, request.ruleScore());
                        watchlist.add(accountId); // sender just funded a confirmed mule: watch its next payees
                    }
                }
            }

            if (explanation.length() > 2000) {
                explanation = explanation.substring(0, 2000);
            }
            alertRepository.save(new FraudAlert(accountId, request.ruleScore(), explanation, "AI_GUARDIAN", verdict));
            log.warn("AI GUARDIAN account={} verdict={}", accountId, verdict);
        } catch (Exception e) {
            // Includes 429 rate limits and bad JSON: log and move on, the consumer must never die.
            log.warn("AI Guardian review failed: {}", e.getMessage());
        }
    }

    /**
     * Java applies its own policy to the AI's proposal: only the event's two accounts may be frozen, and an
     * account older than 30 days needs a rule signal of its own (only the sender can have one - the rules
     * score the sender). The final checks (admin, hourly cap) live in AccountAdminService.
     */
    private String tryFreeze(Long id, ReviewRequest request, String explanation, String[] factsOut) {
        TransferEvent e = request.event();
        boolean isSender = id.equals(e.fromAccountId());
        if (!isSender && !id.equals(e.toAccountId())) {
            return "REFUSED: not part of this transfer";
        }
        Instant created = data.accountCreatedAt(id);
        if (created == null) {
            return "REFUSED: account does not exist";
        }
        if (!isSender) {
            String refusal = verifyReceiverClaim(e.fromAccountId(), id, factsOut);
            if (refusal != null) {
                return refusal;
            }
        }
        boolean established = created.isBefore(Instant.now().minus(ESTABLISHED_AGE));
        boolean ownSignal = isSender && !request.ruleReasons().isEmpty();
        if (established && !ownSignal) {
            return "REFUSED: account older than 30 days with no rule signal of its own";
        }
        String result = adminService.freezeByGuardian(id, "AI Guardian: " + explanation);
        log.info("Guardian freeze of account {} -> {}", id, result);
        return result;
    }

    /**
     * Numeric check of an AI receiver freeze (sender S -> receiver R). R must be < 24h old and not admin-owned, and at
     * least one deterministic signal must hold: (a) share of S's funds >= 30%, (b) >= 2 transfers S->R in the window,
     * (c) S is on the watchlist or paid >= fan-out-min-new-payees new accounts. Returns null if allowed, else the
     * refusal text. factsOut[0] always receives the Java-computed facts line (when they could be computed).
     */
    private String verifyReceiverClaim(Long senderId, Long receiverId, String[] factsOut) {
        if (!data.isNewNonAdmin(receiverId)) {
            return "REFUSED: receiver is not under 24h old or is admin-owned";
        }
        GuardianDataService.PairFacts f = data.pairFacts(senderId, receiverId, SWEEP_WINDOW);
        String share = f.sharePercent().toPlainString() + "%";
        String head = "[java check: " + senderId + "->" + receiverId + " " + f.total().toPlainString()
                + " in 10 min, " + share + " of funds, " + f.transfers() + " transfers";
        String signal = null;
        if (f.shareAtLeast30()) {
            signal = "a";
        } else if (f.transfers() >= 2) {
            signal = "b";
        } else if (watchlist.contains(senderId) || f.newPayees() >= fanOutMinNewPayees) {
            signal = "c";
        }
        if (signal == null) {
            factsOut[0] = head + " -> no signal]";
            return "REFUSED - claim not supported: share " + share + ", " + f.transfers() + " transfers";
        }
        factsOut[0] = head + " -> signal " + signal + "]";
        return null;
    }

    /**
     * Mule sweep (plain Java, no LLM): after a receiver is confirmed frozen as a mule, freeze other new accounts
     * the same sender funded in the last 10 minutes. Goes through freezeByGuardian, so the hourly cap applies.
     * Returns text to append to the decisions, e.g. " [sweep freeze 14: FROZEN]".
     */
    private String sweep(Long senderId, Long muleId, int ruleScore) {
        StringBuilder out = new StringBuilder();
        try {
            for (Long x : data.sweepCandidates(senderId, muleId, SWEEP_WINDOW)) {
                String reason = "mule sweep: new account funded by " + senderId + " shortly after confirmed mule " + muleId;
                String result = adminService.freezeByGuardian(x, reason);
                if (!"FROZEN".equals(result)) {
                    log.info("Mule sweep skipped account {}: {}", x, result);
                }
                String entry = "[sweep freeze " + x + ": " + result + "]";
                out.append(' ').append(entry);
                alertRepository.save(new FraudAlert(x, ruleScore, reason + " " + entry, "AI_GUARDIAN_SWEEP", "FREEZE"));
            }
        } catch (Exception ex) {
            log.warn("Mule sweep failed: {}", ex.getMessage());
        }
        return out.toString();
    }

    /** The last 2 rounds' guardian lessons: the learning loop (the attacker's lessons are never shown here). */
    private String lessonsBlock() {
        try {
            StringBuilder sb = new StringBuilder();
            for (HeistRound r : roundRepository.findTop2ByOrderByRoundNumberDesc()) {
                if (r.getGuardianLessons() != null && !r.getGuardianLessons().isBlank()) {
                    sb.append("Round ").append(r.getRoundNumber()).append(":\n")
                            .append(r.getGuardianLessons()).append('\n');
                }
            }
            return sb.length() == 0 ? "" : "\nLessons from previous rounds:\n" + sb;
        } catch (Exception ex) {
            return "";
        }
    }

    /** Rule-engine verdict plus the computed fact sheet for sender, receiver and their relationship. */
    private String buildCaseFile(ReviewRequest r) {
        TransferEvent e = r.event();
        return "Transfer event under review:\n"
                + "- from account " + e.fromAccountId() + " to account " + e.toAccountId() + "\n"
                + "- amount " + e.amount() + ", status " + e.status()
                + (e.reason() != null ? " (" + e.reason() + ")" : "") + ", at " + e.at() + "\n"
                + "Rules engine score: " + r.ruleScore() + "\n"
                + "Rules engine reasons: " + String.join("; ", r.ruleReasons()) + "\n\n"
                + data.caseEvidence(e);
    }
}
