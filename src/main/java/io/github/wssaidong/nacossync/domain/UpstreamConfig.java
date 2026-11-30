package io.github.wssaidong.nacossync.domain;

import java.util.Map;

/**
 * 本组件新建 upstream 时透传的白名单字段(设计第 6 节):algorithm、hash_on 系列、healthchecks。
 * null 字段不下发;healthchecks 是整块透传。
 */
public record UpstreamConfig(
        String algorithm,
        String hashOn,
        String hashFallback,
        String hashOnHeader,
        String hashFallbackHeader,
        Map<String, Object> healthchecks) {

    public static final UpstreamConfig EMPTY = new UpstreamConfig(null, null, null, null, null, null);

    public UpstreamConfig {
        healthchecks = healthchecks == null ? null : Map.copyOf(healthchecks);
    }
}
