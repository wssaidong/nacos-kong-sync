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
import java.io.IOException;
import java.util.LinkedHashMap;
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
 * 订阅级通知配置(issue 29):随订阅读写、订阅级优先、PUT 热生效,未配置时响应结构与既有完全一致。
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class NotificationWebTest {

    private static final String KEY = "test-key-123";
    private static final String KEY_HEADER = "X-API-Key";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:target/test-data/notify-" + System.nanoTime() + ".db");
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
    void notificationsRoundTripOnCreateAndKeepWhenPutOmitsField() throws Exception {
        setupStack();
        createSubscriptionWithNotifications(List.of(
                        Map.of(
                                "url",
                                "http://hook.example/ding",
                                "format",
                                "dingtalk",
                                "events",
                                List.of("sync_failed", "kong_unreachable")),
                        Map.of("url", "http://hook.example/raw")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.notifications[0].url").value("http://hook.example/ding"))
                .andExpect(jsonPath("$.data.notifications[0].format").value("dingtalk"))
                .andExpect(jsonPath("$.data.notifications[0].events[0]").value("sync_failed"))
                .andExpect(jsonPath("$.data.notifications[1].url").value("http://hook.example/raw"))
                .andExpect(jsonPath("$.data.notifications[1].events").doesNotExist());

        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.notifications").isArray());

        putSubscription(null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.notifications[0].url").value("http://hook.example/ding"));
    }

    @Test
    void notificationsReplaceAndClearViaPut() throws Exception {
        setupStack();
        createSubscriptionWithNotifications(List.of(Map.of("url", "http://hook.example/ding", "format", "dingtalk")))
                .andExpect(status().isCreated());

        putSubscription(List.of(Map.of("url", "http://hook.example/feishu", "format", "feishu")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.notifications[0].format").value("feishu"));
        mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.notifications[0].url").value("http://hook.example/feishu"));

        // 空数组即清除,响应回到既有结构(不含 notifications 键)
        putSubscription(List.of()).andExpect(status().isOk());
        String afterClear = mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(afterClear).doesNotContain("notifications");
    }

    @Test
    void notificationValidationErrors() throws Exception {
        setupStack();
        createSubscriptionWithNotifications(List.of(Map.of("url", "ftp://hook.example", "format", "generic")))
                .andExpect(status().isBadRequest());
        createSubscriptionWithNotifications(List.of(Map.of("url", "http://hook.example", "format", "slack")))
                .andExpect(status().isBadRequest());
        createSubscriptionWithNotifications(
                        List.of(Map.of("url", "http://hook.example", "events", List.of("not_a_event"))))
                .andExpect(status().isBadRequest());
        createSubscriptionWithNotifications(List.of(Map.of("format", "generic")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void subscriptionWithoutNotificationsKeepsLegacyResponseShape() throws Exception {
        setupStack();
        String created = createSubscriptionWithNotifications(null)
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(created).doesNotContain("notifications");

        String fetched = mockMvc.perform(get("/api/v1/subscriptions/sub-a").header(KEY_HEADER, KEY))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(fetched).doesNotContain("notifications");

        String listed = mockMvc.perform(get("/api/v1/subscriptions").header(KEY_HEADER, KEY))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(listed).doesNotContain("notifications");
    }

    private void setupStack() throws Exception {
        createKong("kong-a");
        createRegistry("nacos-a");
        nacos.setInstances(new Instance("10.0.0.1", 8001, 2.0, true, true));
    }

    /** notifications 传 null 表示请求不带该字段(验证既有结构兼容)。 */
    private ResultActions createSubscriptionWithNotifications(List<Map<String, Object>> notifications)
            throws Exception {
        return postJson("/api/v1/subscriptions", subscriptionBody(notifications));
    }

    /** notifications 传 null 表示 PUT 不携带该字段(保持既有配置)。 */
    private ResultActions putSubscription(List<Map<String, Object>> notifications) throws Exception {
        return mockMvc.perform(put("/api/v1/subscriptions/sub-a")
                .header(KEY_HEADER, KEY)
                .contentType(MediaType.APPLICATION_JSON)
                .content(JsonCodec.write(subscriptionBody(notifications))));
    }

    private Map<String, Object> subscriptionBody(List<Map<String, Object>> notifications) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", "sub-a");
        body.put("kong_cluster", "kong-a");
        body.put("registry", "nacos-a");
        body.put("services", List.of("demo-svc"));
        if (notifications != null) {
            body.put("notifications", notifications);
        }
        return body;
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
