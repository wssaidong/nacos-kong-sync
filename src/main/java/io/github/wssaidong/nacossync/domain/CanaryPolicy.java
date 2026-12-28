package io.github.wssaidong.nacossync.domain;

import java.util.Map;

/**
 * 金丝雀发布策略(issue 28):match.metadata 以单条 key=value 精确匹配划出灰度组,
 * 组间按 weight_percent 分流、组内沿用既有权重换算策略;为 null 即既有行为。
 */
public record CanaryPolicy(MatchRule match, Integer weightPercent) {

    public static final int MIN_PERCENT = 0;
    public static final int MAX_PERCENT = 100;

    /** 灰度组匹配规则(首版仅支持单条件):metadata 恰好一个 key=value。 */
    public record MatchRule(Map<String, String> metadata) {

        public MatchRule {
            if (metadata != null) {
                for (Map.Entry<String, String> entry : metadata.entrySet()) {
                    if (entry.getKey() == null || entry.getKey().isBlank()) {
                        throw new IllegalArgumentException("canary.match.metadata key must not be blank");
                    }
                    if (entry.getValue() == null) {
                        throw new IllegalArgumentException("canary.match.metadata value must not be null");
                    }
                }
            }
            metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
        }
    }

    /** 灰度组判定:单条件 key=value 精确等值匹配实例 metadata。 */
    public boolean matches(Instance instance) {
        if (match == null || match.metadata().size() != 1) {
            return false;
        }
        Map.Entry<String, String> condition =
                match.metadata().entrySet().iterator().next();
        return condition.getValue().equals(instance.metadata().get(condition.getKey()));
    }

    /** 是否具备生效条件(match 单条件 + weight_percent 已配置),未生效即回落既有行为。 */
    public boolean configured() {
        return match != null && match.metadata().size() == 1 && weightPercent != null;
    }

    public int percent() {
        return weightPercent == null ? MIN_PERCENT : weightPercent;
    }

    public CanaryPolicy validated() {
        if (match == null || match.metadata().isEmpty()) {
            throw new IllegalArgumentException("canary.match.metadata supports exactly one key=value condition");
        }
        if (match.metadata().size() > 1) {
            throw new IllegalArgumentException("canary.match.metadata supports only a single key=value condition");
        }
        if (weightPercent == null || weightPercent < MIN_PERCENT || weightPercent > MAX_PERCENT) {
            throw new IllegalArgumentException("canary.weight_percent must be between 0 and 100");
        }
        return this;
    }
}
