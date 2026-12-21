package io.github.wssaidong.nacossync.domain;

import java.util.Map;

/**
 * upstream 白名单字段(设计第 6 节 + issue 12):algorithm、hash_on 系列、slots、healthchecks。
 * null 字段不下发;healthchecks 是整块透传;slots 是 consistent-hashing 槽数。
 */
public record UpstreamConfig(
        String algorithm,
        String hashOn,
        String hashFallback,
        String hashOnHeader,
        String hashFallbackHeader,
        Integer slots,
        Map<String, Object> healthchecks) {

    public static final UpstreamConfig EMPTY = new UpstreamConfig(null, null, null, null, null, null, null);

    public UpstreamConfig {
        healthchecks = healthchecks == null ? null : Map.copyOf(healthchecks);
    }

    public UpstreamConfig(
            String algorithm,
            String hashOn,
            String hashFallback,
            String hashOnHeader,
            String hashFallbackHeader,
            Map<String, Object> healthchecks) {
        this(algorithm, hashOn, hashFallback, hashOnHeader, hashFallbackHeader, null, healthchecks);
    }

    /** 白名单里是否有任何期望值(reconcile_upstream_config 开启时才有对账意义)。 */
    public boolean hasAnyConfig() {
        return algorithm != null
                || hashOn != null
                || hashFallback != null
                || hashOnHeader != null
                || hashFallbackHeader != null
                || slots != null
                || (healthchecks != null && !healthchecks.isEmpty());
    }
}
