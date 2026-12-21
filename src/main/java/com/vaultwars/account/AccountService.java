package com.vaultwars.account;

import com.vaultwars.common.ForbiddenException;
import com.vaultwars.common.NotFoundException;
import com.vaultwars.customer.Customer;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
@RequiredArgsConstructor
public class AccountService {

    private static final BigDecimal MAX_OPENING_BALANCE = new BigDecimal("1000000.00");

    private final AccountRepository accountRepository;
    private final CustomerRepository customerRepository;

    @Transactional
    public Account open(Long customerId, BigDecimal openingBalance) {
        Customer owner = customerRepository.findById(customerId)
                .orElseThrow(() -> new NotFoundException("Customer " + customerId + " not found"));
        if (openingBalance.compareTo(MAX_OPENING_BALANCE) > 0) {
            throw new IllegalArgumentException("Opening balance above limit of " + MAX_OPENING_BALANCE);
        }
        return accountRepository.save(new Account(owner, openingBalance));
    }

    @Transactional(readOnly = true)
    public Account get(Long accountId) {
        return accountRepository.findById(accountId)
                .orElseThrow(() -> new NotFoundException("Account " + accountId + " not found"));
    }

    /** Load an account, but ONLY if it belongs to the caller (admins may see any). */
    @Transactional(readOnly = true)
    public Account getOwned(Long accountId, CurrentUser me) {
        Account account = get(accountId);                                     // 404 if missing
        boolean isOwner = account.getOwner().getId().equals(me.id());
        if (!isOwner && !me.isAdmin()) {
            throw new ForbiddenException("Not your account");                 // 403
        }
        return account;
    }

    @Transactional(readOnly = true)
    public List<Account> forCustomer(Long customerId) {
        return accountRepository.findByOwnerId(customerId);
    }
}