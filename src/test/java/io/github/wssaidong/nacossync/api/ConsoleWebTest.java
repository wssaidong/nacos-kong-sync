package io.github.wssaidong.nacossync.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.forwardedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Web 控制台静态资源由 Spring Boot 托管:页面与 assets 公开、API 仍受 X-API-Key 保护。
 */
@SpringBootTest
@AutoConfigureMockMvc
class ConsoleWebTest {

    private static final String KEY = "console-test-key";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add(
                "spring.datasource.url", () -> "jdbc:sqlite:target/test-data/console-" + System.nanoTime() + ".db");
        registry.add("nks.data-dir", () -> "target/test-data");
        registry.add("nks.api-key", () -> KEY);
        registry.add("nks.secret-dir", () -> "");
    }

    @Autowired
    private MockMvc mockMvc;

    @Test
    void consoleShellIsPubliclyServedWithoutExternalDependencies() throws Exception {
        mockMvc.perform(get("/")).andExpect(status().isOk()).andExpect(forwardedUrl("index.html"));
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML))
                .andExpect(content().string(containsString("Nacos Kong Sync")))
                .andExpect(content().string(containsString("/assets/app.js")))
                .andExpect(content().string(containsString("/assets/styles.css")))
                .andExpect(content().string(containsString("api-key-input")))
                .andExpect(content().string(not(containsString("https://"))))
                .andExpect(content().string(not(containsString("src=\"http"))))
                .andExpect(content().string(not(containsString("href=\"http"))));
        mockMvc.perform(get("/favicon.svg"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.parseMediaType("image/svg+xml")));
    }

    @Test
    void consoleAssetsAreServedWithExpectedContent() throws Exception {
        for (String path : new String[] {
            "/assets/app.js", "/assets/api.js", "/assets/ui.js", "/assets/topology.js", "/assets/styles.css"
        }) {
            mockMvc.perform(get(path))
                    .andExpect(status().isOk())
                    .andExpect(content().string(not(emptyOrNullString())));
        }
        mockMvc.perform(get("/assets/app.js"))
                .andExpect(content().string(containsString("openSubscriptionForm")))
                .andExpect(content().string(containsString("openFormDialog")));
        mockMvc.perform(get("/assets/api.js"))
                .andExpect(content().string(containsString("X-API-Key")))
                .andExpect(content().string(containsString("/api/v1/")));
        mockMvc.perform(get("/assets/ui.js"))
                .andExpect(content().string(containsString("openFormDialog")))
                .andExpect(content().string(containsString("toast")));
        mockMvc.perform(get("/assets/topology.js"))
                .andExpect(content().string(containsString("buildSubscriptionTopology")))
                .andExpect(content().string(containsString("createTopologyPoller")));
        mockMvc.perform(get("/assets/styles.css"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.parseMediaType("text/css")))
                .andExpect(content().string(containsString("--accent")))
                .andExpect(content().string(containsString(":focus-visible")));
    }

    @Test
    void apiEndpointsRemainProtectedWhileStaticConsoleIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mockMvc.perform(get("/")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/kong-clusters")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/registries")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/subscriptions")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/subscriptions").header(ApiKeyFilter.API_KEY_HEADER, KEY))
                .andExpect(status().isOk());
    }

    @Test
    void consoleIncludesSyncMonitoringAndPrometheusView() throws Exception {
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("#/monitor")))
                .andExpect(content().string(containsString("data-route=\"monitor\"")));
        mockMvc.perform(get("/assets/app.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("renderMonitor")))
                .andExpect(content().string(containsString("analyzeService")))
                .andExpect(content().string(containsString("parsePrometheusMetrics")))
                .andExpect(content().string(containsString("nks_targets")))
                .andExpect(content().string(containsString("autoRefreshTimer")));
        mockMvc.perform(get("/assets/api.js"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/actuator/prometheus")));
        mockMvc.perform(get("/assets/styles.css"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(".metric-grid")))
                .andExpect(content().string(containsString(".filter-chip")))
                .andExpect(content().string(containsString(".tag-warn")));
    }
}
