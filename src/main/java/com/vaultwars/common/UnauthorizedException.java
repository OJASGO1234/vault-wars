package com.vaultwars.common;

/** Not logged in / wrong credentials. Becomes 401. */
public class UnauthorizedException extends RuntimeException {
    public UnauthorizedException(String message) {
        super(message);
    }
}