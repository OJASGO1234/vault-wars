package com.vaultwars.security;

import com.vaultwars.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Own context with tiny limits (the shared test profile sets them very high). */
@TestPropertySource(properties = {"app.ratelimit.public-per-minute=5", "app.ratelimit.auth-per-minute=3"})
class RateLimitTest extends AbstractIntegrationTest {

    @Autowired ArenaKey arenaKey;

    private static RequestPostProcessor ip(String addr) {
        return r -> { r.setRemoteAddr(addr); return r; };
    }

    private static final String BAD_LOGIN = "{\"email\":\"nobody@test.dev\",\"password\":\"wrong-password\"}";

    @Test
    void authIsLimitedPerIp() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/auth/login").with(ip("10.1.0.1")).contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN))
                    .andExpect(status().isUnauthorized());
        }
        mvc.perform(post("/auth/login").with(ip("10.1.0.1")).contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN))
                .andExpect(status().isTooManyRequests()).andExpect(header().exists("Retry-After"));
        // another client is unaffected
        mvc.perform(post("/auth/login").with(ip("10.1.0.2")).contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publicIsLimitedPerIpAndSeparateFromAuth() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(get("/public/rounds").with(ip("10.2.0.1"))).andExpect(status().isOk());
        }
        mvc.perform(get("/public/rounds").with(ip("10.2.0.1"))).andExpect(status().isTooManyRequests());
        // the public bucket does not use up the auth bucket, and other paths are never limited
        mvc.perform(post("/auth/login").with(ip("10.2.0.1")).contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN))
                .andExpect(status().isUnauthorized());
        for (int i = 0; i < 8; i++) {
            mvc.perform(get("/health").with(ip("10.2.0.1"))).andExpect(status().isOk());
        }
    }

    @Test
    void arenaKeyBypassesTheAuthLimit() throws Exception {
        for (int i = 0; i < 6; i++) {
            mvc.perform(post("/auth/login").with(ip("10.3.0.1")).header(ArenaKey.HEADER, arenaKey.value())
                    .contentType(MediaType.APPLICATION_JSON).content(BAD_LOGIN)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void windowResetsAfterAMinute() {
        AtomicLong now = new AtomicLong(1_000);
        RateLimitFilter f = new RateLimitFilter(60, 10, arenaKey, now::get);
        for (int i = 0; i < 2; i++) assertEquals(0, f.tryAcquire("k", 2));
        assertEquals(true, f.tryAcquire("k", 2) > 0);
        now.addAndGet(60_001);
        assertEquals(0, f.tryAcquire("k", 2));
    }
}
