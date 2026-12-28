package io.github.wssaidong.nacossync.api;

import static org.assertj.core.api.Assertions.assertThat;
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
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * 复制规则验收(issue 27):CRUD 与守卫、扇出同步、status/events 按集群、向后兼容红线、cleanup 全目标遍历。
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class ReplicationTargetWebTest {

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
    private FakeKong kongB;
    private FakeNacos nacos;

    @BeforeEach
    void startBackends() throws IOException {
        kong = new FakeKong();
        kongB = new FakeKong();
        nacos = new FakeNacos();
        kong.start();
        kongB.start();
        nacos.start();
    }

    @AfterEach
    void stopBackends() throws IOException {
        kong.stop();
        kongB.stop();
        nacos.stop();
    }

    private void createKong(String name, FakeKong backend) throws Exception {
        postJson("/api/v1/kong-clusters", Map.of("name", name, "admin_url", backend.url()))
                .andExpect(status().isCreated());
    }

    private void createRegistry() throws Exception {
        postJson(
                        "/api/v1/registries",
                        Map.of("name", "nacos-a", "addresses", List.of(nacos.address()), "transport", "poll"))
                .andExpect(status().isCreated());
    }

    private void createSubscription(String name) throws Exception {
        postJson(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                name,
                                "kong_cluster",
                                "kong-a",
                                "registry",
                                "nacos-a",
                                "services",
                                List.of("demo-svc")))
                .andExpect(status().isCreated());
    }

    private ResultActions postJson(String path, Object body) throws Exception {
        return mockMvc.perform(post(path)
                .header(KEY_HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonCodec.write(body)));
    }

    private ResultActions putJson(String path, Object body) throws Exception {
        return mockMvc.perform(put(path)
                .header(KEY_HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonCodec.write(body)));
    }

    private String bodyOf(ResultActions actions) throws Exception {
        return actions.andReturn().getResponse().getContentAsString();
    }

    @SuppressWarnings("IllegalCatch")
    private static void awaitStateSynced(MockMvc mvc, String subscription) throws Exception {
        // 必须严格匹配顶层聚合 state:子串匹配会被 per-target 的 "synced" 误判为整体已同步(issue 51)
        TestBackends.await(() -> {
            try {
                String body = mvc.perform(get("/api/v1/subscriptions/" + subscription + "/status")
                                .header(KEY_HEADER, KEY))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
                JsonNode data = JsonCodec.MAPPER.readTree(body).path("data");
                return "synced".equals(data.path("state").asText(""))
                        && data.path("targets").size() > 0;
            } catch (Exception e) {
                return false;
            }
        });
    }

    @SuppressWarnings("IllegalCatch")
    private static void awaitEventTotal(MockMvc mvc, String subscription, int total) throws Exception {
        TestBackends.await(() -> {
            try {
                String body = mvc.perform(get("/api/v1/subscriptions/" + subscription + "/events")
                                .header(KEY_HEADER, KEY))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
                return body.contains("\"total\":" + total);
            } catch (Exception e) {
                return false;
            }
        });
    }

    @Test
    void addTargetValidationAndReferenceGuards() throws Exception {
        createKong("kong-a", kong);
        createKong("kong-b", kongB);
        createRegistry();
        createSubscription("sub-a");

        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "kong-a"))
                .andExpect(status().isConflict());
        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "missing-cluster"))
                .andExpect(status().isNotFound());
        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "Bad_Cluster"))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", ""))
                .andExpect(status().isBadRequest());
        postJson(
                        "/api/v1/subscriptions/sub-a/targets",
                        Map.of(
                                "kong_cluster",
                                "kong-b",
                                "config_override",
                                Map.of("sync_policy", Map.of("weight_strategy", "bogus"))))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/subscriptions/missing/targets", Map.of("kong_cluster", "kong-b"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/subscriptions/sub-a/targets").header(KEY_HEADER, KEY))
                .andExpect(status().isBadRequest());
    }

    @Test
    void addTargetRejectsDuplicateAndForeignUpstream() throws Exception {
        createKong("kong-a", kong);
        createKong("kong-b", kongB);
        createRegistry();
        createSubscription("sub-a");

        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "kong-b"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.kong_cluster").value("kong-b"))
                .andExpect(jsonPath("$.data.enabled").value(true));
        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "kong-b"))
                .andExpect(status().isConflict());

        kongB.addUpstream("nacos.nacos-a.public.demo-svc", List.of("manual"));
        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "kong-b", "enabled", false))
                .andExpect(status().isConflict());
    }

    @Test
    void targetLifecycleUpdateAndRemove() throws Exception {
        createKong("kong-a", kong);
        createKong("kong-b", kongB);
        createRegistry();
        createSubscription("sub-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));

        mockMvc.perform(get("/api/v1/subscriptions/sub-a/targets").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        postJson(
                        "/api/v1/subscriptions/sub-a/targets",
                        Map.of(
                                "kong_cluster",
                                "kong-b",
                                "config_override",
                                Map.of("sync_policy", Map.of("weight_strategy", "fixed", "fixed_weight", 50))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.config_override.sync_policy.weight_strategy")
                        .value("fixed"));
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.targets[0].kong_cluster").value("kong-b"));

        putJson("/api/v1/subscriptions/sub-a/targets/kong-b", Map.of("enabled", false))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.config_override.sync_policy.weight_strategy")
                        .value("fixed"));
        putJson("/api/v1/subscriptions/sub-a/targets/kong-c", Map.of("enabled", true))
                .andExpect(status().isNotFound());

        mockMvc.perform(delete("/api/v1/subscriptions/sub-a/targets/kong-b").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kong_cluster").value("kong-b"));
        mockMvc.perform(delete("/api/v1/subscriptions/sub-a/targets/kong-b").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/targets").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.targets").doesNotExist());
    }

    @Test
    void fanOutSyncConvergesBothClusters() throws Exception {
        createKong("kong-a", kong);
        createKong("kong-b", kongB);
        createRegistry();
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        createSubscription("sub-a");
        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "kong-b"))
                .andExpect(status().isCreated());
        String upstream = "nacos.nacos-a.public.demo-svc";

        postJson("/api/v1/subscriptions/sub-a/sync", Map.of("services", List.of("demo-svc")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.triggered[0]").value("demo-svc"));
        AdminApiWebTest.awaitWeight(kong, upstream, 200);
        AdminApiWebTest.awaitWeight(kongB, upstream, 200);

        nacos.setInstances(new Instance("10.0.0.1", 8001, 3.5, true, true));
        postJson("/api/v1/subscriptions/sub-a/sync", Map.of()).andExpect(status().isOk());
        AdminApiWebTest.awaitWeight(kong, upstream, 350);
        AdminApiWebTest.awaitWeight(kongB, upstream, 350);
    }

    @Test
    void fanOutStatusPerTargetAndEventsByCluster() throws Exception {
        createKong("kong-a", kong);
        createKong("kong-b", kongB);
        createRegistry();
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        createSubscription("sub-a");
        postJson("/api/v1/subscriptions/sub-a/targets", Map.of("kong_cluster", "kong-b"))
                .andExpect(status().isCreated());
        postJson("/api/v1/subscriptions/sub-a/sync", Map.of()).andExpect(status().isOk());
        String upstream = "nacos.nacos-a.public.demo-svc";
        AdminApiWebTest.awaitWeight(kong, upstream, 200);
        AdminApiWebTest.awaitWeight(kongB, upstream, 200);
        awaitStateSynced(mockMvc, "sub-a");

        mockMvc.perform(get("/api/v1/subscriptions/sub-a/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("synced"))
                .andExpect(jsonPath("$.data.targets.length()").value(2))
                .andExpect(jsonPath("$.data.targets[0].cluster").value("kong-a"))
                .andExpect(jsonPath("$.data.targets[0].state").value("synced"))
                .andExpect(jsonPath("$.data.targets[1].cluster").value("kong-b"))
                .andExpect(jsonPath("$.data.targets[1].state").value("synced"));

        awaitEventTotal(mockMvc, "sub-a", 2);
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/events?cluster=kong-b").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].cluster").value("kong-b"))
                .andExpect(jsonPath("$.data.items[0].upstream").value(upstream));
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/events?cluster=kong-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].cluster").value("kong-a"));
    }

    @Test
    void ruleLessViewAndStatusKeepLegacyShape() throws Exception {
        createKong("kong-a", kong);
        createRegistry();
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        createSubscription("sub-cb");

        String view = bodyOf(mockMvc.perform(get("/api/v1/subscriptions/sub-cb").header(KEY_HEADER, KEY))
                .andExpect(status().isOk()));
        assertThat(view)
                .doesNotContain("\"targets\"")
                .contains("\"name\"")
                .contains("\"kong_cluster\"")
                .contains("\"registry\"")
                .contains("\"namespace\"")
                .contains("\"group\"")
                .contains("\"services\"")
                .contains("\"adopt_existing\"")
                .contains("\"upstream_config\"")
                .contains("\"empty_grace_sec\"")
                .contains("\"enabled\"")
                .contains("\"discover_all\"")
                .contains("\"sync_policy\"");

        String status = bodyOf(
                mockMvc.perform(get("/api/v1/subscriptions/sub-cb/status").header(KEY_HEADER, KEY))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.services[0].service").value("demo-svc")));
        assertThat(status).doesNotContain("\"targets\"");
    }

    @Test
    void ruleLessEventsAndCleanupKeepLegacyShape() throws Exception {
        createKong("kong-a", kong);
        createRegistry();
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        createSubscription("sub-cb");
        postJson("/api/v1/subscriptions/sub-cb/sync", Map.of()).andExpect(status().isOk());
        awaitEventTotal(mockMvc, "sub-cb", 1);

        String events = bodyOf(
                mockMvc.perform(get("/api/v1/subscriptions/sub-cb/events").header(KEY_HEADER, KEY))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.data.items[0].subscription").value("sub-cb"))
                        .andExpect(jsonPath("$.data.items[0].action").value("add"))
                        .andExpect(jsonPath("$.data.items[0].cluster").value("kong-a")));
        assertThat(events)
                .contains("\"service\"")
                .contains("\"upstream\"")
                .contains("\"target_id\"")
                .contains("\"weight_after\"")
                .contains("\"created_at\"");

        mockMvc.perform(delete("/api/v1/subscriptions/sub-cb").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
        seedCleanupUpstreams("sub-cb2");
        createSubscription("sub-cb2");
        String report = bodyOf(mockMvc.perform(
                        delete("/api/v1/subscriptions/sub-cb2?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deleted[0].upstream").value("nacos.nacos-a.public.demo-svc"))
                .andExpect(jsonPath("$.data.skipped[0].upstream").value("nacos.nacos-a.public.user-svc"))
                .andExpect(jsonPath("$.data.warnings[0].upstream").value("existing.upstream")));
        assertThat(report).doesNotContain("\"cluster\"");
    }

    @Test
    void cleanupDryRunCoversAllTargets() throws Exception {
        createKong("kong-a", kong);
        createKong("kong-b", kongB);
        createRegistry();
        createSubscription("sub-multi");
        postJson("/api/v1/subscriptions/sub-multi/targets", Map.of("kong_cluster", "kong-b"))
                .andExpect(status().isCreated());
        seedManagedUpstream(kong, "sub-multi", "demo-svc");
        seedManagedUpstream(kongB, "sub-multi", "demo-svc");

        String report = bodyOf(mockMvc.perform(delete("/api/v1/subscriptions/sub-multi?cleanup=true&dryRun=true")
                        .header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.dry_run").value(true))
                .andExpect(jsonPath("$.data.targets.length()").value(2))
                .andExpect(jsonPath("$.data.targets[0].cluster").value("kong-a"))
                .andExpect(jsonPath("$.data.targets[1].cluster").value("kong-b"))
                .andExpect(jsonPath("$.data.deleted.length()").value(2)));
        assertThat(report).contains("nacos.nacos-a.public.demo-svc");
        assertThat(kong.hasUpstream("nacos.nacos-a.public.demo-svc")).isTrue();
        assertThat(kongB.hasUpstream("nacos.nacos-a.public.demo-svc")).isTrue();
        mockMvc.perform(get("/api/v1/subscriptions/sub-multi").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
    }

    @Test
    void cleanupRemovesAllTargetsAndGuardsClusterDeletion() throws Exception {
        createKong("kong-a", kong);
        createKong("kong-b", kongB);
        createRegistry();
        createSubscription("sub-multi");
        postJson("/api/v1/subscriptions/sub-multi/targets", Map.of("kong_cluster", "kong-b"))
                .andExpect(status().isCreated());
        seedManagedUpstream(kong, "sub-multi", "demo-svc");
        seedManagedUpstream(kongB, "sub-multi", "demo-svc");
        kongB.addUpstream("nacos.nacos-a.public.user-svc", List.of("nacos-sync", "nacos-sync:sub-multi"));
        kongB.addTargetDirect("nacos.nacos-a.public.user-svc", "10.0.0.2:8001", 100);
        kongB.addService("web-svc", "nacos.nacos-a.public.user-svc");

        mockMvc.perform(delete("/api/v1/kong-clusters/kong-b").header(KEY_HEADER, KEY))
                .andExpect(status().isConflict());
        mockMvc.perform(delete("/api/v1/subscriptions/sub-multi?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.targets.length()").value(2))
                .andExpect(jsonPath("$.data.targets[0].deleted[0].upstream").value("nacos.nacos-a.public.demo-svc"))
                .andExpect(jsonPath("$.data.targets[1].cluster").value("kong-b"))
                .andExpect(jsonPath("$.data.targets[1].skipped[0].upstream").value("nacos.nacos-a.public.user-svc"))
                .andExpect(jsonPath("$.data.deleted.length()").value(2))
                .andExpect(jsonPath("$.data.skipped.length()").value(1));
        assertThat(kong.hasUpstream("nacos.nacos-a.public.demo-svc")).isFalse();
        assertThat(kongB.hasUpstream("nacos.nacos-a.public.demo-svc")).isFalse();
        mockMvc.perform(get("/api/v1/subscriptions/sub-multi").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete("/api/v1/kong-clusters/kong-b").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
    }

    private void seedManagedUpstream(FakeKong backend, String tag, String service) {
        String upstream = "nacos.nacos-a.public." + service;
        backend.addUpstream(upstream, List.of("nacos-sync", "nacos-sync:" + tag));
        backend.addTargetDirect(upstream, "10.0.0.1:8001", 100);
    }

    private void seedCleanupUpstreams(String tag) {
        seedManagedUpstream(kong, tag, "demo-svc");
        kong.addUpstream("nacos.nacos-a.public.user-svc", List.of("nacos-sync", "nacos-sync:" + tag));
        kong.addTargetDirect("nacos.nacos-a.public.user-svc", "10.0.0.2:8001", 100);
        kong.addUpstream("existing.upstream", List.of("nacos-sync", "nacos-sync:" + tag));
        kong.addService("web-svc", "nacos.nacos-a.public.user-svc");
    }
}
