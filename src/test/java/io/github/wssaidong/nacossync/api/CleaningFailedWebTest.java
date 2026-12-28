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

/**
 * 清理失败显式化验收(issue 34 方案 A):cleaning_failed 状态、resume 两条路径、
 * 常规操作拒绝与指引、重启后引擎保持停止。
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class CleaningFailedWebTest {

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
    void cleanupFailureMarksSubscriptionCleaningFailed() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isCreated());
        awaitSynced("sub-a");
        kong.setFailAllTargetDeletes(true);

        mockMvc.perform(delete("/api/v1/subscriptions/sub-a?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isUnprocessableEntity());

        // 绑定保留、状态显式化(issue 34 方案 A)
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("cleaning_failed"))
                .andExpect(jsonPath("$.data.services[0].state").value("cleaning_failed"));

        // AC3:常规操作给出明确错误与指引
        String update = mockMvc.perform(put("/api/v1/subscriptions/sub-a")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isConflict())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(update).contains("resume_sync").contains("continue_cleanup");
        String plainDelete = mockMvc.perform(
                        delete("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isConflict())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(plainDelete).contains("resume_sync").contains("continue_cleanup");

        mockMvc.perform(post("/api/v1/subscriptions/sub-a/resume")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"nope\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cleaningFailedSurvivesRestart() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isCreated());
        awaitSynced("sub-a");
        kong.setFailAllTargetDeletes(true);
        mockMvc.perform(delete("/api/v1/subscriptions/sub-a?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isUnprocessableEntity());

        subscriptionManager.startAll();

        mockMvc.perform(get("/api/v1/subscriptions/sub-a/status").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.state").value("cleaning_failed"));
    }

    @Test
    void resumeSyncClearsStateAndRestoresSync() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
        postJson("/api/v1/subscriptions", subscription("sub-a", List.of("demo-svc")))
                .andExpect(status().isCreated());
        awaitSynced("sub-a");
        kong.setFailAllTargetDeletes(true);
        mockMvc.perform(delete("/api/v1/subscriptions/sub-a?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isUnprocessableEntity());
        kong.setFailAllTargetDeletes(false);

        mockMvc.perform(post("/api/v1/subscriptions/sub-a/resume")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"resume_sync\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("resume_sync"))
                .andExpect(jsonPath("$.data.status").exists())
                .andExpect(jsonPath("$.data.cleanup").doesNotExist());

        postJson("/api/v1/subscriptions/sub-a/sync", Map.of("services", List.of("demo-svc")))
                .andExpect(status().isOk());
        awaitSynced("sub-a");
        // 幂等:非 cleaning_failed 订阅上的 resume_sync 是无副作用空操作
        mockMvc.perform(post("/api/v1/subscriptions/sub-a/resume")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"resume_sync\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("resume_sync"));
        mockMvc.perform(get("/api/v1/subscriptions/sub-a/status").header(KEY_HEADER, KEY))
                .andExpect(jsonPath("$.data.state").value("synced"));
    }

    @Test
    void continueCleanupFinishesDeletionAndGuardsHealthySubscription() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        seedCleanupFixture("sub-a");
        kong.setFailAllTargetDeletes(true);
        mockMvc.perform(delete("/api/v1/subscriptions/sub-a?cleanup=true").header(KEY_HEADER, KEY))
                .andExpect(status().isUnprocessableEntity());
        kong.setFailAllTargetDeletes(false);

        mockMvc.perform(post("/api/v1/subscriptions/sub-a/resume")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"continue_cleanup\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.action").value("continue_cleanup"))
                .andExpect(jsonPath("$.data.status").doesNotExist())
                .andExpect(jsonPath("$.data.cleanup.dry_run").value(false))
                .andExpect(jsonPath("$.data.cleanup.deleted[0].upstream").value("nacos.nacos-a.public.demo-svc"));

        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
        assertThat(kong.hasUpstream("nacos.nacos-a.public.demo-svc")).isFalse();
        assertThat(kong.hasUpstream("nacos.nacos-a.public.user-svc")).isTrue();

        // 健康订阅上的 continue_cleanup 必须拒绝,防止误删
        seedCleanupFixture("sub-b");
        mockMvc.perform(post("/api/v1/subscriptions/sub-b/resume")
                        .header(KEY_HEADER, KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"continue_cleanup\"}"))
                .andExpect(status().isConflict());
        mockMvc.perform(get("/api/v1/subscriptions/sub-b").header(KEY_HEADER, KEY))
                .andExpect(status().isOk());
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
}
