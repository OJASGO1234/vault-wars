package com.vaultwars.guardian;

import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.fraud.FraudAlert;
import com.vaultwars.fraud.FraudAlertRepository;
import com.vaultwars.fraud.FraudRulesEngine;
import com.vaultwars.transfer.Transfer;
import com.vaultwars.transfer.TransferEvent;
import com.vaultwars.transfer.TransferRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Builds the evidence the AI judges. Round 1 finding: the model drew wrong conclusions from raw
 * transfer lists (it froze an innocent customer and wanted to freeze a victim), so Java now COMPUTES
 * the decisive facts (new payee? % of funds sent to new accounts? how old?) and states them as explicit
 * lines. The model reasons over facts instead of doing arithmetic itself. Only ids/amounts/times are
 * exposed - no passwords or emails go to the LLM. Transactional so lazy relations load safely.
 */
@Service
@RequiredArgsConstructor
public class GuardianDataService {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private final TransferRepository transferRepository;
    private final AccountRepository accountRepository;
    private final FraudAlertRepository alertRepository;
    private final FraudRulesEngine rulesEngine;
    private final com.vaultwars.arena.ArenaClock arenaClock;

    /** When the account was created, or null if it does not exist (used for the Java-side freeze policy). */
    @Transactional(readOnly = true)
    public Instant accountCreatedAt(Long accountId) {
        return accountRepository.findById(accountId).map(Account::getCreatedAt).orElse(null);
    }

    /**
     * Mule sweep candidates: accounts (other than sender and confirmed mule) that received money from the sender
     * within the window and are ACTIVE, younger than 24h and not owned by an admin.
     */
    @Transactional(readOnly = true)
    public List<Long> sweepCandidates(Long senderId, Long muleId, Duration window) {
        Instant now = Instant.now();
        Instant newerThan = now.minus(Duration.ofHours(24));
        List<Long> result = new java.util.ArrayList<>();
        for (Long id : transferRepository.findDistinctReceiverIdsSince(senderId, arenaClock.windowStart(now, window))) {
            if (id.equals(senderId) || id.equals(muleId)) {
                continue;
            }
            Account a = accountRepository.findById(id).orElse(null);
            if (a != null && !a.isFrozen() && a.getCreatedAt().isAfter(newerThan)
                    && a.getOwner().getRole() != com.vaultwars.customer.Role.ADMIN) {
                result.add(id);
            }
        }
        return result;
    }

    /** Java-computed facts about what sender S sent to receiver R inside the window. */
    public record PairFacts(BigDecimal total, BigDecimal base, int transfers, int newPayees) {
        /** share of the sender's funds in percent (0 when the base is not positive). */
        public BigDecimal sharePercent() {
            return base.signum() > 0 ? total.multiply(HUNDRED).divide(base, 1, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        }

        /** Exact policy test: total / base >= 30%. */
        public boolean shareAtLeast30() {
            return base.signum() > 0 && total.multiply(HUNDRED).compareTo(base.multiply(BigDecimal.valueOf(30))) >= 0;
        }
    }

    /** True if the account exists, is younger than 24h and is not owned by an admin. */
    @Transactional(readOnly = true)
    public boolean isNewNonAdmin(Long accountId) {
        Account a = accountRepository.findById(accountId).orElse(null);
        return a != null && a.getCreatedAt().isAfter(Instant.now().minus(Duration.ofHours(24)))
                && a.getOwner().getRole() != com.vaultwars.customer.Role.ADMIN;
    }

    /**
     * What S sent to R in the window (arena-clock aware), S's funds base (current balance + ALL its outflow in
     * the window) and how many distinct new non-admin accounts S paid in the window (fan-out condition).
     */
    @Transactional(readOnly = true)
    public PairFacts pairFacts(Long senderId, Long receiverId, Duration window) {
        Instant now = Instant.now();
        Instant start = arenaClock.windowStart(now, window);
        Instant newerThan = now.minus(Duration.ofHours(24));
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal outflow = BigDecimal.ZERO;
        int transfers = 0;
        for (Transfer t : transferRepository.findByFromAccountIdAndCreatedAtAfter(senderId, start)) {
            outflow = outflow.add(t.getAmount());
            if (t.getToAccount().getId().equals(receiverId)) {
                total = total.add(t.getAmount());
                transfers++;
            }
        }
        BigDecimal balance = accountRepository.findById(senderId).map(Account::getBalance).orElse(BigDecimal.ZERO);
        int newPayees = 0;
        for (Long id : transferRepository.findDistinctReceiverIdsSince(senderId, start)) {
            Account a = id.equals(senderId) ? null : accountRepository.findById(id).orElse(null);
            if (a != null && a.getCreatedAt().isAfter(newerThan) && a.getOwner().getRole() != com.vaultwars.customer.Role.ADMIN) {
                newPayees++;
            }
        }
        return new PairFacts(total, balance.add(outflow), transfers, newPayees);
    }

    /** Full fact sheet for the event: sender block, receiver block and the sender->receiver relationship. */
    @Transactional(readOnly = true)
    public String caseEvidence(TransferEvent e) {
        Instant now = Instant.now();
        StringBuilder sb = new StringBuilder();
        sb.append(accountFacts("SENDER", e.fromAccountId(), now));
        if (e.toAccountId() != null) {
            sb.append(accountFacts("RECEIVER", e.toAccountId(), now));
            long paidBefore = transferRepository.countByFromAccountIdAndToAccountId(e.fromAccountId(), e.toAccountId());
            // A SUCCESS event's own transfer is already saved, so "before this event" means count - 1.
            long previous = e.status() == TransferEvent.Status.SUCCESS ? Math.max(0, paidBefore - 1) : paidBefore;
            sb.append("=== RELATIONSHIP ===\n")
                    .append("isNewPayee (sender never paid this receiver before this event): ")
                    .append(previous == 0).append(" (earlier payments: ").append(previous).append(")\n\n");
        }
        return sb.toString();
    }

    private String accountFacts(String label, Long accountId, Instant now) {
        Account a = accountRepository.findById(accountId).orElse(null);
        StringBuilder sb = new StringBuilder("=== ").append(label).append(" account ").append(accountId).append(" ===\n");
        if (a == null) {
            return sb.append("account does not exist\n\n").toString();
        }
        Instant tenMinAgo = arenaClock.windowStart(now, Duration.ofMinutes(10)); // never before this round's reset
        Instant dayAgo = now.minus(Duration.ofHours(24));

        long ownerAccounts = accountRepository.countByOwnerId(a.getOwner().getId());
        sb.append("age: ").append(age(a.getCreatedAt(), now)).append('\n')
                .append("status: ").append(a.getStatus()).append('\n')
                .append("balance: ").append(a.getBalance()).append('\n')
                .append("owner created: ").append(age(a.getOwner().getCreatedAt(), now))
                .append(" ago; owner has ").append(ownerAccounts).append(" account(s)\n");

        // Outflow to NEW accounts (< 24h old) in the last 10 minutes, as a share of the sender's funds.
        BigDecimal outflow = BigDecimal.ZERO;
        for (Transfer t : transferRepository.findByFromAccountIdAndCreatedAtAfter(accountId, tenMinAgo)) {
            if (t.getToAccount().getCreatedAt().isAfter(dayAgo)) {
                outflow = outflow.add(t.getAmount());
            }
        }
        BigDecimal funds = a.getBalance().add(outflow);
        BigDecimal pct = funds.signum() > 0
                ? outflow.multiply(HUNDRED).divide(funds, 0, RoundingMode.HALF_UP) : BigDecimal.ZERO;
        sb.append("outflowToNewAccountsLast10min: ").append(outflow).append(" (").append(pct)
                .append("% of its funds)\n");

        // Rejected attempts in the last 5 minutes, split by reason (kept in memory by the rules engine).
        Map<String, Long> blocked = rulesEngine.blockedReasonCounts(accountId);
        sb.append("blockedAttemptsLast5min: ");
        if (blocked.isEmpty()) {
            sb.append("none\n");
        } else {
            sb.append(blocked.entrySet().stream()
                    .map(en -> en.getValue() + "x \"" + en.getKey() + "\"")
                    .collect(Collectors.joining(", "))).append('\n');
        }

        // Inflow in the last 10 minutes and how many different senders it came from.
        List<Transfer> inflow = transferRepository.findByToAccountIdAndCreatedAtAfter(accountId, tenMinAgo);
        BigDecimal inSum = inflow.stream().map(Transfer::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        Set<Long> senders = inflow.stream().map(t -> t.getFromAccount().getId()).collect(Collectors.toSet());
        sb.append("inflowLast10min: ").append(inSum).append(" from ").append(senders.size())
                .append(" distinct sender(s)\n");

        sb.append(recentTransfers(accountId)).append('\n').append(pastAlerts(accountId)).append("\n\n");
        return sb.toString();
    }

    @Transactional(readOnly = true)
    public String recentTransfers(Long accountId) {
        List<Transfer> transfers =
                transferRepository.findTop20ByFromAccountIdOrToAccountIdOrderByCreatedAtDesc(accountId, accountId);
        if (transfers.isEmpty()) {
            return "No completed transfers for account " + accountId;
        }
        StringBuilder sb = new StringBuilder("Last " + transfers.size() + " completed transfers (newest first):\n");
        for (Transfer t : transfers) {
            sb.append("- #").append(t.getId())
                    .append(" from account ").append(t.getFromAccount().getId())
                    .append(" to account ").append(t.getToAccount().getId())
                    .append(" amount ").append(t.getAmount())
                    .append(" at ").append(t.getCreatedAt()).append('\n');
        }
        return sb.toString();
    }

    @Transactional(readOnly = true)
    public String pastAlerts(Long accountId) {
        List<FraudAlert> alerts = alertRepository.findTop5ByAccountIdOrderByCreatedAtDesc(accountId);
        if (alerts.isEmpty()) {
            return "No past fraud alerts for account " + accountId;
        }
        StringBuilder sb = new StringBuilder("Last " + alerts.size() + " fraud alerts (newest first):\n");
        for (FraudAlert f : alerts) {
            sb.append("- ").append(f.getCreatedAt())
                    .append(" source=").append(f.getSource())
                    .append(" score=").append(f.getRiskScore())
                    .append(" verdict=").append(f.getVerdict())
                    .append(" reasons=").append(f.getReasons()).append('\n');
        }
        return sb.toString();
    }

    /** "35 minutes" below one day, otherwise "12 days". */
    private static String age(Instant created, Instant now) {
        long minutes = Math.max(0, Duration.between(created, now).toMinutes());
        return minutes < 1440 ? minutes + " minutes" : (minutes / 1440) + " days";
    }
}
