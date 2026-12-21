package com.vaultwars.transfer;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import java.time.Instant;

public final class TransferDtos {
    private TransferDtos() {}

    public record TransferRequest(
            @NotNull Long fromAccountId,
            @NotNull Long toAccountId,
            @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount  // max 2 decimals: no ₹10.999
    ) {}

    public record TransferResponse(Long id, Long fromAccountId, Long toAccountId,
                                   BigDecimal amount, Instant createdAt) {
        public static TransferResponse from(Transfer t) {
            return new TransferResponse(t.getId(), t.getFromAccount().getId(),
                    t.getToAccount().getId(), t.getAmount(), t.getCreatedAt());
        }
    }
}