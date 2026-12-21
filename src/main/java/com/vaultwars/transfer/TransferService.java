package com.vaultwars.transfer;

import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.common.AccountFrozenException;
import com.vaultwars.common.ForbiddenException;
import com.vaultwars.common.NotFoundException;
import com.vaultwars.common.TransferRuleException;
import com.vaultwars.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class TransferService {

    private static final BigDecimal MAX_PER_TRANSFER = new BigDecimal("50000.00");

    private final AccountRepository accountRepository;
    private final TransferRepository transferRepository;
    // Events are published inside the transaction; TransferEventPublisher only forwards
    // them to Kafka after commit/rollback, so the bank logic stays unaware of Kafka.
    private final ApplicationEventPublisher events;

    @Transactional
    public Transfer transfer(Long fromId, Long toId, BigDecimal amount, CurrentUser me) {
        Account from = accountRepository.findById(fromId)
                .orElseThrow(() -> new NotFoundException("Account " + fromId + " not found"));
        Account to = accountRepository.findById(toId)
                .orElseThrow(() -> new NotFoundException("Account " + toId + " not found"));

        try {
            checkRules(from, to, amount, me);
        } catch (ForbiddenException | AccountFrozenException | TransferRuleException e) {
            // Rethrowing rolls the transaction back; the publisher sends BLOCKED after rollback.
            events.publishEvent(TransferEvent.blocked(fromId, toId, amount, e.getMessage()));
            throw e;
        }

        from.setBalance(from.getBalance().subtract(amount));
        to.setBalance(to.getBalance().add(amount));

        Transfer saved = transferRepository.save(new Transfer(from, to, amount));
        events.publishEvent(TransferEvent.success(fromId, toId, amount));
        return saved;
    }

    private void checkRules(Account from, Account to, BigDecimal amount, CurrentUser me) {
        // RULE 0: you can only send FROM your own account
        if (!from.getOwner().getId().equals(me.id()) && !me.isAdmin()) {
            throw new ForbiddenException("You can only send money from your own account");
        }
        // RULE 1: not to the same account
        if (from.getId().equals(to.getId())) {
            throw new TransferRuleException("Cannot transfer to the same account");
        }
        // RULE 2: neither account frozen
        if (from.isFrozen() || to.isFrozen()) {
            throw new AccountFrozenException("Account is frozen");
        }
        // RULE 3: per-transfer limit
        if (amount.compareTo(MAX_PER_TRANSFER) > 0) {
            throw new TransferRuleException("Amount above per-transfer limit of 50000.00");
        }
        // RULE 4: no overdraft
        if (from.getBalance().compareTo(amount) < 0) {
            throw new TransferRuleException("Insufficient funds");
        }
    }
}
