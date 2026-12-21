package com.vaultwars.customer;

/**
 * An enum is a fixed set of constants. Safer than strings:
 * a typo like "ADMN" won't compile.
 * AGENT = the AI agents' service accounts (Week 4).
 */
public enum Role {
    CUSTOMER,
    ADMIN,
    AGENT
}
