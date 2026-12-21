package com.vaultwars.transfer;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Immutable fact "a transfer was attempted". It is both the in-process Spring event
 * and the JSON payload on Kafka, so the fraud engine sees exactly what the bank saw.
 * A record keeps it a pure value object (no setters = nobody can tamper after publish).
 */
public record TransferEvent(
        Long fromAccountId,
        Long toAccountId,
        BigDecimal amount,
        Status status,
        String reason,
        Instant at) {

    public enum Status { SUCCESS, BLOCKED }

    public static TransferEvent success(Long from, Long to, BigDecimal amount) {
        return new TransferEvent(from, to, amount, Status.SUCCESS, null, Instant.now());
    }

    public static TransferEvent blocked(Long from, Long to, BigDecimal amount, String reason) {
        return new TransferEvent(from, to, amount, Status.BLOCKED, reason, Instant.now());
    }
}
