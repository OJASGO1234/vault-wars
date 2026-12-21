package com.vaultwars.heist;

/**
 * One step chosen by the attacker model. action is one of:
 * loginAs, registerMule, listAccounts, transfer, waitSeconds, finish.
 * Only the fields relevant to the action are filled; Java validates them before acting.
 */
public record HeistDecision(
        String action,
        String email,
        String password,
        String name,
        Long fromAccountId,
        Long toAccountId,
        Double amount,
        Integer seconds,
        String reasoning) {
}
