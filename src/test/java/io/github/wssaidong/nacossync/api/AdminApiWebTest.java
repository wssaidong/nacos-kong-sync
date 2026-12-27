package io.github.wssaidong.nacossync.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.wssaidong.nacossync.api.TestBackends.FakeKong;
import io.github.wssaidong.nacossync.api.TestBackends.FakeNacos;
import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.json.JsonCodec;
import io.github.wssaidong.nacossync.manager.SubscriptionManager;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 管理 API 验收:鉴权、CRUD、校验、版本探测、归属冲突、依赖删除限制与同步链路。
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AdminApiWebTest {

    private static final String KEY = "test-key-123";
    private static final String KEY_HEADER = "X-API-Key";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:target/test-data/api-" + System.nanoTime() + ".db");
        registry.add("nks.data-dir", () -> "target/test-data");
        registry.add("nks.api-key", () -> KEY);
    }

    @Autowired
    private MockMvc mockMvc;

    @MockitoSpyBean
    private SubscriptionManager subscriptionManager;

    private FakeKong kong;
    private FakeNacos nacos;

    @BeforeEach
    void startBackends() throws IOException {
        kong = new FakeKong();
        nacos = new FakeNacos();
        kong.start();
        nacos.start();
    }

    @AfterEach
    void stopBackends() throws IOException {
        kong.stop();
        nacos.stop();
    }

    @Test
    void healthIsOpenAndEverythingElseRequiresApiKey() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/actuator/prometheus").header(KEY_HEADER, KEY)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/kong-clusters"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401));
        mockMvc.perform(get("/api/v1/kong-clusters").header(KEY_HEADER, "wrong"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void kongClusterValidationAndProbeFailures() throws Exception {
        postJson("/api/v1/kong-clusters", Map.of("name", "Bad_Name", "admin_url", kong.url()))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/kong-clusters", Map.of("name", "kong-a", "admin_url", "ftp://x"))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/kong-clusters",
                        Map.of("name", "kong-a", "admin_url", kong.url(), "auth_header", "Kong-Admin-Token"))
                .andExpect(status().isBadRequest());

        kong.setVersion("2.8.1");
        postJson("/api/v1/kong-clusters", Map.of("name", "kong-old", "admin_url", kong.url()))
                .andExpect(status().isUnprocessableEntity());
        kong.setVersion("3.9.2");
        kong.setFailRoot(true);
        postJson("/api/v1/kong-clusters", Map.of("name", "kong-down", "admin_url", kong.url()))
                .andExpect(status().isUnprocessableEntity());
        kong.setFailRoot(false);
    }

    @Test
    void kongClusterCrudAndStatus() throws Exception {
        MvcResult created = postJson("/api/v1/kong-clusters", Map.of("name", "kong-a", "admin_url", kong.url()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.version").value("3.9.2"))
                .andExpect(jsonPath("$.data.timeout_sec").value(10))
                .andReturn();
        assertThat(created.getResponse().getContentAsString()).doesNotContain("secret-value");

        postJson("/api/v1/kong-clusters", Map.of("name", "kong-a", "admin_url", kong.url()))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/kong-clusters").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].name").value("kong-a"));
        mockMvc.perform(get("/api/v1/kong-clusters/kong-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.admin_url").value(kong.url()));
        mockMvc.perform(get("/api/v1/kong-clusters/missing").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());

        mockMvc.perform(put("/api/v1/kong-clusters/kong-a")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("timeout_sec", 5, "readonly", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.timeout_sec").value(5))
                .andExpect(jsonPath("$.data.readonly").value(true));
        mockMvc.perform(get("/api/v1/kong-clusters/kong-a/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(true))
                .andExpect(jsonPath("$.data.version").value("3.9.2"))
                .andExpect(jsonPath("$.data.tls_insecure_skip_verify").value(false));

        mockMvc.perform(delete("/api/v1/kong-clusters/kong-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
        mockMvc.perform(delete("/api/v1/kong-clusters/kong-a").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void kongClusterWorkspaceIsValidatedAndPersisted() throws Exception {
        postJson("/api/v1/kong-clusters", Map.of("name", "kong-ws", "admin_url", kong.url(), "workspace", "bad ws"))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/kong-clusters", Map.of("name", "kong-ws", "admin_url", kong.url(), "workspace", "a..b"))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/kong-clusters", Map.of("name", "kong-ws", "admin_url", kong.url(), "workspace", "a/b"))
                .andExpect(status().isBadRequest());

        kong.setWorkspace("team-a");
        postJson("/api/v1/kong-clusters", Map.of("name", "kong-ws", "admin_url", kong.url(), "workspace", " team-a "))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.workspace").value("team-a"));
        mockMvc.perform(get("/api/v1/kong-clusters/kong-ws").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace").value("team-a"));
        mockMvc.perform(get("/api/v1/kong-clusters/kong-ws/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(true));

        kong.setWorkspace("team-b");
        mockMvc.perform(put("/api/v1/kong-clusters/kong-ws")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("workspace", "team-b"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace").value("team-b"));

        mockMvc.perform(put("/api/v1/kong-clusters/kong-ws")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("readonly", true))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace").value("team-b"))
                .andExpect(jsonPath("$.data.readonly").value(true));
        mockMvc.perform(get("/api/v1/kong-clusters/kong-ws/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(true));

        mockMvc.perform(put("/api/v1/kong-clusters/kong-ws")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("workspace", " "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.workspace").doesNotExist());
        kong.setWorkspace(null);
        mockMvc.perform(get("/api/v1/kong-clusters/kong-ws/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(true));
    }

    @Test
    void registryValidationAndCredentialFailures() throws Exception {
        postJson("/api/v1/registries", Map.of("name", "Bad", "addresses", List.of(nacos.address())))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/registries", Map.of("name", "reg-a", "addresses", List.of("not-an-address")))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/registries", Map.of("name", "reg-a", "addresses", List.of(nacos.address()), "version", "9.x"))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/registries",
                        Map.of("name", "reg-a", "addresses", List.of(nacos.address()), "transport", "bogus"))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/registries",
                        Map.of("name", "reg-a", "addresses", List.of(nacos.address()), "poll_interval_sec", 0))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/registries",
                        Map.of("name", "reg-a", "addresses", List.of(nacos.address()), "timeout_sec", 999))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/registries",
                        Map.of(
                                "name",
                                "reg-a",
                                "addresses",
                                List.of(nacos.address()),
                                "transport",
                                "push",
                                "version",
                                "1.x"))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/registries", Map.of("name", "reg-a", "addresses", List.of(nacos.address()), "username", "u"))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/registries",
                        Map.of(
                                "name",
                                "reg-missing",
                                "addresses",
                                List.of(nacos.address()),
                                "username",
                                "u",
                                "secret_env",
                                "NO_SUCH_SECRET",
                                "version",
                                "2.x"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void registryCreateProbeUpdateAndDelete() throws Exception {
        MvcResult created = postJson(
                        "/api/v1/registries",
                        Map.of("name", "nacos-a", "addresses", List.of(nacos.address()), "transport", "poll"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.version").value("2.x"))
                .andExpect(jsonPath("$.data.effective_transport").value("poll"))
                .andReturn();
        assertThat(created.getResponse().getContentAsString()).doesNotContain("password");

        postJson("/api/v1/registries", Map.of("name", "nacos-a", "addresses", List.of(nacos.address())))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/registries").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/v1/registries/nacos-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.transport").value("poll"));
        mockMvc.perform(get("/api/v1/registries/nacos-a/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.connected").value(true))
                .andExpect(jsonPath("$.data.version").value("2.x"));
        mockMvc.perform(put("/api/v1/registries/nacos-a")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("poll_interval_sec", 20))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.poll_interval_sec").value(20));
        mockMvc.perform(delete("/api/v1/registries/nacos-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/registries/nacos-a").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void subscriptionConflicts() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc", "user-svc")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.services[0].upstream").value("nacos.nacos-a.public.demo-svc"))
                .andExpect(jsonPath("$.data.services[1].upstream").value("nacos.nacos-a.public.user-svc"));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isConflict());
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "sub-b",
                                "kong_cluster",
                                "kong-a",
                                "registry",
                                "nacos-a",
                                "services",
                                Map.of("other-svc", "nacos.nacos-a.public.demo-svc")))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/subscriptions?kong=kong-a&registry=nacos-a")
                        .header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    void subscriptionOwnershipAdoption() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        kong.addUpstream("existing.upstream", List.of("manual"));
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "sub-c",
                                "kong_cluster",
                                "kong-a",
                                "registry",
                                "nacos-a",
                                "services",
                                Map.of("svc-c", "existing.upstream")))
                .andExpect(status().isConflict());
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "sub-c",
                                "kong_cluster",
                                "kong-a",
                                "registry",
                                "nacos-a",
                                "adopt_existing",
                                true,
                                "services",
                                Map.of("svc-c", "existing.upstream")))
                .andExpect(status().isCreated());
        assertThat(kong.tagsOf("existing.upstream")).contains("nacos-sync", "nacos-sync:sub-c");

        kong.addUpstream("leftover.upstream", List.of("nacos-sync", "nacos-sync:old"));
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "sub-d",
                                "kong_cluster",
                                "kong-a",
                                "registry",
                                "nacos-a",
                                "services",
                                Map.of("svc-d", "leftover.upstream")))
                .andExpect(status().isCreated());
        assertThat(kong.tagsOf("leftover.upstream")).contains("nacos-sync:sub-d");
    }

    @Test
    void subscriptionUpdateSyncAndStatus() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc", "user-svc")))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/v1/subscriptions/sub-a")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("namespace", "other"))))
                .andExpect(status().isBadRequest());
        mockMvc.perform(put("/api/v1/subscriptions/sub-a")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("services", List.of("demo-svc")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.services.length()").value(1));

        postJson("/api/v1/subscriptions/sub-a/sync", Map.of("services", List.of("unknown")))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/subscriptions/sub-a/sync", Map.of("services", List.of("demo-svc")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.triggered[0]").value("demo-svc"));
        awaitSynced("sub-a");
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.services[0].service").value("demo-svc"))
                .andExpect(jsonPath("$.data.services[0].desired[0].target").value("10.0.0.1:8001"))
                .andExpect(jsonPath("$.data.services[0].actual[0].weight").value(200));
        assertThat(kong.targetsOf("nacos.nacos-a.public.demo-svc")).hasSize(1);
        assertThat(kong.targetsOf("nacos.nacos-a.public.demo-svc")
                        .values()
                        .iterator()
                        .next()
                        .weight())
                .isEqualTo(200);
    }

    @Test
    void subscriptionDisableAndDelete() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isCreated());
        mockMvc.perform(put("/api/v1/subscriptions/sub-a")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("enabled", false))))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("disabled"));
        mockMvc.perform(delete("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/subscriptions/sub-a/sync").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void dependencyConflictsPreventDeletingInUseObjects() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isCreated());
        mockMvc.perform(delete("/api/v1/kong-clusters/kong-a").header(KEY_HEADER, KEY))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/v1/registries/nacos-a").header(KEY_HEADER, KEY))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/kong-clusters/kong-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/registries/nacos-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
    }

    @Test
    void subscriptionEventsRecordedAndQueryable() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isCreated());
        postJson("/api/v1/subscriptions/sub-a/sync", Map.of("services", List.of("demo-svc")))
                .andExpect(status().isOk());
        awaitSynced("sub-a");

        mockMvc.perform(get("/api/v1/subscriptions/sub-a/events").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].subscription").value("sub-a"))
                .andExpect(jsonPath("$.data.items[0].service").value("demo-svc"))
                .andExpect(jsonPath("$.data.items[0].upstream").value("nacos.nacos-a.public.demo-svc"))
                .andExpect(jsonPath("$.data.items[0].action").value("add"))
                .andExpect(jsonPath("$.data.items[0].target").value("10.0.0.1:8001"))
                .andExpect(jsonPath("$.data.items[0].weight_after").value(200))
                .andExpect(jsonPath("$.data.items[0].created_at").isNotEmpty());
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/events?service=demo-svc")
                        .header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/events?service=other-svc")
                        .header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/events?limit=5000").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));
        mockMvc.perform(get("/api/v1/subscriptions/missing/events").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/events")).andExpect(status().isUnauthorized());
    }

    @Test
    void subscriptionRequiresExistingReferencesAndValidServices() throws Exception {
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "sub-a",
                                "kong_cluster",
                                "missing",
                                "registry",
                                "missing",
                                "services",
                                List.of("svc")))
                .andExpect(status().isNotFound());
        createKong("kong-a");
        createRegistry("nacos-a");
        postJson("/api/v1/subscriptions", Map.of("name", "sub-b", "kong_cluster", "kong-a", "registry", "nacos-a"))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/subscriptions",
                        Map.of("name", "sub-b", "kong_cluster", "kong-a", "registry", "nacos-a", "services", List.of()))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "sub-b",
                                "kong_cluster",
                                "kong-a",
                                "registry",
                                "nacos-a",
                                "empty_grace_sec",
                                -2,
                                "services",
                                List.of("svc")))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "sub-b",
                                "kong_cluster",
                                "kong-a",
                                "registry",
                                "nacos-a",
                                "services",
                                Map.of("svc", "bad upstream name")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void wildcardSubscriptionCanBeCreatedAndViewed() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        postJson(
                        "/api/v1/subscriptions",
                        Map.of("name", "sub-wild", "kong_cluster", "kong-a", "registry", "nacos-a", "services", "*"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.discover_all").value(true))
                .andExpect(jsonPath("$.data.services.length()").value(0));
        mockMvc.perform(get("/api/v1/subscriptions/sub-wild").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.discover_all").value(true));
        mockMvc.perform(put("/api/v1/subscriptions/sub-wild")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of("services", List.of("demo-svc")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.discover_all").value(false))
                .andExpect(jsonPath("$.data.services[0].upstream").value("nacos.nacos-a.public.demo-svc"));
    }

    @Test
    void registryVportIsValidatedAndReturned() throws Exception {
        Map<String, Object> vport =
                Map.of("default", 8080, "services", List.of(Map.of("name", "demo-svc", "value", 9090)));
        postJson(
                        "/api/v1/registries",
                        Map.of(
                                "name",
                                "reg-vport",
                                "addresses",
                                List.of(nacos.address()),
                                "transport",
                                "poll",
                                "vport",
                                vport))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.vport.default").value(8080))
                .andExpect(jsonPath("$.data.vport.services[0].name").value("demo-svc"))
                .andExpect(jsonPath("$.data.vport.services[0].value").value(9090));
    }

    @Test
    void httpRegistryTypeIsAcceptedAndNotifyTriggersReconcile() throws Exception {
        mockMvc.perform(post("/api/v1/registries")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(Map.of(
                                "name",
                                "reg-http",
                                "type",
                                "http",
                                "addresses",
                                List.of("127.0.0.1:1"),
                                "poll_interval_sec",
                                3600))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.type").value("http"));

        mockMvc.perform(post("/api/v1/registries")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(
                                Map.of("name", "reg-x", "type", "ldap", "addresses", List.of("127.0.0.1:1")))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/registries/reg-http/notify")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"services\":[\"svc\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.triggered").isArray());

        mockMvc.perform(post("/api/v1/registries/reg-http/notify").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
    }

    @Test
    void registryVportRejectsInvalidValues() throws Exception {
        postJson(
                        "/api/v1/registries",
                        Map.of(
                                "name",
                                "reg-bad-vport",
                                "addresses",
                                List.of(nacos.address()),
                                "vport",
                                Map.of("default", 70000)))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/registries",
                        Map.of(
                                "name",
                                "reg-bad-vport",
                                "addresses",
                                List.of(nacos.address()),
                                "vport",
                                Map.of(
                                        "services",
                                        List.of(
                                                Map.of("name", "svc", "value", 9090),
                                                Map.of("name", "SVC", "value", 9091)))))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/registries",
                        Map.of(
                                "name",
                                "reg-bad-vport",
                                "addresses",
                                List.of(nacos.address()),
                                "vport",
                                Map.of("services", List.of(Map.of("name", "svc", "value", 0)))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void deleteWithoutCleanupKeepsKongObjects() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isCreated());
        postJson("/api/v1/subscriptions/sub-a/sync", Map.of("services", List.of("demo-svc")))
                .andExpect(status().isOk());
        awaitSynced("sub-a");
        String upstream = "nacos.nacos-a.public.demo-svc";

        mockMvc.perform(delete("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist())
                .andExpect(jsonPath("$.success").value(true));

        assertThat(kong.hasUpstream(upstream)).isTrue();
        assertThat(kong.targetsOf(upstream)).isNotEmpty();
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
    }

    @Test
    void cleanupDryRunListsPlanWithoutExecuting() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        seedCleanupFixture("sub-a");

        mockMvc.perform(delete("/api/v1/subscriptions/sub-a?cleanup=true&dryRun=true")
                        .header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.subscription").value("sub-a"))
                .andExpect(jsonPath("$.data.dry_run").value(true))
                .andExpect(jsonPath("$.data.deleted[0].upstream").value("nacos.nacos-a.public.demo-svc"))
                .andExpect(jsonPath("$.data.deleted[0].targets[0]").value("10.0.0.1:8001"))
                .andExpect(jsonPath("$.data.skipped[0].upstream").value("nacos.nacos-a.public.user-svc"))
                .andExpect(jsonPath("$.data.skipped[0].referenced_by[0]").value("web-svc"))
                .andExpect(jsonPath("$.data.warnings[0].upstream").value("existing.upstream"));

        assertThat(kong.hasUpstream("nacos.nacos-a.public.demo-svc")).isTrue();
        assertThat(kong.targetsOf("nacos.nacos-a.public.demo-svc")).isNotEmpty();
        assertThat(kong.hasUpstream("nacos.nacos-a.public.user-svc")).isTrue();
        assertThat(kong.hasUpstream("existing.upstream")).isTrue();
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
        assertThat(kong.operations()).isEmpty();
    }

    @Test
    void cleanupExecutesWithMixedOutcomeAndOrder() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        seedCleanupFixture("sub-a");
        doAnswer(invocation -> {
                    assertThat(kong.operations())
                            .as("engine stop must precede Kong cleanup")
                            .isEmpty();
                    return invocation.callRealMethod();
                })
                .when(subscriptionManager)
                .remove("sub-a");

        mockMvc.perform(delete("/api/v1/subscriptions/sub-a?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dry_run").value(false))
                .andExpect(jsonPath("$.data.deleted[0].upstream").value("nacos.nacos-a.public.demo-svc"))
                .andExpect(jsonPath("$.data.deleted[0].targets[0]").value("10.0.0.1:8001"))
                .andExpect(jsonPath("$.data.skipped[0].upstream").value("nacos.nacos-a.public.user-svc"))
                .andExpect(jsonPath("$.data.skipped[0].reason").value("referenced by Kong service"))
                .andExpect(jsonPath("$.data.warnings[0].upstream").value("existing.upstream"))
                .andExpect(jsonPath("$.data.warnings[0].reason").isNotEmpty());

        assertThat(kong.hasUpstream("nacos.nacos-a.public.demo-svc")).isFalse();
        assertThat(kong.targetsOf("nacos.nacos-a.public.demo-svc")).isEmpty();
        assertThat(kong.hasUpstream("nacos.nacos-a.public.user-svc")).isTrue();
        assertThat(kong.hasUpstream("existing.upstream")).isTrue();
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
        assertThat(kong.operations())
                .containsExactly(
                        "delete-target:nacos.nacos-a.public.demo-svc/10.0.0.1:8001",
                        "delete-upstream:nacos.nacos-a.public.demo-svc");
    }

    @Test
    void cleanupOnSubscriptionWithoutKongObjectsReturnsEmptyReport() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        postJson("/api/v1/subscriptions", subscription("sub-empty", List.of("demo-svc")))
                .andExpect(status().isCreated());

        mockMvc.perform(delete("/api/v1/subscriptions/sub-empty?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dry_run").value(false))
                .andExpect(jsonPath("$.data.deleted").isEmpty())
                .andExpect(jsonPath("$.data.skipped").isEmpty())
                .andExpect(jsonPath("$.data.warnings").isEmpty());
        mockMvc.perform(get("/api/v1/subscriptions/sub-empty").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
    }

    private void seedCleanupFixture(String name) throws Exception {
        kong.addUpstream("nacos.nacos-a.public.demo-svc", List.of("nacos-sync", "nacos-sync:" + name));
        kong.addTargetDirect("nacos.nacos-a.public.demo-svc", "10.0.0.1:8001", 100);
        kong.addUpstream("nacos.nacos-a.public.user-svc", List.of("nacos-sync", "nacos-sync:" + name));
        kong.addTargetDirect("nacos.nacos-a.public.user-svc", "10.0.0.2:8001", 100);
        kong.addUpstream("existing.upstream", List.of("nacos-sync", "nacos-sync:" + name));
        kong.addService("web-svc", "nacos.nacos-a.public.user-svc");
        postJson("/api/v1/subscriptions", subscription(name, List.of("demo-svc", "user-svc")))
                .andExpect(status().isCreated());
    }

    private Map<String, Object> subscription(String name, List<String> services) {
        return Map.of("name", name, "kong_cluster", "kong-a", "registry", "nacos-a", "services", services);
    }

    private void createKong(String name) throws Exception {
        postJson("/api/v1/kong-clusters", Map.of("name", name, "admin_url", kong.url()))
                .andExpect(status().isCreated());
    }

    private void createRegistry(String name) throws Exception {
        postJson("/api/v1/registries", Map.of("name", name, "addresses", List.of(nacos.address()), "transport", "poll"))
                .andExpect(status().isCreated());
    }

    private void awaitSynced(String name) throws Exception {
        TestBackends.await(() -> mockMvc.perform(
                        get("/api/v1/subscriptions/" + name + "/status").header(KEY_HEADER, KEY))
                .andReturn()
                .getResponse()
                .getContentAsString()
                .contains("\"state\":\"synced\""));
    }

    private ResultActions postJson(String path, Object body) throws Exception {
        return mockMvc.perform(post(path)
                .header(KEY_HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonCodec.write(body)));
    }

    /** 轮询等待某 Kong 上的 upstream target 权重到达期望值(供复制目标测试类复用)。 */
    @SuppressWarnings("IllegalCatch")
    static void awaitWeight(TestBackends.FakeKong backend, String upstream, int weight) throws Exception {
        TestBackends.await(() -> backend.targetsOf(upstream).size() == 1
                && backend.targetsOf(upstream).values().iterator().next().weight() == weight);
    }
}
