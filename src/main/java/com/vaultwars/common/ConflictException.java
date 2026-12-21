package com.vaultwars.common;

/** Turned into 409 Conflict (e.g. email already registered). */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
