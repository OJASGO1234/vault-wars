package com.vaultwars.arena;

import com.vaultwars.AbstractIntegrationTest;

import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.customer.Role;
import com.vaultwars.security.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;

import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ArenaControllerTest extends AbstractIntegrationTest {

    @MockBean ArenaService arenaService;
    @Autowired CustomerRepository customers;
    @Autowired HeistRoundRepository rounds;
    @Autowired JwtService jwt;

    private String adminToken() {
        com.vaultwars.customer.Customer c = new com.vaultwars.customer.Customer("Admin", "admin-" + UUID.randomUUID() + "@test.dev", "x");
        c.setRole(Role.ADMIN);
        return jwt.generate(customers.save(c));
    }

    private int nextRoundNumber() {
        return rounds.findTopByOrderByRoundNumberDesc().map(r -> r.getRoundNumber() + 1).orElse(1);
    }

    @Test
    void runningRoundReturns200Running() throws Exception {
        when(arenaService.isRoundRunning()).thenReturn(true);
        int n = nextRoundNumber();
        mvc.perform(get("/admin/rounds/" + n).header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roundNumber").value(n))
                .andExpect(jsonPath("$.status").value("RUNNING"));
    }

    @Test
    void unknownRoundReturns404WhenNothingRuns() throws Exception {
        when(arenaService.isRoundRunning()).thenReturn(false);
        mvc.perform(get("/admin/rounds/" + nextRoundNumber()).header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isNotFound());
    }

    @Test
    void otherNumberReturns404EvenWhileARoundRuns() throws Exception {
        when(arenaService.isRoundRunning()).thenReturn(true);
        mvc.perform(get("/admin/rounds/" + (nextRoundNumber() + 5)).header("Authorization", "Bearer " + adminToken()))
                .andExpect(status().isNotFound());
    }
}
