package com.vaultwars.auth;

import com.vaultwars.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import java.util.Map;
import java.util.UUID;

import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.blankOrNullString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AuthApiTest extends AbstractIntegrationTest {

    private String registerBody(String email, String password) throws Exception {
        return json.writeValueAsString(Map.of("name", "Tester", "email", email, "password", password));
    }

    private static String email() {
        return "auth-" + UUID.randomUUID() + "@test.dev";
    }

    @Test
    void registerReturns201WithToken() throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody(email(), "password123")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token", not(blankOrNullString())))
                .andExpect(jsonPath("$.customerId").isNumber());
    }

    @Test
    void duplicateEmailReturns409() throws Exception {
        String email = email();
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(registerBody(email, "password123"))).andExpect(status().isCreated());
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody(email, "password123")))
                .andExpect(status().isConflict());
    }

    @Test
    void badEmailReturns400() throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody("not-an-email", "password123")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void shortPasswordReturns400() throws Exception {
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content(registerBody(email(), "short")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void loginWithCorrectPasswordReturnsToken() throws Exception {
        String email = email();
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(registerBody(email, "password123"))).andExpect(status().isCreated());
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "password123"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token", not(blankOrNullString())));
    }

    @Test
    void loginWithWrongPasswordReturns401() throws Exception {
        String email = email();
        mvc.perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON)
                .content(registerBody(email, "password123"))).andExpect(status().isCreated());
        mvc.perform(post("/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "wrong-password"))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Wrong email or password"));
    }

    @Test
    void accountsWithoutTokenReturns401() throws Exception {
        mvc.perform(get("/accounts")).andExpect(status().isUnauthorized());
    }

    @Test
    void customerTokenOnAdminEndpointReturns403() throws Exception {
        Customer c = register();
        mvc.perform(get("/admin/alerts").header("Authorization", "Bearer " + c.token()))
                .andExpect(status().isForbidden());
    }
}
