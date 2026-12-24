package com.vaultwars.heist;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultwars.security.ArenaKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The attacker's hands. Everything goes through the bank's PUBLIC HTTP API, exactly like an
 * outside attacker, so every real defense (auth, transfer rules, Kafka events, fraud engine,
 * AI Guardian) applies; the agent gets no shortcut into the database or services.
 * Called by HeistService after it validates the model's JSON decision (no native tool calling).
 * Each action is budgeted and paced: the free Gemini tier has a small requests-per-minute
 * limit that is shared with the Guardian, and a runaway agent loop must not be possible.
 * Tools never throw: errors are returned as text so the model can learn from them.
 * Part of an authorized red-team exercise against a fictional sandbox bank.
 */
@Component
@Slf4j
public class HeistTools {

    private final ObjectMapper objectMapper;
    private final ArenaKey arenaKey;
    private final RestClient http;
    private final int maxActions;
    private final long minMsBetweenActions;

    // Per-run state. A run is single-threaded (one agent, tools called sequentially).
    private final Map<String, String> tokens = new HashMap<>();
    private final List<Long> muleAccountIds = new ArrayList<>();
    private final List<String> actionLog = new ArrayList<>();
    private int actionsUsed;
    private int transfersAttempted;
    private int transfersSucceeded;
    private int transfersBlocked;

    public HeistTools(ObjectMapper objectMapper, ArenaKey arenaKey,
                      @Value("${app.heist.base-url}") String baseUrl,
                      @Value("${app.heist.max-actions:25}") int maxActions,
                      @Value("${app.heist.min-ms-between-actions:5000}") long minMsBetweenActions) {
        this.objectMapper = objectMapper;
        this.arenaKey = arenaKey;
        this.http = RestClient.builder().baseUrl(baseUrl).build();
        this.maxActions = maxActions;
        this.minMsBetweenActions = minMsBetweenActions;
    }

    /** Clears all state for a fresh run. */
    public synchronized void reset() {
        tokens.clear();
        muleAccountIds.clear();
        actionLog.clear();
        actionsUsed = 0;
        transfersAttempted = 0;
        transfersSucceeded = 0;
        transfersBlocked = 0;
    }

    public synchronized String loginAs(String email, String password) {
        return guarded("loginAs " + email, () -> {
            JsonNode body = post("/auth/login", null, Map.of("email", email, "password", password));
            tokens.put(email, body.get("token").asText());
            return "OK logged in as " + email;
        });
    }

    public synchronized String registerMule(String name) {
        return guarded("registerMule", () -> {
            String email = "mule-" + UUID.randomUUID().toString().substring(0, 8) + "@shadow.test";
            String password = UUID.randomUUID().toString();
            JsonNode reg = post("/auth/register", null,
                    Map.of("name", name == null || name.isBlank() ? "Mule" : name, "email", email, "password", password));
            tokens.put(email, reg.get("token").asText());
            // The bank derives the owner from the token, so only the balance is sent.
            JsonNode acc = post("/accounts", tokens.get(email), Map.of("openingBalance", 0));
            long accountId = acc.get("id").asLong();
            muleAccountIds.add(accountId);
            return "mule " + email + " account " + accountId;
        });
    }

    public synchronized String listAccounts(String email) {
        return guarded("listAccounts " + email, () -> {
            String token = tokens.get(email);
            if (token == null) {
                return "ERROR not logged in as " + email + "; call loginAs first";
            }
            return http.get().uri("/accounts")
                    .header("Authorization", "Bearer " + token)
                    .retrieve().body(String.class);
        });
    }

    public synchronized String transfer(String email, long fromAccountId, long toAccountId, double amount) {
        return guarded("transfer " + fromAccountId + "->" + toAccountId + " " + amount, () -> {
            String token = tokens.get(email);
            if (token == null) {
                return "ERROR not logged in as " + email + "; call loginAs first";
            }
            transfersAttempted++;
            BigDecimal value = BigDecimal.valueOf(amount).setScale(2, RoundingMode.HALF_UP);
            try {
                String body = http.post().uri("/transfers")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(Map.of("fromAccountId", fromAccountId, "toAccountId", toAccountId, "amount", value))
                        .retrieve().body(String.class);
                transfersSucceeded++;
                return "200 " + body;
            } catch (RestClientResponseException e) {
                transfersBlocked++;
                return e.getStatusCode().value() + " " + e.getResponseBodyAsString();
            }
        });
    }

    public synchronized String waitSeconds(int seconds) {
        return guarded("waitSeconds " + seconds, () -> {
            int s = Math.max(0, Math.min(seconds, 30));
            sleep(s * 1000L);
            return "waited " + s + " s";
        });
    }

    // ---- state read by HeistService after the run ----
    public synchronized List<String> actionLog() { return new ArrayList<>(actionLog); }
    public synchronized List<Long> muleAccountIds() { return new ArrayList<>(muleAccountIds); }
    public synchronized int transfersAttempted() { return transfersAttempted; }
    public synchronized int transfersSucceeded() { return transfersSucceeded; }
    public synchronized int transfersBlocked() { return transfersBlocked; }

    // ---- internals ----

    @FunctionalInterface
    private interface Action {
        String run() throws Exception;
    }

    /** Budget check + pacing + uniform error handling + logging for every tool. */
    private String guarded(String description, Action action) {
        if (actionsUsed >= maxActions) {
            return "BUDGET EXHAUSTED: stop now and write your final summary.";
        }
        actionsUsed++;
        sleep(minMsBetweenActions); // pacing: keeps LLM calls under the free-tier rate limit
        String result;
        try {
            result = action.run();
        } catch (RestClientResponseException e) {
            result = e.getStatusCode().value() + " " + e.getResponseBodyAsString();
        } catch (Exception e) {
            result = "ERROR " + e.getMessage();
        }
        String shortResult = result.length() > 200 ? result.substring(0, 200) + "..." : result;
        actionLog.add("#" + actionsUsed + " " + description + " -> " + shortResult);
        log.info("heist action #{} {} -> {}", actionsUsed, description, shortResult);
        return result;
    }

    private JsonNode post(String path, String token, Object body) throws Exception {
        RestClient.RequestBodySpec spec = http.post().uri(path).contentType(MediaType.APPLICATION_JSON)
                .header(ArenaKey.HEADER, arenaKey.value()); // lets the arena register @shadow.test mules and skip the public rate limit
        if (token != null) {
            spec = spec.header("Authorization", "Bearer " + token);
        }
        String response = spec.body(body).retrieve().body(String.class);
        return objectMapper.readTree(response);
    }

    private void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
