package com.vaultwars.arena;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Remembers when the current arena round was reset, so sliding windows (rules engine, guardian fact sheet)
 * never count transfers from a previous round. Before any round has run it is EPOCH, i.e. no effect.
 */
@Component
public class ArenaClock {

    private volatile Instant lastResetAt = Instant.EPOCH;

    public Instant getLastResetAt() {
        return lastResetAt;
    }

    public void markReset(Instant at) {
        this.lastResetAt = at;
    }

    /** Start of a sliding window ending at {@code end}: max(end - window, lastResetAt). */
    public Instant windowStart(Instant end, Duration window) {
        Instant normal = end.minus(window);
        return normal.isBefore(lastResetAt) ? lastResetAt : normal;
    }
}
