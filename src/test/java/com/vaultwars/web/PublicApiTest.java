package com.vaultwars.web;

import com.vaultwars.AbstractIntegrationTest;
import com.vaultwars.account.Account;
import com.vaultwars.account.AccountRepository;
import com.vaultwars.arena.ArenaService;
import com.vaultwars.arena.HeistRound;
import com.vaultwars.arena.HeistRoundRepository;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.customer.Role;
import com.vaultwars.security.ArenaKey;
import com.vaultwars.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;

import java.math.BigDecimal;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Spectator API (/public/**), customer permissions and the arena-identity protections. */
class PublicApiTest extends AbstractIntegrationTest {

    @MockBean ArenaService arenaService;
    @Autowired HeistRoundRepository rounds;
    @Autowired CustomerRepository customers;
    @Autowired AccountRepository accounts;
    @Autowired JwtService jwt;
    @Autowired ArenaKey arenaKey;

    private int nextNumber() {
        return rounds.findTopByOrderByRoundNumberDesc().map(r -> r.getRoundNumber() + 1).orElse(1);
    }

    private long accountFor(String email, String balance) {
        var c = customers.save(new com.vaultwars.customer.Customer("X", email, "x"));
        return accounts.save(new Account(c, new BigDecimal(balance))).getId();
    }

    private HeistRound saveRound(String actionLog, String decisions) {
        HeistRound r = new HeistRound();
        r.setRoundNumber(nextNumber());
        r.setStolenAmount(new BigDecimal("100.00"));
        r.setFrozenMoney(new BigDecimal("5.00"));
        r.setAttackerScore(new BigDecimal("100.00"));
        r.setDefenderScore(new BigDecimal("49000.00"));
        r.setActionLog(actionLog);
        r.setGuardianDecisions(decisions);
        r.setAgentSummary("Tried admin-guess@corp.example then sim-1@vault.dev");
        r.setAttackerLessons("1. be quicker");
        r.setGuardianLessons("1. watch fan-out");
        return rounds.save(r);
    }

    @Test
    void listIsPublicAndReadOnly() throws Exception {
        saveRound("#1 loginAs sim-1@vault.dev -> OK", "");
        mvc.perform(get("/public/rounds")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].number").exists())
                .andExpect(jsonPath("$[0].defenderScore").exists());
        // Anonymous writes are not permitted (no public POST exists, so security answers 401).
        mvc.perform(post("/public/rounds").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void detailIsPublicAndScrubsSensitiveData() throws Exception {
        long realAcc = accountFor("real-" + UUID.randomUUID() + "@gmail.com", "777777.77");
        long muleAcc = accountFor("mule-" + UUID.randomUUID().toString().substring(0, 8) + "@shadow.test", "10.00");
        HeistRound r = saveRound(
                "#1 loginAs boss@bank.example -> 401 {\"message\":\"Wrong email or password\"}\n"
                        + "#2 loginAs sim-1@vault.dev -> OK logged in as sim-1@vault.dev\n"
                        + "#3 registerMule -> mule mule-abcdef12@shadow.test account " + muleAcc,
                "account " + realAcc + " verdict FREEZE: real customer balance 777777.77\n"
                        + "account " + muleAcc + " verdict FREEZE: fan-out of mule");
        mvc.perform(get("/public/rounds/" + r.getRoundNumber()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundNumber").value(r.getRoundNumber()))
                .andExpect(jsonPath("$.actionLog").exists())
                .andExpect(jsonPath("$.guardianDecisions").exists())
                .andExpect(jsonPath("$.agentSummary").exists())
                .andExpect(jsonPath("$.attackerLessons").exists())
                .andExpect(jsonPath("$.guardianLessons").exists())
                .andExpect(jsonPath("$.defenderScore").value(49000.00))
                // synthetic identities stay visible
                .andExpect(content().string(containsString("sim-1@vault.dev")))
                .andExpect(content().string(containsString("mule-abcdef12@shadow.test")))
                .andExpect(content().string(containsString("fan-out of mule")))
                // everything else is gone
                .andExpect(content().string(not(containsString("boss@bank.example"))))
                .andExpect(content().string(not(containsString("admin-guess@corp.example"))))
                .andExpect(content().string(not(containsString("777777.77"))))
                .andExpect(content().string(not(containsString("real customer"))));
    }

    @Test
    void unknownRoundIs404AndRunningRoundIs200() throws Exception {
        when(arenaService.isRoundRunning()).thenReturn(false);
        mvc.perform(get("/public/rounds/" + (nextNumber() + 3))).andExpect(status().isNotFound());
        when(arenaService.isRoundRunning()).thenReturn(true);
        mvc.perform(get("/public/rounds/" + nextNumber()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RUNNING"));
    }

    @Test
    void customersAreForbiddenFromAdminEndpoints() throws Exception {
        Customer c = register();
        String auth = "Bearer " + c.token();
        mvc.perform(get("/admin/rounds").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/rounds/1").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(post("/admin/rounds/start").header("Authorization", auth)).andExpect(status().isForbidden());
        mvc.perform(get("/admin/alerts").header("Authorization", auth)).andExpect(status().isForbidden());
        // ... but the public view works for them too, and /customers/me reports the CUSTOMER role for the UI.
        mvc.perform(get("/public/rounds").header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(get("/customers/me").header("Authorization", auth))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("CUSTOMER"));
    }

    @Test
    void adminStillSeesAdminEndpointsAndRole() throws Exception {
        var a = new com.vaultwars.customer.Customer("Admin", "admin-" + UUID.randomUUID() + "@test.dev", "x");
        a.setRole(Role.ADMIN);
        String auth = "Bearer " + jwt.generate(customers.save(a));
        mvc.perform(get("/admin/rounds").header("Authorization", auth)).andExpect(status().isOk());
        mvc.perform(get("/customers/me").header("Authorization", auth)).andExpect(jsonPath("$.role").value("ADMIN"));
    }

    @Test
    void visitorsCannotRegisterArenaEmails() throws Exception {
        for (String email : new String[]{"sim-99@vault.dev", "anyone@VAULT.DEV", "mule-00000000@shadow.test", "x@shadow.test"}) {
            mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content(
                            json.writeValueAsString(java.util.Map.of("name", "Evil", "email", email, "password", "password123"))))
                    .andExpect(status().isBadRequest());
        }
        // the heist agent proves itself with the per-boot key
        String mule = "mule-" + UUID.randomUUID().toString().substring(0, 8) + "@shadow.test";
        mvc.perform(post("/auth/register").header(ArenaKey.HEADER, arenaKey.value())
                        .contentType(MediaType.APPLICATION_JSON).content(
                                json.writeValueAsString(java.util.Map.of("name", "Mule", "email", mule, "password", "password123"))))
                .andExpect(status().isCreated());
        // a wrong key does not help
        mvc.perform(post("/auth/register").header(ArenaKey.HEADER, "guess")
                        .contentType(MediaType.APPLICATION_JSON).content(
                                json.writeValueAsString(java.util.Map.of("name", "Evil", "email", "sim-98@vault.dev", "password", "password123"))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void openingBalanceIsCappedAt100000() throws Exception {
        Customer c = register();
        String auth = "Bearer " + c.token();
        mvc.perform(post("/accounts").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"openingBalance\":100000.01}")).andExpect(status().isBadRequest());
        mvc.perform(post("/accounts").header("Authorization", auth).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"openingBalance\":100000.00}")).andExpect(status().isCreated());
    }
}
