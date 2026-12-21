package com.vaultwars;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * Shared Spring context for all integration tests: H2 in memory (profile "test"), Kafka auto-configuration
 * excluded (so @KafkaListener methods are inert) and KafkaTemplate replaced by a mock. No Gemini key, so no AI beans.
 * Every test uses unique emails, so tests do not depend on each other or on execution order.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;

    @MockBean protected KafkaTemplate<String, String> kafkaTemplate;

    /** A registered customer: token + id. */
    protected record Customer(String token, long id) {}

    protected Customer register() throws Exception {
        String body = json.writeValueAsString(Map.of(
                "name", "Tester", "email", "t-" + UUID.randomUUID() + "@test.dev", "password", "password123"));
        String resp = mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getContentAsString();
        JsonNode n = json.readTree(resp);
        return new Customer(n.get("token").asText(), n.get("customerId").asLong());
    }

    protected long openAccount(Customer c, String openingBalance) throws Exception {
        String resp = mvc.perform(post("/accounts").header("Authorization", "Bearer " + c.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"openingBalance\":" + openingBalance + "}"))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(resp).get("id").asLong();
    }

    protected BigDecimal balance(Customer c, long accountId) throws Exception {
        MockHttpServletRequestBuilder req = get("/accounts/" + accountId).header("Authorization", "Bearer " + c.token());
        String resp = mvc.perform(req).andReturn().getResponse().getContentAsString();
        return json.readTree(resp).get("balance").decimalValue();
    }

    @Test
    void contextLoadsWithoutKafkaOrAi() {
        // Fails fast if the test profile accidentally needs Kafka, Gemini or a real database.
    }
}
