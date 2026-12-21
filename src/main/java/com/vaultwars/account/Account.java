package com.vaultwars.account;

import com.vaultwars.customer.Customer;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * A bank account. Note:
 *  - balance is BigDecimal, NEVER double. 0.1 + 0.2 in double = 0.30000000000000004.
 *    In a bank, that rounding error is real money.
 *  - @ManyToOne: many accounts can belong to one customer (a foreign key column).
 *  - @Version: optimistic locking. If two transfers update the same account at
 *    the same moment, one fails instead of silently overwriting the other.
 *    (Matters a lot in Week 2 when the Heist Agent spams transfers.)
 */
@Entity
@Table(name = "accounts")
@Getter
@Setter
@NoArgsConstructor
public class Account {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "customer_id")
    private Customer owner;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal balance = BigDecimal.ZERO;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private AccountStatus status = AccountStatus.ACTIVE;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    @Version
    private Long version;

    public Account(Customer owner, BigDecimal openingBalance) {
        this.owner = owner;
        this.balance = openingBalance;
    }

    /** Business rule lives on the object itself: a frozen account can't move money. */
    public boolean isFrozen() {
        return status == AccountStatus.FROZEN;
    }
}
