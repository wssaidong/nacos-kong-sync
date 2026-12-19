package io.github.wssaidong.nacossync.domain;

import java.util.Map;

/**
 * Nacos 返回的原始实例,不过滤(设计第 18 节:过滤规则放在同步器里)。
 */
public record Instance(
        String ip, int port, double weight, boolean healthy, boolean enabled, Map<String, String> metadata) {

    public Instance {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }

    public Instance(String ip, int port, double weight, boolean healthy, boolean enabled) {
        this(ip, port, weight, healthy, enabled, Map.of());
    }
}
