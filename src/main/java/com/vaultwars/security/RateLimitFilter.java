package com.vaultwars.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Small in-memory fixed-window limiter per client IP: /public/** and /auth/** are open to anyone, so they
 * are throttled (defaults 60 and 10 requests per minute). Exceeding the limit returns 429 + Retry-After.
 * State is per instance and lost on restart, which is fine for a single free-tier service.
 * Behind a proxy, set server.forward-headers-strategy so getRemoteAddr() is the real client (see render profile).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final long WINDOW_MS = 60_000L;
    private static final int MAX_TRACKED = 50_000;

    private static final class Window {
        long start;
        int count;
    }

    private final int publicLimit;
    private final int authLimit;
    private final LongSupplier clock;
    private final ArenaKey arenaKey;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    @org.springframework.beans.factory.annotation.Autowired
    public RateLimitFilter(@Value("${app.ratelimit.public-per-minute:60}") int publicLimit,
                           @Value("${app.ratelimit.auth-per-minute:10}") int authLimit,
                           ArenaKey arenaKey) {
        this(publicLimit, authLimit, arenaKey, System::currentTimeMillis);
    }

    RateLimitFilter(int publicLimit, int authLimit, ArenaKey arenaKey, LongSupplier clock) {
        this.arenaKey = arenaKey;
        this.publicLimit = publicLimit;
        this.authLimit = authLimit;
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        String bucket;
        int limit;
        if (path.startsWith("/public/")) {
            bucket = "public";
            limit = publicLimit;
        } else if (path.startsWith("/auth/")) {
            bucket = "auth";
            limit = authLimit;
        } else {
            chain.doFilter(request, response);
            return;
        }
        // The in-process heist agent calls /auth on localhost with the per-boot arena key: not throttled.
        if (arenaKey.matches(request.getHeader(ArenaKey.HEADER))) {
            chain.doFilter(request, response);
            return;
        }
        long retryAfter = tryAcquire(bucket + "|" + request.getRemoteAddr(), limit);
        if (retryAfter > 0) {
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.setContentType("application/json");
            response.getWriter().write("{\"status\":429,\"error\":\"Too Many Requests\","
                    + "\"message\":\"Too many requests, please slow down and try again in a minute\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    /** Returns 0 if the request is allowed, otherwise the seconds until the window resets. */
    long tryAcquire(String key, int limit) {
        long now = clock.getAsLong();
        if (windows.size() > MAX_TRACKED) {
            windows.values().removeIf(w -> now - w.start >= WINDOW_MS);
        }
        Window w = windows.computeIfAbsent(key, k -> new Window());
        synchronized (w) {
            if (now - w.start >= WINDOW_MS) {
                w.start = now;
                w.count = 0;
            }
            if (w.count >= limit) {
                return Math.max(1, (w.start + WINDOW_MS - now + 999) / 1000);
            }
            w.count++;
            return 0;
        }
    }
}
