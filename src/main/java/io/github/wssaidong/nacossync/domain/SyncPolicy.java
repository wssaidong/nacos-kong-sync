package io.github.wssaidong.nacossync.domain;

import java.util.List;
import java.util.Locale;

/**
 * 订阅级同步策略(设计第 6 节扩展):全部字段可缺省,缺省即既有行为。
 * weightStrategy:scale(Nacos 权重 ×100,默认)/ raw / normalize / fixed;
 * fixedWeight:fixed 策略的固定权重;filters:实例 include/exclude;
 * targetTags:实例 metadata 与固定值到 target tags 的映射;drainSec:优雅摘流等待秒数;
 * reconcileUpstreamConfig:upstream 配置漂移收敛开关;canary:金丝雀发布分组策略(issue 28)。
 */
public record SyncPolicy(
        String weightStrategy,
        Double fixedWeight,
        InstanceFilter filters,
        TargetTagRule targetTags,
        Integer drainSec,
        Boolean reconcileUpstreamConfig,
        CanaryPolicy canary) {

    public static final SyncPolicy DEFAULT = new SyncPolicy(null, null, null, null, null, null, null);
    public static final List<String> WEIGHT_STRATEGIES = List.of("scale", "raw", "normalize", "fixed");

    public SyncPolicy {
        filters = filters == null ? null : filters.normalized();
        targetTags = targetTags == null ? null : targetTags.normalized();
    }

    public SyncPolicy(
            String weightStrategy,
            Double fixedWeight,
            InstanceFilter filters,
            TargetTagRule targetTags,
            Integer drainSec,
            Boolean reconcileUpstreamConfig) {
        this(weightStrategy, fixedWeight, filters, targetTags, drainSec, reconcileUpstreamConfig, null);
    }

    public String effectiveWeightStrategy() {
        if (weightStrategy == null || weightStrategy.isBlank()) {
            return "scale";
        }
        return weightStrategy.trim().toLowerCase(Locale.ROOT);
    }

    public int effectiveDrainSec() {
        return drainSec == null || drainSec < 0 ? 0 : drainSec;
    }

    public boolean effectiveReconcileUpstreamConfig() {
        return reconcileUpstreamConfig != null && reconcileUpstreamConfig;
    }

    public double effectiveFixedWeight() {
        return fixedWeight == null ? 100.0 : fixedWeight;
    }

    /** 规范化校验:非法取值直接抛 IllegalArgumentException,由 API 层转成 400。 */
    public SyncPolicy validated() {
        String strategy = effectiveWeightStrategy();
        if (!WEIGHT_STRATEGIES.contains(strategy)) {
            throw new IllegalArgumentException(
                    "weight_strategy must be one of " + WEIGHT_STRATEGIES + ", got [" + weightStrategy + "]");
        }
        if ("fixed".equals(strategy) && (fixedWeight == null || fixedWeight < 1 || fixedWeight > 65535)) {
            throw new IllegalArgumentException("fixed_weight must be between 1 and 65535 when weight_strategy=fixed");
        }
        if (fixedWeight != null && (fixedWeight < 1 || fixedWeight > 65535)) {
            throw new IllegalArgumentException("fixed_weight must be between 1 and 65535");
        }
        if (drainSec != null && drainSec < 0) {
            throw new IllegalArgumentException("drain_sec must be >= 0");
        }
        if (canary != null) {
            canary.validated();
        }
        return this;
    }
}
