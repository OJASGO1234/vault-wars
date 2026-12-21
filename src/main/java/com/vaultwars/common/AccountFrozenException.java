package com.vaultwars.common;

/** Money can't move to or from a frozen account. Becomes 403. */
public class AccountFrozenException extends RuntimeException {
    public AccountFrozenException(String message) {
        super(message);
    }
}