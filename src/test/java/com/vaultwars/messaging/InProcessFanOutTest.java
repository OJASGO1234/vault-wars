package com.vaultwars.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.account.AccountStatus;
import com.vaultwars.customer.CustomerRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Runs the whole pipeline with app.messaging.mode=inprocess: NO KafkaTemplate (not even a mock) exists.
 * Real transfer API -> TransferEventPublisher -> InProcessEventBus -> FraudRulesEngine fan-out -> freezes.
 */
@SpringBootTest(properties = "app.messaging.mode=inprocess")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class InProcessFanOutTest {

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AccountRepository accounts;
    @Autowired CustomerRepository customers;
    @Autowired EventBus eventBus;

    private record Login(String token, long customerId) {}

    private Login register() throws Exception {
        String body = json.writeValueAsString(Map.of("name", "T",
                "email", "ip-" + UUID.randomUUID() + "@test.dev", "password", "password123"));
        JsonNode n = json.readTree(mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andReturn().getResponse().getContentAsString());
        return new Login(n.get("token").asText(), n.get("customerId").asLong());
    }

    private long openAccount(Login l) throws Exception {
        return json.readTree(mvc.perform(post("/accounts").header("Authorization", "Bearer " + l.token())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"openingBalance\":0}"))
                .andReturn().getResponse().getContentAsString()).get("id").asLong();
    }

    @Test
    void busIsTheInProcessImplementation() {
        assertThat(eventBus).isInstanceOf(InProcessEventBus.class);
    }

    @Test
    void fanOutFreezesThreeNewPayeesThroughTheInProcessBus() throws Exception {
        Login victim = register();
        Account victimAccount = new Account(customers.findById(victim.customerId()).orElseThrow(),
                new BigDecimal("50000.00"));
        victimAccount.setCreatedAt(Instant.now().minus(Duration.ofDays(90))); // established
        long victimId = accounts.save(victimAccount).getId();

        Login attacker = register();
        List<Long> mules = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            mules.add(openAccount(attacker)); // brand-new accounts
        }
        for (Long mule : mules) {
            mvc.perform(post("/transfers").header("Authorization", "Bearer " + victim.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"fromAccountId\":" + victimId + ",\"toAccountId\":" + mule + ",\"amount\":500.00}"))
                    .andExpect(status().isCreated());
        }

        // Processing is asynchronous: poll for up to 10 seconds.
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline && !allFrozen(mules)) {
            Thread.sleep(100);
        }
        assertThat(allFrozen(mules)).as("all 3 mules frozen via the in-process bus").isTrue();
        assertThat(accounts.findById(victimId).orElseThrow().getStatus()).isEqualTo(AccountStatus.ACTIVE);
    }

    private boolean allFrozen(List<Long> ids) {
        return ids.stream().allMatch(id -> accounts.findById(id).orElseThrow().getStatus() == AccountStatus.FROZEN);
    }

    @Test
    void healthEndpointIsPublicAndMinimal() throws Exception {
        mvc.perform(get("/health")).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .content().json("{\"status\":\"UP\"}", true));
    }
}
