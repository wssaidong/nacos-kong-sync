package io.github.wssaidong.nacossync.notify;

import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.json.JsonCodec;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * 出站 webhook 请求体装配(issue 29):generic 为统一结构 raw JSON,
 * 钉钉/企微为 markdown 消息,飞书为 interactive 卡片。
 */
public final class WebhookBodies {

    private static final JsonNodeFactory FACTORY = JsonNodeFactory.instance;

    private WebhookBodies() {}

    public static String build(WebhookEndpoint endpoint, AlertEvent event) {
        return switch (endpoint.effectiveFormat()) {
            case "dingtalk" -> dingtalk(event);
            case "wecom" -> wecom(event);
            case "feishu" -> feishu(event);
            default -> JsonCodec.write(genericPayload(event));
        };
    }

    static AlertPayload genericPayload(AlertEvent event) {
        return new AlertPayload(
                event.type().code(),
                event.subscription(),
                event.cluster(),
                event.service(),
                event.type().severity(),
                event.message(),
                event.occurredAt() == null ? null : event.occurredAt().toString(),
                event.data());
    }

    static String dingtalk(AlertEvent event) {
        ObjectNode body = FACTORY.objectNode();
        body.put("msgtype", "markdown");
        ObjectNode markdown = body.putObject("markdown");
        markdown.put("title", title(event));
        markdown.put("text", plainLines(event));
        return JsonCodec.write(body);
    }

    static String wecom(AlertEvent event) {
        ObjectNode body = FACTORY.objectNode();
        body.put("msgtype", "markdown");
        ObjectNode markdown = body.putObject("markdown");
        markdown.put("content", boldTitle(event) + "\n" + plainLines(event));
        return JsonCodec.write(body);
    }

    static String feishu(AlertEvent event) {
        ObjectNode body = FACTORY.objectNode();
        body.put("msg_type", "interactive");
        ObjectNode card = body.putObject("card");
        card.putObject("config").put("wide_screen_mode", true);
        ObjectNode header = card.putObject("header");
        header.put("template", feishuColor(event.type().severity()));
        header.putObject("title").put("tag", "plain_text").put("content", title(event));
        var elements = card.putArray("elements");
        ObjectNode div = elements.addObject();
        div.put("tag", "div");
        div.putObject("text").put("tag", "lark_md").put("content", larkLines(event));
        ObjectNode note = elements.addObject();
        note.put("tag", "note");
        note.putArray("elements")
                .addObject()
                .put("tag", "plain_text")
                .put("content", "nacos-kong-sync · " + occurredAt(event));
        return JsonCodec.write(body);
    }

    private static String title(AlertEvent event) {
        return "[nks] " + event.type().label();
    }

    private static String boldTitle(AlertEvent event) {
        return "**" + title(event) + "**";
    }

    private static String occurredAt(AlertEvent event) {
        return event.occurredAt() == null ? "" : event.occurredAt().toString();
    }

    private static String plainLines(AlertEvent event) {
        StringBuilder text = new StringBuilder(title(event));
        appendLine(text, "订阅: " + event.subscription());
        appendLine(text, "集群: " + event.cluster());
        if (event.service() != null && !event.service().isBlank()) {
            appendLine(text, "服务: " + event.service());
        }
        appendLine(text, "详情: " + event.message());
        appendLine(text, "时间: " + occurredAt(event));
        return text.toString();
    }

    private static String larkLines(AlertEvent event) {
        StringBuilder text = new StringBuilder();
        appendLine(text, "**订阅**: " + event.subscription());
        appendLine(text, "**集群**: " + event.cluster());
        if (event.service() != null && !event.service().isBlank()) {
            appendLine(text, "**服务**: " + event.service());
        }
        appendLine(text, "**详情**: " + event.message());
        return text.toString();
    }

    private static void appendLine(StringBuilder text, String line) {
        text.append('\n').append(line);
    }

    private static String feishuColor(String severity) {
        return switch (severity) {
            case "critical" -> "red";
            case "info" -> "green";
            default -> "orange";
        };
    }
}
