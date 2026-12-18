package io.github.wssaidong.nacossync.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.e2e.KongE2EClient.TargetView;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * 场景 15:组件重启后从 SQLite 恢复订阅并在启动后立即对账。
 * 使用同一个 SQLite 文件跑两次 Spring 上下文(第一次建资源并在 Kong 上删掉 target,第二次验证启动即追平)。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "nks.api-key=e2e-key",
            "nks.data-dir=target/e2e-data",
            "nks.secret-dir=target/e2e-secrets",
            "logging.level.root=WARN"
        })
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RestartE2EIT {

    private static final String API_KEY = "e2e-key";
    private static final Duration SYNC_TIMEOUT = Duration.ofSeconds(20);
    private static final String DB_FILE = "target/e2e-data/restart-e2e.db";
    private static final String KONG = "e2e-restart-k";
    private static final String REGISTRY = "e2e-restart-n";
    private static final String SUBSCRIPTION = "e2e-restart-sub";
    private static final String SERVICE = "restart-svc";
    private static final String UPSTREAM = "nacos.e2e-restart-n.public.restart-svc";
    private static final String GROUP = "DEFAULT_GROUP";
    private static final String NS = "public";

    private static E2EStack stack;

    @LocalServerPort
    private int port;

    private E2ESession session;
    private AppApi api;

    static {
        deleteDbFiles();
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:" + DB_FILE);
    }

    @BeforeAll
    static void startStack() {
        stack = E2EStack.get();
    }

    @BeforeEach
    void setUp() {
        session = new E2ESession(port, API_KEY, stack);
        api = session.api();
    }

    @Test
    @Order(1)
    void firstRunCreatesResourcesThenDeletesKongTarget() throws Exception {
        session.createKong(KONG, stack.kong392AdminUrl());
        session.createRegistry(REGISTRY, stack.nacos255Address(), null, "poll", 30, null, null);
        session.nacos255().register(SERVICE, GROUP, NS, "10.50.0.1", 8001, 1.0, true, true, false);
        session.createSubscription(SUBSCRIPTION, KONG, REGISTRY, List.of(SERVICE));
        session.awaitServiceState(SUBSCRIPTION, SERVICE, "synced", SYNC_TIMEOUT);
        session.awaitKongTargets(session.kong392(), UPSTREAM, Map.of("10.50.0.1:8001", 100), SYNC_TIMEOUT);

        TargetView target = session.kong392().targets(UPSTREAM).get("10.50.0.1:8001");
        session.kong392().deleteTargetDirect(UPSTREAM, target.id());
        assertThat(session.kong392().targetWeights(UPSTREAM)).isEmpty();
        // 资源保持原样,模拟组件进程关闭后由下一轮测试的新上下文恢复
    }

    @Test
    @Order(2)
    void secondRunRestoresSubscriptionAndReconcilesOnStartup() throws Exception {
        session.awaitServiceState(SUBSCRIPTION, SERVICE, "synced", SYNC_TIMEOUT);
        session.awaitKongTargets(session.kong392(), UPSTREAM, Map.of("10.50.0.1:8001", 100), SYNC_TIMEOUT);
        assertThat(api.get("/api/v1/subscriptions/" + SUBSCRIPTION).status()).isEqualTo(200);
        assertThat(api.get("/api/v1/registries/" + REGISTRY).status()).isEqualTo(200);
        assertThat(api.get("/api/v1/kong-clusters/" + KONG).status()).isEqualTo(200);

        api.delete("/api/v1/subscriptions/" + SUBSCRIPTION);
        api.delete("/api/v1/registries/" + REGISTRY);
        api.delete("/api/v1/kong-clusters/" + KONG);
        session.nacos255().deregister(SERVICE, GROUP, NS, "10.50.0.1", 8001, false);
    }

    private static void deleteDbFiles() {
        try {
            Files.createDirectories(Path.of("target/e2e-data"));
            Files.deleteIfExists(Path.of(DB_FILE));
            Files.deleteIfExists(Path.of(DB_FILE + "-wal"));
            Files.deleteIfExists(Path.of(DB_FILE + "-shm"));
        } catch (IOException e) {
            throw new IllegalStateException("cannot reset restart E2E database", e);
        }
    }
}
