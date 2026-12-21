package com.vaultwars.account;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * DTOs (Data Transfer Objects) = the shapes of JSON going in and out of the API.
 * We never return the @Entity directly: that would leak internals (passwordHash,
 * version) and tie the API to the DB table.
 *
 * Java "records" (Java 16+) are tiny immutable classes: fields, constructor,
 * getters, equals/hashCode all generated in one line.
 */
public final class AccountDtos {

    private AccountDtos() {} // utility holder, never instantiated

    /** Body of POST /accounts. No customerId: the owner is always the logged-in user (from the JWT). */
    public record OpenAccountRequest(
            @NotNull @PositiveOrZero BigDecimal openingBalance
    ) {}

    /** What GET /accounts/{id} returns */
    public record AccountResponse(
            Long id,
            Long customerId,
            BigDecimal balance,
            AccountStatus status,
            Instant createdAt
    ) {
        public static AccountResponse from(Account a) {
            return new AccountResponse(a.getId(), a.getOwner().getId(),
                    a.getBalance(), a.getStatus(), a.getCreatedAt());
        }
    }
}
