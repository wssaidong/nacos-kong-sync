package io.github.wssaidong.nacossync.api;

import static org.assertj.core.api.Assertions.assertThat;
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
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.hamcrest.Matchers;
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

/**
 * 金丝雀发布权重策略(issue 28):REST 入口透传、组间比例生效、比例热更新即时重算、
 * 边界与多条件校验、灰度调整走既有 target 写入链路(nks.targets.changes 自然计数)。
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CanaryPolicyWebTest {

    private static final String KEY = "test-key-123";
    private static final String KEY_HEADER = "X-API-Key";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:target/test-data/canary-" + System.nanoTime() + ".db");
        registry.add("nks.data-dir", () -> "target/test-data");
        registry.add("nks.api-key", () -> KEY);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MeterRegistry meterRegistry;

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
    void canaryPolicyRoutesByMetadataGroupAndHotUpdates() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(
                new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.2", 8002, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.3", 8003, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.9", 8009, 1.0, true, true, null, Map.of("version", "gray")));
        String upstream = "nacos.nacos-a.public.demo-svc";
        Map<String, Object> body = subscriptionBody(canaryBody("gray", 10));
        postJson("/api/v1/subscriptions", body).andExpect(status().isCreated());
        mockMvc.perform(get("/api/v1/subscriptions/sub-canary").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sync_policy.canary.weight_percent").value(10))
                .andExpect(jsonPath("$.data.sync_policy.canary.match.metadata.version")
                        .value("gray"));
        postJson("/api/v1/subscriptions/sub-canary/sync", Map.of("services", List.of("demo-svc")))
                .andExpect(status().isOk());
        awaitCanaryWeight(upstream, 33);
        assertThat(weightOf(upstream, "10.0.0.1:8001")).isEqualTo(100);
        assertThat(weightOf(upstream, "10.0.0.9:8009")).isEqualTo(33);
        awaitCounter("added", 4.0);
        double changesBeforeUpdate = counterTotal();

        // 比例热更新:PUT 修改 weight_percent → manager.reload 重建引擎 → desired 重算生效
        Map<String, Object> updated = subscriptionBody(canaryBody("gray", 50));
        mockMvc.perform(put("/api/v1/subscriptions/sub-canary")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(JsonCodec.write(updated)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sync_policy.canary.weight_percent").value(50));
        postJson("/api/v1/subscriptions/sub-canary/sync", Map.of("services", List.of("demo-svc")))
                .andExpect(status().isOk());
        awaitCanaryWeight(upstream, 300);
        assertThat(weightOf(upstream, "10.0.0.1:8001")).isEqualTo(100);
        // 灰度 33→300 必经一次 Kong 写:add/patch/remove 具体形态随引擎重建时机而定,不锁定
        awaitCounterGrowth(changesBeforeUpdate);
    }

    @Test
    void canaryPolicyRejectsOutOfRangePercentAndMultiCondition() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        postJson("/api/v1/subscriptions", subscriptionBody(canaryBody("gray", 101)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(Matchers.containsString("canary.weight_percent")));
        postJson("/api/v1/subscriptions", subscriptionBody(canaryBody("gray", -1)))
                .andExpect(status().isBadRequest());
        Map<String, Object> multi =
                Map.of("match", Map.of("metadata", Map.of("version", "gray", "env", "prod")), "weight_percent", 10);
        postJson("/api/v1/subscriptions", subscriptionBody(multi))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(Matchers.containsString("single key=value condition")));
    }

    private static Map<String, Object> canaryBody(String version, int percent) {
        return Map.of("match", Map.of("metadata", Map.of("version", version)), "weight_percent", percent);
    }

    private Map<String, Object> subscriptionBody(Map<String, Object> canary) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", "sub-canary");
        body.put("kong_cluster", "kong-a");
        body.put("registry", "nacos-a");
        body.put("services", List.of("demo-svc"));
        body.put("sync_policy", Map.of("canary", canary));
        return body;
    }

    private void awaitCanaryWeight(String upstream, int grayWeight) throws Exception {
        // 全量权重集合到位才放行:任一 target 缺失或权重未写齐即未落账完毕
        Map<String, Integer> expected = Map.of(
                "10.0.0.1:8001", 100,
                "10.0.0.2:8002", 100,
                "10.0.0.3:8003", 100,
                "10.0.0.9:8009", grayWeight);
        TestBackends.await(() -> {
            var targets = kong.targetsOf(upstream);
            if (targets.size() != expected.size()) {
                return false;
            }
            for (Map.Entry<String, Integer> entry : expected.entrySet()) {
                if (weightOf(upstream, entry.getKey()) != entry.getValue()) {
                    return false;
                }
            }
            return true;
        });
    }

    /**
     * nks.targets.changes 计数也用 await 等齐:RecordingKongGateway 先写 Kong 再 record,
     * 计数滞后于 FakeKong 状态可见;CI 2 核下虚拟线程 remount 延迟会把窗口拉到数十毫秒,
     * 同步断言会读到少一次的中间态(必现 4.0 vs 3.0)。计量缺失(尚未 record)视为未就绪。
     */
    private void awaitCounter(String operation, double expected) throws Exception {
        TestBackends.await(() -> counterOf(operation) == expected);
    }

    /** 热更新后计数总量较快照增长(灰度调整自然产生 nks.targets.changes,不锁定操作形态)。 */
    private void awaitCounterGrowth(double snapshot) throws Exception {
        TestBackends.await(() -> counterTotal() > snapshot);
    }

    private double counterOf(String operation) {
        try {
            return meterRegistry
                    .get("nks.targets.changes")
                    .tag("subscription", "sub-canary")
                    .tag("operation", operation)
                    .counter()
                    .count();
        } catch (io.micrometer.core.instrument.search.MeterNotFoundException meterMissing) {
            return -1;
        }
    }

    private double counterTotal() {
        double total = 0;
        for (String operation : List.of("added", "reweighted", "removed")) {
            double value = counterOf(operation);
            if (value > 0) {
                total += value;
            }
        }
        return total;
    }

    private int weightOf(String upstream, String address) {
        return kong.targetsOf(upstream).values().stream()
                .filter(entry -> entry.target().equals(address))
                .findFirst()
                .orElseThrow()
                .weight();
    }

    private ResultActions postJson(String path, Object body) throws Exception {
        return mockMvc.perform(post(path)
                .header(KEY_HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonCodec.write(body)));
    }

    private void createKong(String name) throws Exception {
        postJson("/api/v1/kong-clusters", Map.of("name", name, "admin_url", kong.url()))
                .andExpect(status().isCreated());
    }

    private void createRegistry(String name) throws Exception {
        postJson("/api/v1/registries", Map.of("name", name, "addresses", List.of(nacos.address()), "transport", "poll"))
                .andExpect(status().isCreated());
    }
}
