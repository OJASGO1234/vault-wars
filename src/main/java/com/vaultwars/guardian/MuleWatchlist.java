package com.vaultwars.guardian;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Senders that just funded a confirmed mule: their new payees are frozen directly for a while (in memory). */
@Component
public class MuleWatchlist {

    private static final Duration TTL = Duration.ofMinutes(10);

    private final Map<Long, Instant> expiresAt = new ConcurrentHashMap<>();

    public void add(Long senderId) {
        expiresAt.put(senderId, Instant.now().plus(TTL));
    }

    public boolean contains(Long senderId) {
        if (senderId == null) {
            return false;
        }
        Instant until = expiresAt.get(senderId);
        if (until == null) {
            return false;
        }
        if (Instant.now().isAfter(until)) {
            expiresAt.remove(senderId, until);
            return false;
        }
        return true;
    }

    public void clear() {
        expiresAt.clear();
    }
}
