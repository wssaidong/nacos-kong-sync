package io.github.wssaidong.nacossync.notify;

import java.time.Instant;
import java.util.Map;

/**
 * 一条告警事件(设计第 13 节扩展):由引擎/管理器在既有状态点产生,出站 payload 结构见 WebhookBodies。
 */
public record AlertEvent(
        AlertEventType type,
        String subscription,
        String cluster,
        String service,
        String message,
        Instant occurredAt,
        Map<String, Object> data) {

    public AlertEvent {
        data = data == null ? Map.of() : Map.copyOf(data);
    }

    public String severity() {
        return type.severity();
    }

    /** 静默窗口去重键:(event, subscription[, service]),集群维度不参与去重(issue 29 ADR)。 */
    public String dedupKey() {
        if (service == null || service.isBlank()) {
            return type.code() + "|" + subscription;
        }
        return type.code() + "|" + subscription + "|" + service;
    }
}
