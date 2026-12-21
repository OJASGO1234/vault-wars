package com.vaultwars.common;

/**
 * A custom UNCHECKED exception (extends RuntimeException), so methods
 * don't need `throws` everywhere. GlobalExceptionHandler turns it into a 404.
 * OOP concept: INHERITANCE.
 */
public class NotFoundException extends RuntimeException {
    public NotFoundException(String message) {
        super(message);
    }
}
