package com.vaultwars.account;

import com.vaultwars.customer.Role;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.vaultwars.common.NotFoundException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Freezing/unfreezing accounts. Humans (admins) use freeze/unfreeze directly. The AI
 * Guardian may only use freezeByGuardian, which enforces hard policy checks in plain Java:
 * the AI proposes, Java decides - a hallucinating or manipulated model must not be able to
 * freeze admins or mass-freeze the bank. Methods return Strings so the AI tool can read them.
 */
@Service
@Slf4j
public class AccountAdminService {

    private final AccountRepository accountRepository;
    private final int maxFreezesPerHour;

    // Timestamps of recent guardian freezes (in memory; resets on restart, fine for a demo).
    private final Deque<Instant> guardianFreezes = new ArrayDeque<>();

    public AccountAdminService(AccountRepository accountRepository,
                               @Value("${app.guardian.max-freezes-per-hour:5}") int maxFreezesPerHour) {
        this.accountRepository = accountRepository;
        this.maxFreezesPerHour = maxFreezesPerHour;
    }

    @Transactional
    public void freeze(Long accountId, String reason, String actor) {
        Account account = load(accountId);
        account.setStatus(AccountStatus.FROZEN);
        log.warn("Account {} FROZEN by {} - reason: {}", accountId, actor, reason);
    }

    @Transactional
    public void unfreeze(Long accountId, String actor) {
        Account account = load(accountId);
        account.setStatus(AccountStatus.ACTIVE);
        log.warn("Account {} UNFROZEN by {}", accountId, actor);
    }

    @Transactional
    public String freezeByGuardian(Long accountId, String reason) {
        Account account = accountRepository.findById(accountId).orElse(null);
        if (account == null) {
            return "DENIED: account " + accountId + " does not exist";
        }
        if (account.getOwner().getRole() == Role.ADMIN) {
            return "DENIED: admin accounts cannot be frozen by the guardian";
        }
        if (account.isFrozen()) {
            return "ALREADY_FROZEN";
        }
        // Sliding 1-hour window limiting how many accounts the guardian can freeze.
        synchronized (guardianFreezes) {
            Instant now = Instant.now();
            Instant cutoff = now.minus(Duration.ofHours(1));
            guardianFreezes.removeIf(t -> t.isBefore(cutoff));
            if (guardianFreezes.size() >= maxFreezesPerHour) {
                return "DENIED: hourly freeze limit reached";
            }
            guardianFreezes.addLast(now);
        }
        account.setStatus(AccountStatus.FROZEN);
        log.warn("Account {} FROZEN by AI_GUARDIAN - reason: {}", accountId, reason);
        return "FROZEN";
    }

    private Account load(Long accountId) {
        return accountRepository.findById(accountId)
                .orElseThrow(() -> new NotFoundException("Account " + accountId + " not found"));
    }
}
