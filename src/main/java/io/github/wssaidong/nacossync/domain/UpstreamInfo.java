package io.github.wssaidong.nacossync.domain;

import java.util.List;
import java.util.Map;

/**
 * Kong 上已存在的 upstream 摘要(归属校验、只读状态与配置漂移对账用)。
 * 配置字段是 Kong 实际值,issue 12 白名单对账时与 UpstreamConfig 期望值比较。
 */
public record UpstreamInfo(
        String id,
        String name,
        List<String> tags,
        String algorithm,
        String hashOn,
        String hashFallback,
        String hashOnHeader,
        String hashFallbackHeader,
        Integer slots,
        Map<String, Object> healthchecks) {

    public UpstreamInfo {
        tags = tags == null ? List.of() : List.copyOf(tags);
        healthchecks = healthchecks == null ? null : Map.copyOf(healthchecks);
    }

    public UpstreamInfo(String id, String name, List<String> tags) {
        this(id, name, tags, null, null, null, null, null, null, null);
    }
}
