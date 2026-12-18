package io.github.wssaidong.nacossync.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.e2e.AppApi.ApiResult;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/**
 * 完整端到端测试:真实应用 + 真实管理 API + 真实 Kong 3.9.2/3.0.1 + 真实 Nacos 2.5.5/3.3.1。
 * 覆盖设计第 14 节的端到端场景与版本矩阵;仅在 -Pit profile 下运行。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "nks.api-key=e2e-key",
            "nks.data-dir=target/e2e-data",
            "nks.secret-dir=target/e2e-secrets",
            "logging.level.root=WARN"
        })
class FullStackE2EIT {

    private static final String API_KEY = "e2e-key";
    private static final Duration SYNC_TIMEOUT = Duration.ofSeconds(20);
    private static final String DB_URL = "jdbc:sqlite:target/e2e-data/fullstack-" + System.nanoTime() + ".db";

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
    void scenarios1to4MultiClusterAndMultiRegistryIsolation() throws Exception {
        ApiResult kong392 = session.createKong("e2e-k392", stack.kong392AdminUrl());
        ApiResult kong301 = session.createKong("e2e-k301", stack.kong301AdminUrl());
        assertThat(kong392.data().path("version").asText()).isEqualTo("3.9.2");
        assertThat(kong301.data().path("version").asText()).isEqualTo("3.0.1");

        ApiResult n255 = session.createRegistry("e2e-n255", stack.nacos255Address(), null, "poll", 1, null, null);
        ApiResult n331 = session.createRegistry(
                "e2e-n331",
                stack.nacos331Address(),
                null,
                "poll",
                1,
                E2EStack.NACOS3_USER,
                E2EStack.NACOS3_SECRET_NAME);
        assertThat(n255.data().path("version").asText()).isEqualTo("2.x");
        assertThat(n331.data().path("version").asText()).isEqualTo("3.x");
        assertThat(n331.data().path("effective_transport").asText()).isEqualTo("poll");
        assertThat(n331.raw()).doesNotContain(E2EStack.NACOS3_PASSWORD);
        assertThat(session.api()
                        .get("/api/v1/registries/e2e-n331/status")
                        .data()
                        .path("connected")
                        .asBoolean())
                .isTrue();

        session.nacos255().register("demo-svc", "DEFAULT_GROUP", "public", "10.10.0.1", 8001, 1.0, true, true, true);
        session.nacos331().register("demo-svc", "DEFAULT_GROUP", "public", "10.20.0.1", 8002, 2.0, true, true, true);

        session.createSubscription("e2e-sub-255", "e2e-k392", "e2e-n255", List.of("demo-svc"));
        session.createSubscription("e2e-sub-331-392", "e2e-k392", "e2e-n331", List.of("demo-svc"));
        session.createSubscription("e2e-sub-331-301", "e2e-k301", "e2e-n331", List.of("demo-svc"));
        session.awaitServiceState("e2e-sub-255", "demo-svc", "synced", SYNC_TIMEOUT);
        session.awaitServiceState("e2e-sub-331-392", "demo-svc", "synced", SYNC_TIMEOUT);
        session.awaitServiceState("e2e-sub-331-301", "demo-svc", "synced", SYNC_TIMEOUT);

        String up255 = "nacos.e2e-n255.public.demo-svc";
        String up331 = "nacos.e2e-n331.public.demo-svc";
        session.awaitKongTargets(session.kong392(), up255, Map.of("10.10.0.1:8001", 100), SYNC_TIMEOUT);
        session.awaitKongTargets(session.kong392(), up331, Map.of("10.20.0.1:8002", 200), SYNC_TIMEOUT);
        session.awaitKongTargets(session.kong301(), up331, Map.of("10.20.0.1:8002", 200), SYNC_TIMEOUT);
        assertThat(session.kong301().findUpstream(up255)).isEmpty();
        assertThat(session.kong392().findUpstream(up255)).isPresent();
        assertThat(session.kong392().findUpstream(up331)).isPresent();
        assertThat(session.kong301().findUpstream(up331)).isPresent();
    }

    @Test
    void scenario5UpstreamNameConflictReturns409() throws Exception {
        session.createKong("e2e-k392-5", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-5", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("owned-svc", "10.10.1.1", 8001, 1.0, true, true);
        session.createSubscription("e2e-sub-a5", "e2e-k392-5", "e2e-n255-5", List.of("owned-svc"));
        session.awaitServiceState("e2e-sub-a5", "owned-svc", "synced", SYNC_TIMEOUT);

        ApiResult conflict = session.api()
                .post(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "e2e-sub-b5",
                                "kong_cluster",
                                "e2e-k392-5",
                                "registry",
                                "e2e-n255-5",
                                "services",
                                Map.of("other-svc", upstream("e2e-n255-5", "owned-svc"))));
        assertThat(conflict.status()).isEqualTo(409);
        assertThat(conflict.message()).contains("already managed");
    }

    @Test
    void scenario6OwnershipAdoptionAndLeftoverTakeover() throws Exception {
        session.createKong("e2e-k392-6", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-6", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("foreign-svc", "10.10.1.2", 8002, 1.0, true, true);
        register255("leftover-svc", "10.10.1.3", 8003, 1.0, true, true);
        session.kong392().createUpstreamDirect("foreign.upstream", List.of("manual"));
        ApiResult conflict = session.api()
                .post(
                        "/api/v1/subscriptions",
                        Map.of(
                                "name",
                                "e2e-sub-c6",
                                "kong_cluster",
                                "e2e-k392-6",
                                "registry",
                                "e2e-n255-6",
                                "services",
                                Map.of("foreign-svc", "foreign.upstream")));
        assertThat(conflict.status()).isEqualTo(409);

        session.createSubscription(
                "e2e-sub-c6", "e2e-k392-6", "e2e-n255-6", Map.of("foreign-svc", "foreign.upstream"), true, 300);
        session.awaitServiceState("e2e-sub-c6", "foreign-svc", "synced", SYNC_TIMEOUT);
        assertThat(session.kong392()
                        .findUpstream("foreign.upstream")
                        .orElseThrow()
                        .tags())
                .contains("nacos-sync", "nacos-sync:e2e-sub-c6");
        session.awaitKongTargets(session.kong392(), "foreign.upstream", Map.of("10.10.1.2:8002", 100), SYNC_TIMEOUT);

        session.kong392().createUpstreamDirect("leftover.upstream", List.of("nacos-sync", "nacos-sync:old"));
        session.createSubscription(
                "e2e-sub-d6", "e2e-k392-6", "e2e-n255-6", Map.of("leftover-svc", "leftover.upstream"), false, 300);
        session.awaitServiceState("e2e-sub-d6", "leftover-svc", "synced", SYNC_TIMEOUT);
        assertThat(session.kong392()
                        .findUpstream("leftover.upstream")
                        .orElseThrow()
                        .tags())
                .contains("nacos-sync:e2e-sub-d6");
        session.awaitKongTargets(session.kong392(), "leftover.upstream", Map.of("10.10.1.3:8003", 100), SYNC_TIMEOUT);
    }

    @Test
    void scenarios7and8InstanceWeightChangesAndDeregistration() throws Exception {
        session.createKong("e2e-k392-7", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-7", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("chg-svc", "10.10.2.1", 8001, 2.0, true, false);
        session.createSubscription("e2e-sub-chg7", "e2e-k392-7", "e2e-n255-7", List.of("chg-svc"));
        session.awaitServiceState("e2e-sub-chg7", "chg-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n255-7", "chg-svc");
        session.awaitKongTargets(session.kong392(), up, Map.of("10.10.2.1:8001", 200), SYNC_TIMEOUT);

        session.nacos255().update("chg-svc", GROUP, NS, "10.10.2.1", 8001, 3.5, true, true, false);
        session.awaitKongTargets(session.kong392(), up, Map.of("10.10.2.1:8001", 350), SYNC_TIMEOUT);
        register255("chg-svc", "10.10.2.2", 8002, 1.0, true, false);
        session.awaitKongTargets(
                session.kong392(), up, Map.of("10.10.2.1:8001", 350, "10.10.2.2:8002", 100), SYNC_TIMEOUT);

        session.nacos255().update("chg-svc", GROUP, NS, "10.10.2.1", 8001, 0.0, true, true, false);
        session.awaitKongTargets(session.kong392(), up, Map.of("10.10.2.2:8002", 100), SYNC_TIMEOUT);
        session.nacos255().update("chg-svc", GROUP, NS, "10.10.2.1", 8001, 2.0, true, true, false);
        session.awaitKongTargets(
                session.kong392(), up, Map.of("10.10.2.1:8001", 200, "10.10.2.2:8002", 100), SYNC_TIMEOUT);

        session.nacos255().deregister("chg-svc", GROUP, NS, "10.10.2.1", 8001, false);
        session.awaitKongTargets(session.kong392(), up, Map.of("10.10.2.2:8002", 100), SYNC_TIMEOUT);
    }

    @Test
    void scenario11ManualTargetOnManagedUpstreamIsRemoved() throws Exception {
        session.createKong("e2e-k392-11", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-11", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("drift-svc", "10.10.2.9", 8009, 1.0, true, true);
        session.createSubscription("e2e-sub-11", "e2e-k392-11", "e2e-n255-11", List.of("drift-svc"));
        session.awaitServiceState("e2e-sub-11", "drift-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n255-11", "drift-svc");
        session.kong392().addTargetDirect(up, "10.99.99.99:9999", 100);
        assertThat(session.kong392().targetWeights(up)).containsKey("10.99.99.99:9999");
        E2EAssert.until(
                "manual target removed by next reconcile",
                SYNC_TIMEOUT,
                () -> !session.kong392().targetWeights(up).containsKey("10.99.99.99:9999"));
        assertThat(session.kong392().targetWeights(up)).containsOnly(Map.entry("10.10.2.9:8009", 100));
    }

    @Test
    void scenario12EmptyGraceRecheckCancelAndDrain() throws Exception {
        session.createKong("e2e-k392-12", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-12", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("drain-svc", "10.10.3.1", 8001, 1.0, true, false);
        session.createSubscription("e2e-sub-12", "e2e-k392-12", "e2e-n255-12", List.of("drain-svc"), false, 2);
        session.awaitServiceState("e2e-sub-12", "drain-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n255-12", "drain-svc");
        Map<String, Integer> expected = Map.of("10.10.3.1:8001", 100);
        session.awaitKongTargets(session.kong392(), up, expected, SYNC_TIMEOUT);

        session.nacos255().deregister("drain-svc", GROUP, NS, "10.10.3.1", 8001, false);
        var empty = session.awaitServiceState("e2e-sub-12", "drain-svc", "empty", Duration.ofSeconds(10));
        assertThat(empty.path("reason").asText()).isEqualTo("no_instances");
        assertThat(session.kong392().targetWeights(up)).isEqualTo(expected);

        register255("drain-svc", "10.10.3.1", 8001, 1.0, true, false);
        session.awaitServiceState("e2e-sub-12", "drain-svc", "synced", SYNC_TIMEOUT);
        assertThat(session.kong392().targetWeights(up)).isEqualTo(expected);

        session.nacos255().deregister("drain-svc", GROUP, NS, "10.10.3.1", 8001, false);
        session.awaitServiceState("e2e-sub-12", "drain-svc", "drained", Duration.ofSeconds(25));
        assertThat(session.kong392().targetWeights(up)).isEmpty();
    }

    @Test
    void scenario13aAllUnhealthyWithoutMetadataDrains() throws Exception {
        session.createKong("e2e-k392-13", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-13", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("sick-svc", "10.10.4.1", 8001, 1.0, true, false);
        session.createSubscription("e2e-sub-13a", "e2e-k392-13", "e2e-n255-13", List.of("sick-svc"), false, 0);
        session.awaitServiceState("e2e-sub-13a", "sick-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n255-13", "sick-svc");
        session.awaitKongTargets(session.kong392(), up, Map.of("10.10.4.1:8001", 100), SYNC_TIMEOUT);

        register255("sick-svc", "10.10.4.1", 8001, 1.0, false, false);
        var empty = session.awaitServiceState("e2e-sub-13a", "sick-svc", "empty", Duration.ofSeconds(10));
        assertThat(empty.path("reason").asText()).isEqualTo("all_unhealthy");
        assertThat(session.kong392().targetWeights(up)).containsKey("10.10.4.1:8001");
        session.awaitServiceState("e2e-sub-13a", "sick-svc", "drained", Duration.ofSeconds(20));
        assertThat(session.kong392().targetWeights(up)).isEmpty();
    }

    @Test
    void scenario12bNegativeGraceKeepsTargetsAfterRecheck() throws Exception {
        session.createKong("e2e-k392-12b", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-12b", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("keep-svc", "10.10.3.2", 8002, 1.0, true, false);
        session.createSubscription("e2e-sub-12b", "e2e-k392-12b", "e2e-n255-12b", List.of("keep-svc"), false, -1);
        session.awaitServiceState("e2e-sub-12b", "keep-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n255-12b", "keep-svc");
        Map<String, Integer> expected = Map.of("10.10.3.2:8002", 100);
        session.awaitKongTargets(session.kong392(), up, expected, SYNC_TIMEOUT);

        session.nacos255().deregister("keep-svc", GROUP, NS, "10.10.3.2", 8002, false);
        session.awaitServiceState("e2e-sub-12b", "keep-svc", "empty", Duration.ofSeconds(10));
        Thread.sleep(7_000);
        assertThat(session.status("e2e-sub-12b").path("state").asText()).isEqualTo("empty");
        assertThat(session.kong392().targetWeights(up)).isEqualTo(expected);
    }

    @Test
    void scenario13bProtectThresholdKeepsTargetsWhenAllUnhealthy() throws Exception {
        session.createKong("e2e-k392-13b", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-13b", stack.nacos255Address(), null, "poll", 1, null, null);
        session.nacos255().createService("protect-svc", GROUP, NS, 0.99);
        register255("protect-svc", "10.10.4.2", 8001, 1.0, false, false);
        session.createSubscription("e2e-sub-13b", "e2e-k392-13b", "e2e-n255-13b", List.of("protect-svc"), false, 0);
        session.awaitServiceState("e2e-sub-13b", "protect-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n255-13b", "protect-svc");
        session.awaitKongTargets(session.kong392(), up, Map.of("10.10.4.2:8001", 100), SYNC_TIMEOUT);

        Thread.sleep(7_000);
        assertThat(session.status("e2e-sub-13b").path("state").asText()).isEqualTo("synced");
        assertThat(session.kong392().targetWeights(up)).containsEntry("10.10.4.2:8001", 100);
    }

    @Test
    void scenario14DisableAndDeleteKeepKongEntities() throws Exception {
        session.createKong("e2e-k392-14", stack.kong392AdminUrl());
        session.createRegistry("e2e-n255-14", stack.nacos255Address(), null, "poll", 1, null, null);
        register255("retain-svc", "10.10.5.1", 8001, 1.0, true, false);
        session.createSubscription("e2e-sub-14", "e2e-k392-14", "e2e-n255-14", List.of("retain-svc"), false, 0);
        session.awaitServiceState("e2e-sub-14", "retain-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n255-14", "retain-svc");
        session.awaitKongTargets(session.kong392(), up, Map.of("10.10.5.1:8001", 100), SYNC_TIMEOUT);

        session.updateSubscription("e2e-sub-14", Map.of("enabled", false));
        assertThat(session.status("e2e-sub-14").path("state").asText()).isEqualTo("disabled");
        session.nacos255().deregister("retain-svc", GROUP, NS, "10.10.5.1", 8001, false);
        Thread.sleep(7_000);
        assertThat(session.kong392().targetWeights(up)).containsEntry("10.10.5.1:8001", 100);

        assertThat(session.api().delete("/api/v1/subscriptions/e2e-sub-14").status())
                .isEqualTo(200);
        assertThat(session.api().get("/api/v1/subscriptions/e2e-sub-14").status())
                .isEqualTo(404);
        assertThat(session.kong392().findUpstream(up)).isPresent();
        assertThat(session.kong392().targetWeights(up)).containsEntry("10.10.5.1:8001", 100);
    }

    @Test
    void scenario16DataPlaneTrafficOnlyHitsOnlineInstances() throws Exception {
        GenericContainer<?> nodeA = nginxNode("node-a");
        GenericContainer<?> nodeB = nginxNode("node-b");
        try {
            session.createKong("e2e-k392-16", stack.kong392AdminUrl());
            session.createRegistry("e2e-n255-16", stack.nacos255Address(), null, "poll", 1, null, null);
            String ipA = containerIp(nodeA);
            String ipB = containerIp(nodeB);
            register255("web-svc", ipA, 80, 1.0, true, true);
            register255("web-svc", ipB, 80, 1.0, true, true);
            session.createSubscription("e2e-sub-16", "e2e-k392-16", "e2e-n255-16", List.of("web-svc"));
            session.awaitServiceState("e2e-sub-16", "web-svc", "synced", SYNC_TIMEOUT);
            String up = upstream("e2e-n255-16", "web-svc");
            session.awaitKongTargets(session.kong392(), up, Map.of(ipA + ":80", 100, ipB + ":80", 100), SYNC_TIMEOUT);
            String route = "e2e-route-16";
            String path = "/e2e-route-16";
            session.kong392().createRouteForUpstream(route, path, up);
            awaitBothNodesServed(path);

            session.nacos255().deregister("web-svc", GROUP, NS, ipA, 80, true);
            session.awaitKongTargets(session.kong392(), up, Map.of(ipB + ":80", 100), SYNC_TIMEOUT);
            for (int i = 0; i < 20; i++) {
                assertThat(session.kong392().proxyGet(path + "/")).contains("node-b");
            }
            session.kong392().deleteRouteAndService(route);
        } finally {
            nodeA.stop();
            nodeB.stop();
        }
    }

    @Test
    void scenario17VersionMatrixAcrossBackends() throws Exception {
        List<String> kongs = List.of("e2e-k392", "e2e-k301");
        List<String> nacosBackends = List.of("e2e-n255", "e2e-n331");
        int index = 0;
        for (String kongKind : kongs) {
            for (String nacosKind : nacosBackends) {
                index++;
                verifyMatrixCombo(index, kongKind, nacosKind);
            }
        }
    }

    @Test
    void nacos331AuthPollWeightUpdateAndDeregister() throws Exception {
        session.createKong("e2e-k301-n331", stack.kong301AdminUrl());
        session.createRegistry(
                "e2e-n331-chg",
                stack.nacos331Address(),
                null,
                "poll",
                1,
                E2EStack.NACOS3_USER,
                E2EStack.NACOS3_SECRET_NAME);
        session.nacos331().register("n331-svc", GROUP, NS, "10.20.2.1", 8001, 2.0, true, true, false);
        session.createSubscription("e2e-sub-n331-chg", "e2e-k301-n331", "e2e-n331-chg", List.of("n331-svc"), false, 0);
        session.awaitServiceState("e2e-sub-n331-chg", "n331-svc", "synced", SYNC_TIMEOUT);
        String up = upstream("e2e-n331-chg", "n331-svc");
        session.awaitKongTargets(session.kong301(), up, Map.of("10.20.2.1:8001", 200), SYNC_TIMEOUT);

        session.nacos331().update("n331-svc", GROUP, NS, "10.20.2.1", 8001, 3.5, true, true, false);
        session.awaitKongTargets(session.kong301(), up, Map.of("10.20.2.1:8001", 350), SYNC_TIMEOUT);
        session.nacos331().deregister("n331-svc", GROUP, NS, "10.20.2.1", 8001, false);
        session.awaitServiceState("e2e-sub-n331-chg", "n331-svc", "drained", Duration.ofSeconds(25));
        assertThat(session.kong301().targetWeights(up)).isEmpty();
    }

    @Test
    void scenario9NacosOutageKeepsKongAndRecovers() throws Exception {
        try (TcpProxy proxy = new TcpProxy("127.0.0.1", portOf(stack.nacos255Address()))) {
            session.createKong("e2e-k392-9", stack.kong392AdminUrl());
            session.createRegistry("e2e-n255-9", "127.0.0.1:" + proxy.port(), null, "poll", 1, null, null);
            session.createRegistry(
                    "e2e-n331-9",
                    stack.nacos331Address(),
                    null,
                    "poll",
                    1,
                    E2EStack.NACOS3_USER,
                    E2EStack.NACOS3_SECRET_NAME);
            register255("out-svc", "10.10.6.1", 9001, 1.0, true, true);
            register331("out-svc", "10.20.6.1", 9002, 1.0, true, true);
            session.createSubscription("e2e-sub-a9", "e2e-k392-9", "e2e-n255-9", List.of("out-svc"));
            session.createSubscription("e2e-sub-b9", "e2e-k392-9", "e2e-n331-9", List.of("out-svc"));
            session.awaitServiceState("e2e-sub-a9", "out-svc", "synced", SYNC_TIMEOUT);
            session.awaitServiceState("e2e-sub-b9", "out-svc", "synced", SYNC_TIMEOUT);
            String upA = upstream("e2e-n255-9", "out-svc");
            String upB = upstream("e2e-n331-9", "out-svc");
            session.awaitKongTargets(session.kong392(), upA, Map.of("10.10.6.1:9001", 100), SYNC_TIMEOUT);
            session.awaitKongTargets(session.kong392(), upB, Map.of("10.20.6.1:9002", 100), SYNC_TIMEOUT);

            proxy.pause();
            session.awaitServiceState("e2e-sub-a9", "out-svc", "error", Duration.ofSeconds(15));
            assertThat(session.kong392().targetWeights(upA)).containsEntry("10.10.6.1:9001", 100);
            assertThat(session.status("e2e-sub-b9").path("state").asText()).isEqualTo("synced");
            assertThat(session.kong392().targetWeights(upB)).containsEntry("10.20.6.1:9002", 100);

            proxy.resume();
            session.api().post("/api/v1/subscriptions/e2e-sub-a9/sync", Map.of());
            session.awaitServiceState("e2e-sub-a9", "out-svc", "synced", SYNC_TIMEOUT);
            assertThat(session.kong392().targetWeights(upA)).containsEntry("10.10.6.1:9001", 100);
        }
    }

    @Test
    void scenario10KongOutageKeepsOtherClusterAndRecovers() throws Exception {
        try (TcpProxy proxy = new TcpProxy("127.0.0.1", portOf(stack.kong392AdminUrl()))) {
            session.createKong("e2e-k392-10", proxy.url());
            session.createKong("e2e-k301-10", stack.kong301AdminUrl());
            session.createRegistry("e2e-n255-10", stack.nacos255Address(), null, "poll", 1, null, null);
            register255("ko-svc", "10.10.7.1", 9003, 1.0, true, true);
            session.createSubscription("e2e-sub-a10", "e2e-k392-10", "e2e-n255-10", List.of("ko-svc"));
            session.createSubscription("e2e-sub-b10", "e2e-k301-10", "e2e-n255-10", List.of("ko-svc"));
            session.awaitServiceState("e2e-sub-a10", "ko-svc", "synced", SYNC_TIMEOUT);
            session.awaitServiceState("e2e-sub-b10", "ko-svc", "synced", SYNC_TIMEOUT);
            String up = upstream("e2e-n255-10", "ko-svc");
            session.awaitKongTargets(session.kong392(), up, Map.of("10.10.7.1:9003", 100), SYNC_TIMEOUT);
            session.awaitKongTargets(session.kong301(), up, Map.of("10.10.7.1:9003", 100), SYNC_TIMEOUT);

            proxy.pause();
            session.awaitServiceState("e2e-sub-a10", "ko-svc", "error", Duration.ofSeconds(15));
            assertThat(session.kong392().targetWeights(up)).containsEntry("10.10.7.1:9003", 100);
            assertThat(session.status("e2e-sub-b10").path("state").asText()).isEqualTo("synced");
            assertThat(session.kong301().targetWeights(up)).containsEntry("10.10.7.1:9003", 100);

            proxy.resume();
            session.api().post("/api/v1/subscriptions/e2e-sub-a10/sync", Map.of());
            session.awaitServiceState("e2e-sub-a10", "ko-svc", "synced", SYNC_TIMEOUT);
            assertThat(session.kong392().targetWeights(up)).containsEntry("10.10.7.1:9003", 100);
        }
    }

    @Test
    void pushChannelNacos255UpdatesWithoutManualTrigger() throws Exception {
        verifyPushChannel("e2e-n255-push", stack.nacos255Address(), false);
    }

    @Test
    void pushChannelNacos331WithAuthUpdatesWithoutManualTrigger() throws Exception {
        verifyPushChannel("e2e-n331-push", stack.nacos331Address(), true);
    }

    private void verifyPushChannel(String registryName, String address, boolean nacos3) throws Exception {
        String kongName = "e2e-k-" + registryName;
        String service = "push-svc-" + registryName;
        session.createKong(kongName, stack.kong392AdminUrl());
        session.createRegistry(
                registryName,
                address,
                null,
                "auto",
                30,
                nacos3 ? E2EStack.NACOS3_USER : null,
                nacos3 ? E2EStack.NACOS3_SECRET_NAME : null);
        assertThat(session.api()
                        .get("/api/v1/registries/" + registryName)
                        .data()
                        .path("effective_transport")
                        .asText())
                .isEqualTo("push");
        registerForPush(nacos3, service, "10.40.0.1", 8001);
        session.createSubscription("e2e-sub-" + registryName, kongName, registryName, List.of(service));
        session.awaitServiceState("e2e-sub-" + registryName, service, "synced", SYNC_TIMEOUT);
        String up = upstream(registryName, service);
        session.awaitKongTargets(session.kong392(), up, Map.of("10.40.0.1:8001", 100), SYNC_TIMEOUT);

        registerForPush(nacos3, service, "10.40.0.2", 8002);
        session.awaitKongTargets(
                session.kong392(), up, Map.of("10.40.0.1:8001", 100, "10.40.0.2:8002", 100), Duration.ofSeconds(10));
        if (nacos3) {
            session.nacos331().deregister(service, GROUP, NS, "10.40.0.2", 8002, true);
        } else {
            session.nacos255().deregister(service, GROUP, NS, "10.40.0.2", 8002, true);
        }
        session.awaitKongTargets(session.kong392(), up, Map.of("10.40.0.1:8001", 100), Duration.ofSeconds(10));
    }

    private void registerForPush(boolean nacos3, String service, String ip, int port) throws Exception {
        if (nacos3) {
            session.nacos331().register(service, GROUP, NS, ip, port, 1.0, true, true, true);
        } else {
            session.nacos255().register(service, GROUP, NS, ip, port, 1.0, true, true, true);
        }
    }

    private void verifyMatrixCombo(int index, String kongKind, String nacosKind) throws Exception {
        String kongName = "e2e-m-k-" + index;
        String registryName = "e2e-m-n-" + index;
        String service = "matrix-svc-" + index;
        String ip = "10.30.0." + index;
        boolean useNacos3 = nacosKind.equals("e2e-n331");
        session.createKong(kongName, kongKind.equals("e2e-k392") ? stack.kong392AdminUrl() : stack.kong301AdminUrl());
        if (useNacos3) {
            session.createRegistry(
                    registryName,
                    stack.nacos331Address(),
                    null,
                    "poll",
                    1,
                    E2EStack.NACOS3_USER,
                    E2EStack.NACOS3_SECRET_NAME);
            session.nacos331().register(service, GROUP, NS, ip, 8000 + index, 1.0, true, true, true);
        } else {
            session.createRegistry(registryName, stack.nacos255Address(), null, "poll", 1, null, null);
            session.nacos255().register(service, GROUP, NS, ip, 8000 + index, 1.0, true, true, true);
        }
        session.createSubscription("e2e-m-sub-" + index, kongName, registryName, List.of(service));
        session.awaitServiceState("e2e-m-sub-" + index, service, "synced", SYNC_TIMEOUT);
        KongE2EClient kongClient = kongKind.equals("e2e-k392") ? session.kong392() : session.kong301();
        session.awaitKongTargets(
                kongClient, upstream(registryName, service), Map.of(ip + ":" + (8000 + index), 100), SYNC_TIMEOUT);
        String expectedVersion = useNacos3 ? "3.x" : "2.x";
        assertThat(session.api()
                        .get("/api/v1/registries/" + registryName + "/status")
                        .data()
                        .path("version")
                        .asText())
                .isEqualTo(expectedVersion);
    }

    private void awaitBothNodesServed(String path) throws Exception {
        E2EAssert.until("Kong proxy routes to both nginx nodes", SYNC_TIMEOUT, () -> {
            Set<String> seen = new HashSet<>();
            for (int i = 0; i < 20; i++) {
                String body = session.kong392().proxyGet(path + "/");
                if (body.contains("node-a")) {
                    seen.add("node-a");
                } else if (body.contains("node-b")) {
                    seen.add("node-b");
                }
            }
            return seen.contains("node-a") && seen.contains("node-b");
        });
    }

    private GenericContainer<?> nginxNode(String text) {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("nginx:alpine"))
                .withNetwork(stack.network())
                .withExposedPorts(80)
                .withCopyToContainer(
                        Transferable.of("<html><body>" + text + "</body></html>"), "/usr/share/nginx/html/index.html");
        container.start();
        return container;
    }

    private static String containerIp(GenericContainer<?> container) {
        return container
                .getContainerInfo()
                .getNetworkSettings()
                .getNetworks()
                .values()
                .iterator()
                .next()
                .getIpAddress();
    }

    private void register255(String service, String ip, int port, double weight, boolean healthy, boolean ephemeral)
            throws Exception {
        session.nacos255().register(service, GROUP, NS, ip, port, weight, healthy, true, ephemeral);
    }

    private void register331(String service, String ip, int port, double weight, boolean healthy, boolean ephemeral)
            throws Exception {
        session.nacos331().register(service, GROUP, NS, ip, port, weight, healthy, true, ephemeral);
    }

    private static String upstream(String registry, String service) {
        return "nacos." + registry + ".public." + service;
    }

    private static int portOf(String hostPort) {
        return Integer.parseInt(hostPort.substring(hostPort.lastIndexOf(':') + 1));
    }

    private static final String GROUP = "DEFAULT_GROUP";
    private static final String NS = "public";
}
