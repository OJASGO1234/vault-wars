package com.vaultwars.security;

import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

/**
 * A random secret created at every startup. The in-process heist agent sends it as "X-Arena-Key" when it
 * registers its @shadow.test mule customers; public visitors never see it, so they cannot register
 * emails that impersonate the arena (@vault.dev simulator users, @shadow.test mules).
 */
@Component
public class ArenaKey {

    public static final String HEADER = "X-Arena-Key";

    private final String value = UUID.randomUUID().toString() + UUID.randomUUID();

    public String value() {
        return value;
    }

    public boolean matches(String candidate) {
        return candidate != null && MessageDigest.isEqual(
                value.getBytes(StandardCharsets.UTF_8), candidate.getBytes(StandardCharsets.UTF_8));
    }

    private static final java.util.regex.Pattern ARENA_USER =
            java.util.regex.Pattern.compile("(?i)(sim-\\d+@vault\\.dev|mule-[0-9a-f]{8}@shadow\\.test)");

    /** True for the arena's own users (simulator customers and mules): public login is refused for them. */
    public static boolean isArenaUser(String email) {
        return email != null && ARENA_USER.matcher(email.trim()).matches();
    }

    /** True for emails that only the arena itself may create. */
    public static boolean isReservedEmail(String email) {
        if (email == null) return false;
        String e = email.trim().toLowerCase();
        return e.endsWith("@vault.dev") || e.endsWith("@shadow.test");
    }
}
