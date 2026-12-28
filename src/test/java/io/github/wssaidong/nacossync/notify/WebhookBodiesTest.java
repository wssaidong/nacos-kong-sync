package io.github.wssaidong.nacossync.notify;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.json.JsonCodec;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * 四种格式的出站结构(issue 29):generic raw JSON 统一结构,钉钉/企微 markdown,飞书 interactive 卡片。
 */
class WebhookBodiesTest {

    private static final Instant NOW = Instant.parse("2026-12-28T08:00:00Z");

    private AlertEvent event(AlertEventType type, String service) {
        return new AlertEvent(
                type,
                "sub-a",
                "kong-a",
                service,
                "订阅 [sub-a] 服务 [" + service + "] 连续 3 次对账失败: connect refused",
                NOW,
                Map.of("consecutive_failures", 3, "error", "connect refused"));
    }

    @Test
    void genericPayloadHasUnifiedStructure() {
        String body = WebhookBodies.build(
                new WebhookEndpoint("http://hook.example", "generic", null),
                event(AlertEventType.SYNC_FAILED, "demo-svc"));
        JsonNode json = JsonCodec.MAPPER.readTree(body);
        assertThat(json.get("event").asText()).isEqualTo("sync_failed");
        assertThat(json.get("subscription").asText()).isEqualTo("sub-a");
        assertThat(json.get("cluster").asText()).isEqualTo("kong-a");
        assertThat(json.get("service").asText()).isEqualTo("demo-svc");
        assertThat(json.get("severity").asText()).isEqualTo("warning");
        assertThat(json.get("message").asText()).contains("连续 3 次对账失败");
        assertThat(json.get("occurred_at").asText()).isEqualTo("2026-12-28T08:00:00Z");
        assertThat(json.get("data").get("consecutive_failures").asInt()).isEqualTo(3);
        assertThat(json.get("data").get("error").asText()).isEqualTo("connect refused");
    }

    @Test
    void genericPayloadOmitsServiceWhenAbsent() {
        AlertEvent stopped = new AlertEvent(
                AlertEventType.ENGINE_STOPPED,
                "sub-a",
                "kong-a",
                null,
                "停机",
                NOW,
                Map.of("reason", "process_shutdown"));
        JsonNode json = JsonCodec.MAPPER.readTree(
                WebhookBodies.build(new WebhookEndpoint("http://hook.example", "generic", null), stopped));
        assertThat(json.has("service")).isFalse();
        assertThat(json.get("severity").asText()).isEqualTo("critical");
    }

    @Test
    void unknownFormatFallsBackToGeneric() {
        JsonNode json = JsonCodec.MAPPER.readTree(WebhookBodies.build(
                new WebhookEndpoint("http://hook.example", "slack", null), event(AlertEventType.SYNC_FAILED, "svc")));
        assertThat(json.get("event").asText()).isEqualTo("sync_failed");
    }

    @Test
    void dingtalkBodyIsMarkdownMessage() {
        JsonNode json = JsonCodec.MAPPER.readTree(WebhookBodies.build(
                new WebhookEndpoint("http://hook.example", "dingtalk", null),
                event(AlertEventType.SYNC_FAILED, "demo-svc")));
        assertThat(json.get("msgtype").asText()).isEqualTo("markdown");
        assertThat(json.get("markdown").get("title").asText()).isEqualTo("[nks] 同步连续失败");
        assertThat(json.get("markdown").get("text").asText())
                .contains("订阅: sub-a")
                .contains("集群: kong-a")
                .contains("服务: demo-svc")
                .contains("连续 3 次对账失败")
                .contains("2026-12-28T08:00:00Z");
    }

    @Test
    void wecomBodyIsMarkdownContent() {
        JsonNode json = JsonCodec.MAPPER.readTree(WebhookBodies.build(
                new WebhookEndpoint("http://hook.example", "wecom", null),
                event(AlertEventType.DRAIN_TIMEOUT, "demo-svc")));
        assertThat(json.get("msgtype").asText()).isEqualTo("markdown");
        assertThat(json.get("markdown").get("content").asText())
                .contains("[nks] 摘流超时")
                .contains("订阅: sub-a")
                .contains("服务: demo-svc");
    }

    @Test
    void feishuBodyIsInteractiveCardWithSeverityColor() {
        String body = WebhookBodies.build(
                new WebhookEndpoint("http://hook.example", "feishu", List.of("drain_timeout")),
                event(AlertEventType.DRAIN_TIMEOUT, "demo-svc"));
        JsonNode json = JsonCodec.MAPPER.readTree(body);
        assertThat(json.get("msg_type").asText()).isEqualTo("interactive");
        assertThat(json.get("card").get("header").get("template").asText()).isEqualTo("orange");
        assertThat(json.get("card").get("header").get("title").get("content").asText())
                .isEqualTo("[nks] 摘流超时");
        String content = json.get("card")
                .get("elements")
                .get(0)
                .get("text")
                .get("content")
                .asText();
        assertThat(content).contains("**订阅**: sub-a").contains("**服务**: demo-svc");
        assertThat(json.get("card")
                        .get("elements")
                        .get(1)
                        .get("elements")
                        .get(0)
                        .get("content")
                        .asText())
                .contains("nacos-kong-sync · 2026-12-28T08:00:00Z");
    }

    @Test
    void feishuCriticalIsRedAndInfoIsGreen() {
        AlertEvent critical =
                new AlertEvent(AlertEventType.KONG_UNREACHABLE, "sub-a", "kong-a", "svc", "msg", NOW, Map.of());
        JsonNode json = JsonCodec.MAPPER.readTree(
                WebhookBodies.build(new WebhookEndpoint("http://hook.example", "feishu", null), critical));
        assertThat(json.get("card").get("header").get("template").asText()).isEqualTo("red");

        AlertEvent info = new AlertEvent(AlertEventType.SYNC_RECOVERED, "sub-a", "kong-a", "svc", "msg", NOW, Map.of());
        JsonNode recovered = JsonCodec.MAPPER.readTree(
                WebhookBodies.build(new WebhookEndpoint("http://hook.example", "feishu", null), info));
        assertThat(recovered.get("card").get("header").get("template").asText()).isEqualTo("green");
    }
}
