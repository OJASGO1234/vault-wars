package com.vaultwars.simulator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vaultwars.customer.Customer;
import com.vaultwars.customer.CustomerRepository;
import com.vaultwars.heist.HeistTools;
import com.vaultwars.security.ArenaKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real HTTP server and its own in-memory database (the simulator seeds the whole arena, which must not
 * leak into the shared test context). Covers: random in-memory sim passwords, rotation of old hashes,
 * and "arena users can only log in with the per-boot X-Arena-Key".
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:sim-credentials-test;MODE=PostgreSQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH"})
@ActiveProfiles("test")
class SimCredentialsTest {

    @MockBean KafkaTemplate<String, String> kafkaTemplate;

    @LocalServerPort int port;
    @Autowired CustomerSimulator simulator;
    @Autowired CustomerRepository customers;
    @Autowired PasswordEncoder encoder;
    @Autowired ArenaKey arenaKey;
    @Autowired ObjectMapper mapper;

    private ResponseEntityHolder login(String email, String password, String key) {
        try {
            var b = java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://localhost:" + port + "/auth/login"))
                    .header("Content-Type", "application/json");
            if (key != null) b.header(ArenaKey.HEADER, key);
            String body = mapper.writeValueAsString(Map.of("email", email, "password", password));
            var res = java.net.http.HttpClient.newHttpClient().send(b.POST(java.net.http.HttpRequest.BodyPublishers.ofString(body)).build(),
                    java.net.http.HttpResponse.BodyHandlers.ofString());
            return new ResponseEntityHolder(HttpStatus.valueOf(res.statusCode()), res.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private record ResponseEntityHolder(org.springframework.http.HttpStatusCode status, String body) {}

    @Test
    void simUsersCannotLogInPubliclyEvenWithTheRightPassword() {
        simulator.resetArena();
        String email = simulator.victimEmail();
        String pw = simulator.victimPassword();
        assertThat(pw).isNotBlank().doesNotContain("sim-password");

        var noKey = login(email, pw, null);
        assertThat(noKey.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(noKey.body()).contains("Wrong email or password");
        assertThat(login(email, pw, "not-the-key").status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        // same answer as a plain wrong password
        var wrong = login("nobody@test.dev", "wrong-password", null);
        assertThat(wrong.status()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(wrong.body()).contains("Wrong email or password");

        assertThat(login(email, pw, arenaKey.value()).status()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void oldHardCodedPasswordsNoLongerWork() {
        simulator.resetArena();
        assertThat(login("sim-1@vault.dev", "sim-password-1", arenaKey.value()).status()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void existingSimUserHashIsReplacedAtStartup() {
        simulator.resetArena();
        Customer c = customers.findByEmail("sim-4@vault.dev").orElseThrow();
        c.setPasswordHash(encoder.encode("leaked-old-password"));   // pretend a previous boot left this behind
        customers.save(c);
        assertThat(login(c.getEmail(), "leaked-old-password", arenaKey.value()).status()).isEqualTo(HttpStatus.OK);

        // a fresh "startup": the in-memory state is gone and every existing hash must be rotated
        simulator.forgetSyncStateForTest();
        simulator.rotateExistingPasswords();
        assertThat(login(c.getEmail(), "leaked-old-password", arenaKey.value()).status()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void heistToolsLogInWithTheArenaKeyFromTheSimulatorBean() {
        simulator.resetArena();
        HeistTools tools = new HeistTools(mapper, arenaKey, "http://localhost:" + port, 25, 0);
        tools.reset();
        assertThat(tools.loginAs(simulator.victimEmail(), simulator.victimPassword())).startsWith("OK logged in");
        // an attacker who does not hold the key (another boot's key) is refused
        HeistTools outsider = new HeistTools(mapper, new ArenaKey(), "http://localhost:" + port, 25, 0);
        outsider.reset();
        assertThat(outsider.loginAs(simulator.victimEmail(), simulator.victimPassword())).doesNotStartWith("OK");
    }

    @Test
    void sim_passwords_are_masked_in_public_text() {
        String pw = simulator.victimPassword();
        assertThat(simulator.redactSecrets("password was " + pw)).doesNotContain(pw).contains("[redacted]");
    }
}
