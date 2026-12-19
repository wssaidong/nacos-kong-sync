package io.github.wssaidong.nacossync.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.e2e.AppApi.ApiResult;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 参考 Higress Nacos 服务注册能力的真实容器 E2E:
 * 通配符自动发现(1.x/2.x v1 服务列表与 3.x admin 服务列表)、VPort、mcp-bridge 资源过滤。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "nks.api-key=e2e-key",
            "nks.data-dir=target/e2e-data",
            "nks.secret-dir=target/e2e-secrets",
            "logging.level.root=WARN"
        })
class HigressFeaturesE2EIT {

    private static final String API_KEY = "e2e-key";
    private static final Duration SYNC_TIMEOUT = Duration.ofSeconds(20);
    private static final String GROUP = "DEFAULT_GROUP";
    private static final String NS = "public";
    private static final String DB_URL = "jdbc:sqlite:target/e2e-data/higress-" + System.nanoTime() + ".db";

    private static E2EStack stack;

    @LocalServerPort
    private int port;

    private E2ESession session;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> DB_URL);
    }

    @BeforeAll
    static void startStack() {
        stack = E2EStack.get();
    }

    @BeforeEach
    void setUp() {
        session = new E2ESession(port, API_KEY, stack);
    }

    @AfterEach
    void tearDown() {
        if (session != null) {
            session.cleanup();
        }
    }

    @Test
    void wildcardDiscoversNacos255ServicesDynamically() throws Exception {
        session.createKong("e2e-k-wild255", stack.kong392AdminUrl());
        session.createRegistry("e2e-n-wild255", stack.nacos255Address(), null, "poll", 1, null, null);
        session.createSubscription("e2e-sub-wild255", "e2e-k-wild255", "e2e-n-wild255", "*", false, 0);
        session.nacos255().register("auto-a", GROUP, NS, "10.60.0.1", 8001, 1.0, true, true, true);
        session.nacos255().register("auto-b", GROUP, NS, "10.60.0.2", 8002, 1.0, true, true, true);

        session.awaitServiceState("e2e-sub-wild255", "auto-a", "synced", SYNC_TIMEOUT);
        session.awaitServiceState("e2e-sub-wild255", "auto-b", "synced", SYNC_TIMEOUT);
        String upA = upstream("e2e-n-wild255", "auto-a");
        String upB = upstream("e2e-n-wild255", "auto-b");
        session.awaitKongTargets(session.kong392(), upA, Map.of("10.60.0.1:8001", 100), SYNC_TIMEOUT);
        session.awaitKongTargets(session.kong392(), upB, Map.of("10.60.0.2:8002", 100), SYNC_TIMEOUT);

        session.nacos255().deregister("auto-b", GROUP, NS, "10.60.0.2", 8002, true);
        session.awaitServiceState("e2e-sub-wild255", "auto-b", "drained", SYNC_TIMEOUT);
        assertThat(session.kong392().targetWeights(upB)).isEmpty();
        assertThat(session.kong392().targetWeights(upA)).containsEntry("10.60.0.1:8001", 100);
    }

    @Test
    void wildcardDiscoversNacos331ServicesWithAuth() throws Exception {
        session.createKong("e2e-k-wild331", stack.kong392AdminUrl());
        session.createRegistry(
                "e2e-n-wild331",
                stack.nacos331Address(),
                null,
                "poll",
                1,
                E2EStack.NACOS3_USER,
                E2EStack.NACOS3_SECRET_NAME);
        session.createSubscription("e2e-sub-wild331", "e2e-k-wild331", "e2e-n-wild331", "*", false, 0);
        session.nacos331().register("auto3-svc", GROUP, NS, "10.61.0.1", 8001, 1.0, true, true, true);
        session.awaitServiceState("e2e-sub-wild331", "auto3-svc", "synced", SYNC_TIMEOUT);
        session.awaitKongTargets(
                session.kong392(), upstream("e2e-n-wild331", "auto3-svc"), Map.of("10.61.0.1:8001", 100), SYNC_TIMEOUT);
    }

    @Test
    void vportOverridesDefaultAndServiceSpecificTargetPorts() throws Exception {
        Map<String, Object> vport =
                Map.of("default", 18080, "services", List.of(Map.of("name", "vport-a", "value", 19090)));
        ApiResult created =
                session.createRegistry("e2e-n-vport", stack.nacos255Address(), null, "poll", 1, null, null, vport);
        assertThat(created.data().path("vport").path("default").asInt()).isEqualTo(18080);
        session.createKong("e2e-k-vport", stack.kong392AdminUrl());
        session.nacos255().register("vport-a", GROUP, NS, "10.62.0.1", 8001, 1.0, true, true, true);
        session.nacos255().register("vport-b", GROUP, NS, "10.62.0.2", 8002, 1.0, true, true, true);
        session.createSubscription("e2e-sub-vport", "e2e-k-vport", "e2e-n-vport", List.of("vport-a", "vport-b"));
        session.awaitServiceState("e2e-sub-vport", "vport-a", "synced", SYNC_TIMEOUT);
        session.awaitServiceState("e2e-sub-vport", "vport-b", "synced", SYNC_TIMEOUT);
        session.awaitKongTargets(
                session.kong392(), upstream("e2e-n-vport", "vport-a"), Map.of("10.62.0.1:19090", 100), SYNC_TIMEOUT);
        session.awaitKongTargets(
                session.kong392(), upstream("e2e-n-vport", "vport-b"), Map.of("10.62.0.2:18080", 100), SYNC_TIMEOUT);
    }

    @Test
    void mcpBridgeRegistrationResourceIsFilteredFromTargets() throws Exception {
        session.createKong("e2e-k-mcp", stack.kong392AdminUrl());
        session.createRegistry("e2e-n-mcp", stack.nacos255Address(), null, "poll", 1, null, null);
        session.nacos255().register("mcp-svc", GROUP, NS, "10.63.0.1", 8001, 1.0, true, true, false);
        session.nacos255()
                .register(
                        "mcp-svc",
                        GROUP,
                        NS,
                        "10.63.0.2",
                        8002,
                        1.0,
                        true,
                        true,
                        false,
                        Map.of("register-resource", "mcp-bridge"));
        session.createSubscription("e2e-sub-mcp", "e2e-k-mcp", "e2e-n-mcp", List.of("mcp-svc"), false, 0);
        session.awaitServiceState("e2e-sub-mcp", "mcp-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n-mcp", "mcp-svc");
        session.awaitKongTargets(session.kong392(), up, Map.of("10.63.0.1:8001", 100), SYNC_TIMEOUT);
        assertThat(session.kong392().targetWeights(up)).doesNotContainKey("10.63.0.2:8002");

        session.nacos255().deregister("mcp-svc", GROUP, NS, "10.63.0.1", 8001, false);
        var empty = session.awaitServiceState("e2e-sub-mcp", "mcp-svc", "empty", Duration.ofSeconds(10));
        assertThat(empty.path("reason").asText()).isEqualTo("all_filtered");
        session.awaitServiceState("e2e-sub-mcp", "mcp-svc", "drained", Duration.ofSeconds(20));
        assertThat(session.kong392().targetWeights(up)).isEmpty();
    }

    private static String upstream(String registry, String service) {
        return "nacos." + registry + ".public." + service;
    }
}
