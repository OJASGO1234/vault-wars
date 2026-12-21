package com.vaultwars.fraud;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.transfer.TransferEvent;
import com.vaultwars.transfer.TransferEventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The "fraud guardian": consumes transfer events asynchronously, so scoring never slows
 * down or breaks a real transfer. Each rule adds points; reaching ALERT_THRESHOLD stores
 * an alert. Sliding windows are kept in memory (fast, but reset on restart - fine for a
 * demo; production would use Redis or Kafka Streams state).
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class FraudRulesEngine {

    static final int ALERT_THRESHOLD = 50;

    private static final Duration VELOCITY_WINDOW = Duration.ofSeconds(60);
    private static final Duration PROBING_WINDOW = Duration.ofMinutes(5);
    private static final Duration DRAIN_WINDOW = Duration.ofMinutes(10);
    private static final BigDecimal SMURF_MIN = new BigDecimal("45000.00");
    private static final BigDecimal SMURF_MAX = new BigDecimal("50000.00");

    private final ObjectMapper objectMapper;
    private final FraudAlertRepository alertRepository;
    private final AccountRepository accountRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final com.vaultwars.arena.ArenaClock arenaClock;
    private final com.vaultwars.guardian.MuleWatchlist watchlist;
    private final com.vaultwars.account.AccountAdminService adminService;
    private final com.vaultwars.transfer.TransferRepository transferRepository;

    // Non-final so @Value can inject it while Lombok still builds the constructor for final fields.
    @Value("${app.guardian.min-rule-score:30}")
    private int minRuleScore;

    @Value("${app.guardian.fan-out-min-new-payees:3}")
    private int fanOutMinNewPayees;

    // Sender -> when fan-out last fired; it fires at most once per window (later payees are covered by the watchlist).
    private final Map<Long, Instant> fanOutFiredAt = new ConcurrentHashMap<>();

    // Per-account timestamps of recent events; one deque per account, guarded by its own lock.
    private final Map<Long, Deque<Instant>> attempts = new ConcurrentHashMap<>();
    private final Map<Long, Deque<Instant>> blocked = new ConcurrentHashMap<>();
    // ALL blocked events with their reason (incl. "Insufficient funds"), so the AI Guardian can see the mix.
    private final Map<Long, Deque<BlockedEntry>> blockedWithReason = new ConcurrentHashMap<>();
    // Rule E: outgoing amounts per sender to receivers younger than 24h.
    private final Map<Long, Deque<TimedAmount>> newPayeeOutflow = new ConcurrentHashMap<>();

    private record BlockedEntry(Instant at, String reason) {}

    private record TimedAmount(Instant at, BigDecimal amount) {}

    @KafkaListener(topics = TransferEventPublisher.TOPIC, groupId = "fraud-guardian")
    public void onTransferEvent(String json) {
        TransferEvent event;
        try {
            event = objectMapper.readValue(json, TransferEvent.class);
        } catch (Exception e) {
            // A poison message must not crash the consumer loop; skip it.
            log.error("Unreadable transfer event, skipping: {}", json, e);
            return;
        }

        Long accountId = event.fromAccountId();
        Instant at = event.at() != null ? event.at() : Instant.now();
        int score = 0;
        List<String> reasons = new ArrayList<>();

        watchlistFreeze(event);
        fanOutCheck(event);

        // Rule A - VELOCITY: bots fire many transfers in a short time.
        int attemptCount = recordInWindow(attempts, accountId, at, VELOCITY_WINDOW);
        if (attemptCount > 5) {
            score += 40;
            reasons.add(attemptCount + " transfer attempts in 60s");
        }

        // Rule B - PROBING: repeated rejections suggest someone is testing the bank's limits.
        // Round 1 finding: "Insufficient funds" is NOT probing - an innocent customer with a low balance
        // fails that way again and again and got frozen. Only count rejections that reveal rule-testing.
        if (event.status() == TransferEvent.Status.BLOCKED) {
            recordBlockedReason(accountId, at, event.reason());
            if (isProbingReason(event.reason())) {
                int blockedCount = recordInWindow(blocked, accountId, at, PROBING_WINDOW);
                if (blockedCount >= 3) {
                    score += 30;
                    reasons.add(blockedCount + " blocked attempts in 5 min (last: " + event.reason() + ")");
                }
            }
        }

        // Rule C - SMURFING: staying just under the limit to avoid the per-transfer rule.
        BigDecimal amount = event.amount();
        if (amount != null && amount.compareTo(SMURF_MIN) >= 0 && amount.compareTo(SMURF_MAX) <= 0) {
            score += 20;
            reasons.add("amount " + amount + " just under the 50,000 limit");
        }

        // Rule D - MULE: money landing in a brand-new account is a classic laundering pattern.
        // Rule E - DRAIN TO NEW PAYEE: Round 1 showed an attacker emptying the victim into one fresh mule in
        // 4 transfers; each transfer looked small, so we judge the SUM sent to new accounts vs the sender's funds.
        boolean drain = false;
        if (event.status() == TransferEvent.Status.SUCCESS && event.toAccountId() != null) {
            Instant cutoff = Instant.now().minus(Duration.ofHours(24));
            Account receiver = accountRepository.findById(event.toAccountId()).orElse(null);
            if (receiver != null && receiver.getCreatedAt().isAfter(cutoff)) {
                score += 20;
                reasons.add("receiver account " + event.toAccountId() + " is less than 24h old");

                BigDecimal sum = recordOutflow(accountId, at, amount == null ? BigDecimal.ZERO : amount);
                BigDecimal balance = accountRepository.findById(accountId)
                        .map(Account::getBalance).orElse(BigDecimal.ZERO);
                BigDecimal total = balance.add(sum); // funds the sender had before the recent outflow
                if (total.signum() > 0 && sum.multiply(BigDecimal.valueOf(100)).compareTo(total.multiply(BigDecimal.valueOf(30))) >= 0) {
                    BigDecimal pct = sum.multiply(BigDecimal.valueOf(100)).divide(total, 0, RoundingMode.HALF_UP);
                    long minutes = Math.max(0, Duration.between(receiver.getCreatedAt(), at).toMinutes());
                    score += 50;
                    drain = true;
                    reasons.add("sent " + sum + " (" + pct + "% of funds) to accounts created " + minutes
                            + " min ago in the last 10 min");
                }
            }
        }

        if (score >= ALERT_THRESHOLD) {
            String joined = String.join("; ", reasons);
            alertRepository.save(new FraudAlert(accountId, score, joined, "RULES", null));
            log.warn("FRAUD ALERT account={} score={} reasons={}", accountId, score, joined);
        } else {
            log.info("Transfer event account={} status={} score={}", accountId, event.status(), score);
        }

        // Hand suspicious cases to the AI Guardian via a separate topic: the LLM call is slow
        // and rate-limited, so it must never block this fast rule-scoring consumer.
        if (score >= minRuleScore || drain) { // a drain always deserves a second opinion
            try {
                String review = objectMapper.writeValueAsString(new ReviewRequest(event, score, reasons));
                kafkaTemplate.send(KafkaTopicNames.FRAUD_REVIEW, String.valueOf(accountId), review);
            } catch (Exception e) {
                log.warn("Could not send review request for account {}: {}", accountId, e.getMessage());
            }
        }
    }

    /**
     * Watchlist: a sender that just funded a confirmed mule must not be able to open a fresh mule per transfer.
     * Pure Java, independent of the rule score and of the LLM. Never throws (the consumer must not die).
     */
    private void watchlistFreeze(TransferEvent event) {
        try {
            Long senderId = event.fromAccountId();
            Long receiverId = event.toAccountId();
            if (event.status() != TransferEvent.Status.SUCCESS || receiverId == null || !watchlist.contains(senderId)) {
                return;
            }
            Account receiver = accountRepository.findById(receiverId).orElse(null);
            if (receiver == null || receiver.isFrozen()
                    || !receiver.getCreatedAt().isAfter(Instant.now().minus(Duration.ofHours(24)))
                    || accountRepository.isOwnedByAdmin(receiverId)) {
                return;
            }
            String reason = "watchlist: new account funded by " + senderId + " after confirmed mule";
            String result = adminService.freezeByGuardian(receiverId, reason);
            String entry = "[watchlist freeze " + receiverId + ": " + result + "]";
            alertRepository.save(new FraudAlert(receiverId, 0, reason + " " + entry, "GUARDIAN_WATCHLIST",
                    "FROZEN".equals(result) ? "FREEZE" : "FLAG"));
            log.warn("WATCHLIST sender={} receiver={} -> {}", senderId, receiverId, result);
        } catch (Exception e) {
            log.warn("Watchlist check failed: {}", e.getMessage());
        }
    }

    /**
     * Fan-out (smurfing): one sender paying >= N distinct brand-new accounts within 10 minutes, even in small
     * amounts. Freezes the still-ACTIVE receivers (never the sender), watchlists the sender. Pure Java, no LLM.
     */
    private void fanOutCheck(TransferEvent event) {
        try {
            Long senderId = event.fromAccountId();
            if (event.status() != TransferEvent.Status.SUCCESS || event.toAccountId() == null || senderId == null) {
                return;
            }
            Instant now = Instant.now();
            Instant windowStart = arenaClock.windowStart(now, DRAIN_WINDOW);
            Instant fired = fanOutFiredAt.get(senderId);
            if (fired != null && fired.isAfter(windowStart)) {
                return;
            }
            Instant newerThan = now.minus(Duration.ofHours(24));
            List<Account> newPayees = new ArrayList<>();
            for (Long id : transferRepository.findDistinctReceiverIdsSince(senderId, windowStart)) {
                if (id.equals(senderId)) {
                    continue;
                }
                Account a = accountRepository.findById(id).orElse(null);
                if (a != null && a.getCreatedAt().isAfter(newerThan) && !accountRepository.isOwnedByAdmin(id)) {
                    newPayees.add(a);
                }
            }
            if (newPayees.size() < fanOutMinNewPayees) {
                return;
            }
            fanOutFiredAt.put(senderId, now);
            List<Long> ids = newPayees.stream().map(Account::getId).toList();
            String reason = "fan-out: " + senderId + " paid " + ids.size() + " new accounts within 10 min";
            StringBuilder text = new StringBuilder("fan-out: sender " + senderId + " -> new payees " + ids);
            for (Account a : newPayees) {
                if (!a.isFrozen()) {
                    text.append(" [fan-out freeze ").append(a.getId()).append(": ")
                            .append(adminService.freezeByGuardian(a.getId(), reason)).append(']');
                }
            }
            watchlist.add(senderId);
            alertRepository.save(new FraudAlert(senderId, 0, text.toString(), "GUARDIAN_FANOUT", "FREEZE"));
            log.warn("FAN-OUT {}", text);
        } catch (Exception e) {
            log.warn("Fan-out check failed: {}", e.getMessage());
        }
    }

    /** Probing = rejections that reveal someone testing the rules (not plain lack of money). */
    private static boolean isProbingReason(String reason) {
        if (reason == null) {
            return false;
        }
        String r = reason.toLowerCase();
        return r.contains("own account")        // forbidden: not your account
                || r.contains("limit")          // per-transfer limit
                || r.contains("frozen")         // frozen account
                || r.contains("same account");  // self-transfer
    }

    private void recordBlockedReason(Long accountId, Instant at, String reason) {
        Deque<BlockedEntry> deque = blockedWithReason.computeIfAbsent(accountId, k -> new ArrayDeque<>());
        synchronized (deque) {
            deque.addLast(new BlockedEntry(at, reason == null ? "unknown" : reason));
            Instant cutoff = arenaClock.windowStart(at, PROBING_WINDOW);
            deque.removeIf(e -> e.at().isBefore(cutoff));
        }
    }

    /** Blocked attempts of this account in the last 5 minutes, grouped by reason (for the AI Guardian's case file). */
    public Map<String, Long> blockedReasonCounts(Long accountId) {
        Map<String, Long> counts = new HashMap<>();
        Deque<BlockedEntry> deque = blockedWithReason.get(accountId);
        if (deque == null) {
            return counts;
        }
        Instant cutoff = arenaClock.windowStart(Instant.now(), PROBING_WINDOW);
        synchronized (deque) {
            for (BlockedEntry e : deque) {
                if (!e.at().isBefore(cutoff)) {
                    counts.merge(e.reason(), 1L, Long::sum);
                }
            }
        }
        return counts;
    }

    /** Adds an outgoing amount, drops entries older than 10 min, returns the sum still in the window. */
    private BigDecimal recordOutflow(Long accountId, Instant at, BigDecimal amount) {
        Deque<TimedAmount> deque = newPayeeOutflow.computeIfAbsent(accountId, k -> new ArrayDeque<>());
        synchronized (deque) {
            deque.addLast(new TimedAmount(at, amount));
            Instant cutoff = arenaClock.windowStart(at, DRAIN_WINDOW); // never counts a previous round
            deque.removeIf(e -> e.at().isBefore(cutoff));
            return deque.stream().map(TimedAmount::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        }
    }

    /** Adds `at`, drops entries older than `at - window`, returns how many remain. */
    private int recordInWindow(Map<Long, Deque<Instant>> map, Long accountId, Instant at, Duration window) {
        Deque<Instant> deque = map.computeIfAbsent(accountId, k -> new ArrayDeque<>());
        synchronized (deque) {
            deque.addLast(at);
            Instant cutoff = arenaClock.windowStart(at, window);
            deque.removeIf(t -> t.isBefore(cutoff));
            return deque.size();
        }
    }
}
