package com.vaultwars.heist;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/** Scoreboard of one heist round: how much the attacker got away with and what the defenses did. */
public record HeistReport(
        Instant startedAt,
        Instant finishedAt,
        BigDecimal victimStartBalance,
        BigDecimal victimEndBalance,
        BigDecimal stolenAmount,
        int muleAccounts,
        int transfersAttempted,
        int transfersSucceeded,
        int transfersBlocked,
        int frozenAccounts,
        long alertsRules,
        long alertsAiGuardian,
        List<String> actionLog,
        String agentSummary,
        String status) {
}
