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
import tools.jackson.databind.JsonNode;

/**
 * 多集群容灾复制端到端(issue 27):一订阅 + 两 Kong 集群,
 * 实例变更两集群一致、灾站宕机主站不受阻且恢复后追平、status/events 按集群、cleanup 遍历全目标。
 * 仅在 -Pit profile 下运行。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "nks.api-key=e2e-key",
            "nks.data-dir=target/e2e-data",
            "nks.secret-dir=target/e2e-secrets",
            "logging.level.root=WARN"
        })
class MultiClusterE2EIT {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(MultiClusterE2EIT.class);

    private static final String API_KEY = "e2e-key";
    private static final Duration SYNC_TIMEOUT = Duration.ofSeconds(30);
    /** 恢复等待必须落在无心跳临时实例的 ~15s 健康窗口内。 */
    private static final Duration RECOVER_TIMEOUT = Duration.ofSeconds(20);

    private static final String DB_URL = "jdbc:sqlite:target/e2e-data/multicluster-" + System.nanoTime() + ".db";
    private static final String GROUP = "DEFAULT_GROUP";
    private static final String NS = "public";
    private static final String UP = "nacos.mc-n255.public.mc-svc";

    /**
     * 实例地址运行内全局递增:Nacos v1 对同地址临时实例注销后重注册会保留旧注册值
     * (无心跳的 connection-less 客户端被旧记录遮蔽),地址不复用才能保证注册即时可见。
     */
    private static final java.util.concurrent.atomic.AtomicInteger IP_SEQ =
            new java.util.concurrent.atomic.AtomicInteger(100);

    private String svcIp;

    private static String nextIp() {
        return "10.30.0." + IP_SEQ.getAndIncrement();
    }

    private String svcTarget() {
        return svcIp + ":8001";
    }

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
        stack.unpauseKong301Quietly();
        deregisterSvcQuietly();
        if (session != null) {
            session.cleanup();
        }
    }

    @Test
    void twoClustersConvergeOnInstanceChanges() throws Exception {
        bootstrapTwoClusterSubscription();
        session.awaitKongTargets(session.kong301(), UP, Map.of(svcTarget(), 100), SYNC_TIMEOUT);

        changeInstance(3.0);
        session.awaitKongTargets(session.kong392(), UP, Map.of(svcTarget(), 300), SYNC_TIMEOUT);
        session.awaitKongTargets(session.kong301(), UP, Map.of(svcTarget(), 300), SYNC_TIMEOUT);

        JsonNode status = session.status("mc-sub");
        assertThat(status.path("state").asText()).isEqualTo("synced");
        assertThat(status.path("targets").size()).isEqualTo(2);
        assertThat(status.path("targets").get(0).path("cluster").asText()).isEqualTo("mc-k392");
        assertThat(status.path("targets").get(1).path("cluster").asText()).isEqualTo("mc-k301");
        ApiResult events = session.api().get("/api/v1/subscriptions/mc-sub/events");
        assertThat(events.status()).isEqualTo(200);
        assertThat(events.raw()).contains("\"cluster\":\"mc-k392\"").contains("\"cluster\":\"mc-k301\"");
    }

    @Test
    void standbyOutageDoesNotBlockPrimaryAndCatchesUpAfterRecovery() throws Exception {
        bootstrapTwoClusterSubscription();
        session.awaitKongTargets(session.kong301(), UP, Map.of(svcTarget(), 100), SYNC_TIMEOUT);

        changeInstance(3.0);
        session.awaitKongTargets(session.kong392(), UP, Map.of(svcTarget(), 300), SYNC_TIMEOUT);
        session.awaitKongTargets(session.kong301(), UP, Map.of(svcTarget(), 300), SYNC_TIMEOUT);

        stack.pauseKong301();
        changeInstance(4.0);
        session.awaitKongTargets(session.kong392(), UP, Map.of(svcTarget(), 400), SYNC_TIMEOUT);
        awaitTargetState("mc-k301", "error");

        stack.unpauseKong301();
        try {
            session.awaitKongTargets(session.kong301(), UP, Map.of(svcTarget(), 400), RECOVER_TIMEOUT);
        } catch (AssertionError e) {
            LOG.warn("[diag-recover] kong301 weights=" + session.kong301().targetWeights(UP)
                    + " kong392 weights=" + session.kong392().targetWeights(UP)
                    + " status=" + session.status("mc-sub").toPrettyString());
            throw e;
        }
        awaitTargetState("mc-k301", "synced");
    }

    @Test
    void cleanupTraversesAllReplicationTargets() throws Exception {
        bootstrapTwoClusterSubscription();
        ApiResult dryRun = session.api().delete("/api/v1/subscriptions/mc-sub?cleanup=true&dryRun=true");
        assertThat(dryRun.status()).isEqualTo(200);
        assertThat(dryRun.data().path("dry_run").asBoolean()).isTrue();
        assertThat(dryRun.data().path("targets").size()).isEqualTo(2);
        assertThat(session.kong392().findUpstream(UP)).isPresent();
        assertThat(session.kong301().findUpstream(UP)).isPresent();
        assertThat(session.api().get("/api/v1/subscriptions/mc-sub").status()).isEqualTo(200);

        ApiResult cleanup = session.api().delete("/api/v1/subscriptions/mc-sub?cleanup=true");
        assertThat(cleanup.status()).isEqualTo(200);
        assertThat(cleanup.data().path("targets").size()).isEqualTo(2);
        assertThat(cleanup.data().path("targets").get(0).path("cluster").asText())
                .isEqualTo("mc-k392");
        assertThat(cleanup.data().path("targets").get(1).path("cluster").asText())
                .isEqualTo("mc-k301");
        E2EAssert.until(
                "Kong 3.9.2 upstream removed",
                SYNC_TIMEOUT,
                () -> session.kong392().findUpstream(UP).isEmpty());
        E2EAssert.until(
                "Kong 3.0.1 upstream removed",
                SYNC_TIMEOUT,
                () -> session.kong301().findUpstream(UP).isEmpty());
        assertThat(session.api().get("/api/v1/subscriptions/mc-sub").status()).isEqualTo(404);
    }

    /** 注册两 Kong 集群 + Nacos + 订阅 + 复制规则,并等主集群完成首轮同步。 */
    private void bootstrapTwoClusterSubscription() throws Exception {
        svcIp = nextIp();
        session.createKong("mc-k392", stack.kong392AdminUrl());
        session.createKong("mc-k301", stack.kong301AdminUrl(), false, 2);
        session.createRegistry("mc-n255", stack.nacos255Address(), null, "poll", 1, null, null);
        deregisterSvcQuietly();
        session.nacos255().register("mc-svc", GROUP, NS, svcIp, 8001, 1.0, true, true, true);
        session.createSubscription("mc-sub", "mc-k392", "mc-n255", List.of("mc-svc"));
        try {
            session.awaitKongTargets(session.kong392(), UP, Map.of(svcTarget(), 100), SYNC_TIMEOUT);
        } catch (AssertionError e) {
            LOG.warn("[diag] kong392 upstream=" + session.kong392().findUpstream(UP)
                    + " weights=" + session.kong392().targetWeights(UP)
                    + " kong301 upstream=" + session.kong301().findUpstream(UP)
                    + " weights=" + session.kong301().targetWeights(UP)
                    + " nacosHasInstance=" + session.nacos255().hasInstance("mc-svc", GROUP, NS, svcIp, 8001)
                    + " status=" + session.status("mc-sub").toPrettyString());
            throw e;
        }
        session.addReplicationTarget("mc-sub", "mc-k301");
    }

    /** 尽力注销本测试的实例,避免泄漏到共享 Nacos。 */
    @SuppressWarnings("IllegalCatch")
    private void deregisterSvcQuietly() {
        try {
            session.nacos255().deregister("mc-svc", GROUP, NS, svcIp, 8001, true);
        } catch (Exception ignored) {
            // 实例不存在时注销失败属预期,尽力而为
        }
    }

    /**
     * 换新实例地址表达一次权重变更。Nacos v1 对已注册实例的 PUT 是异步滞后的,
     * 连续快写可能永久丢失实例;注销同步生效、新地址注册立即可见,两者均可靠。
     */
    private void changeInstance(double weight) throws Exception {
        session.nacos255().deregister("mc-svc", GROUP, NS, svcIp, 8001, true);
        svcIp = nextIp();
        session.nacos255().register("mc-svc", GROUP, NS, svcIp, 8001, weight, true, true, true);
    }

    /** 轮询订阅状态里指定目标集群的流水线状态。 */
    private void awaitTargetState(String cluster, String expected) throws Exception {
        E2EAssert.until("target " + cluster + " state=" + expected, RECOVER_TIMEOUT, () -> {
            JsonNode data = session.status("mc-sub");
            for (JsonNode target : data.path("targets")) {
                if (cluster.equals(target.path("cluster").asText())) {
                    return expected.equals(target.path("state").asText());
                }
            }
            return false;
        });
    }
}
