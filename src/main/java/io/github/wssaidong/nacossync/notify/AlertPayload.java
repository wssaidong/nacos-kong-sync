package io.github.wssaidong.nacossync.notify;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;

/**
 * generic 格式的出站 payload(issue 29 ADR):{event, subscription, cluster, service?, severity,
 * message, occurred_at, data};service 为空时整个字段省略。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AlertPayload(
        String event,
        String subscription,
        String cluster,
        String service,
        String severity,
        String message,
        @JsonProperty("occurred_at") String occurredAt,
        Map<String, Object> data) {}
