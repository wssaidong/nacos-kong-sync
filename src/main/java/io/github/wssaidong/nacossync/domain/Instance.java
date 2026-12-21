package io.github.wssaidong.nacossync.domain;

import java.util.Map;

/**
 * Nacos 返回的原始实例,不过滤(设计第 18 节:过滤规则放在同步器里)。
 * clusterName 是 Nacos 实例的 cluster 标记,来源不提供时为 null。
 */
public record Instance(
        String ip,
        int port,
        double weight,
        boolean healthy,
        boolean enabled,
        String clusterName,
        Map<String, String> metadata) {

    public Instance {
        clusterName = clusterName == null || clusterName.isBlank() ? null : clusterName;
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public Instance(String ip, int port, double weight, boolean healthy, boolean enabled) {
        this(ip, port, weight, healthy, enabled, null, Map.of());
    }

    public Instance(
            String ip, int port, double weight, boolean healthy, boolean enabled, Map<String, String> metadata) {
        this(ip, port, weight, healthy, enabled, null, metadata);
    }
}
