package com.vaultwars.web;

import com.vaultwars.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DashboardTest extends AbstractIntegrationTest {

    @Test
    void rootIsPublicAndServesTheDashboardPage() throws Exception {
        // MockMvc does not execute the welcome-page forward, so "/" is checked for 200 + forward target ...
        mvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
        // ... and the page itself is fetched directly.
        mvc.perform(get("/index.html")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/html"))
                .andExpect(content().string(containsString("Vault Wars")));
    }

    @Test
    void staticAssetsArePublic() throws Exception {
        mvc.perform(get("/app.js")).andExpect(status().isOk());
        mvc.perform(get("/styles.css")).andExpect(status().isOk());
    }

    @Test
    void adminApiStillRequiresAToken() throws Exception {
        mvc.perform(get("/admin/rounds")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/alerts")).andExpect(status().isUnauthorized());
        mvc.perform(get("/admin/rounds/1")).andExpect(status().isUnauthorized());
    }

    @Test
    void dashboardNeverUsesInnerHtml() throws Exception {
        String js = new String(getClass().getResourceAsStream("/static/app.js").readAllBytes(),
                java.nio.charset.StandardCharsets.UTF_8);
        org.assertj.core.api.Assertions.assertThat(js).doesNotContain("innerHTML").doesNotContain("localStorage");
    }
}
