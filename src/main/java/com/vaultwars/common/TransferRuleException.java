package com.vaultwars.common;

/** A bank rule was broken (limit, insufficient funds...). Becomes 422. */
public class TransferRuleException extends RuntimeException {
    public TransferRuleException(String message) {
        super(message);
    }
}