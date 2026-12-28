package io.github.wssaidong.nacossync.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SyncPolicyTest {

    @Test
    void defaultsMatchLegacyBehavior() {
        SyncPolicy policy = SyncPolicy.DEFAULT;
        assertThat(policy.effectiveWeightStrategy()).isEqualTo("scale");
        assertThat(policy.effectiveDrainSec()).isEqualTo(0);
        assertThat(policy.effectiveReconcileUpstreamConfig()).isFalse();
        assertThat(policy.effectiveFixedWeight()).isEqualTo(100.0);
    }

    @Test
    void blankWeightStrategyFallsBackToScale() {
        assertThat(new SyncPolicy(" ", null, null, null, null, null).effectiveWeightStrategy())
                .isEqualTo("scale");
        assertThat(new SyncPolicy("FIXED", null, null, null, null, null).effectiveWeightStrategy())
                .isEqualTo("fixed");
    }

    @Test
    void rejectsUnknownStrategy() {
        assertThatThrownBy(() -> new SyncPolicy("magic", null, null, null, null, null).validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("weight_strategy");
    }

    @Test
    void fixedStrategyRequiresFixedWeight() {
        assertThatThrownBy(() -> new SyncPolicy("fixed", null, null, null, null, null).validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("fixed_weight");
        assertThatThrownBy(() -> new SyncPolicy("fixed", 0.0, null, null, null, null).validated())
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new SyncPolicy("fixed", 65535.0, null, null, null, null).validated())
                .isNotNull();
    }

    @Test
    void rejectsNegativeDrainSec() {
        assertThatThrownBy(() -> new SyncPolicy(null, null, null, null, -1, null).validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("drain_sec");
        assertThat(new SyncPolicy(null, null, null, null, 30, null).validated().effectiveDrainSec())
                .isEqualTo(30);
    }

    @Test
    void emptyFiltersAndTagRulesNormalizeToNull() {
        SyncPolicy policy = new SyncPolicy(
                null,
                null,
                new InstanceFilter(Map.of(), Map.of(), List.of(), List.of()),
                new TargetTagRule(Map.of(), List.of()),
                null,
                null);
        assertThat(policy.filters()).isNull();
        assertThat(policy.targetTags()).isNull();
    }

    @Test
    void negativeDrainSecClampsToZeroInEffectiveValue() {
        assertThat(new SyncPolicy(null, null, null, null, -5, null).effectiveDrainSec())
                .isEqualTo(0);
    }

    @Test
    void defaultPolicyHasNoCanary() {
        assertThat(SyncPolicy.DEFAULT.canary()).isNull();
    }

    @Test
    void canaryAcceptsBoundaryPercents() {
        assertThat(new SyncPolicy(null, null, null, null, null, null, canary("version", "gray", 0))
                        .validated()
                        .canary()
                        .percent())
                .isZero();
        assertThat(new SyncPolicy(null, null, null, null, null, null, canary("version", "gray", 100))
                        .validated()
                        .canary()
                        .percent())
                .isEqualTo(100);
    }

    @Test
    void canaryRejectsOutOfRangePercent() {
        for (int invalid : new int[] {-1, 101, 1000}) {
            assertThatThrownBy(
                            () -> new SyncPolicy(null, null, null, null, null, null, canary("version", "gray", invalid))
                                    .validated())
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("canary.weight_percent");
        }
        assertThatThrownBy(() ->
                        new SyncPolicy(null, null, null, null, null, null, canary("version", "gray", null)).validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("canary.weight_percent");
    }

    @Test
    void canaryRequiresSingleConditionMatch() {
        assertThat(new SyncPolicy(null, null, null, null, null, null, canary("version", "gray", 10))
                        .validated()
                        .canary()
                        .percent())
                .isEqualTo(10);
        assertThatThrownBy(() ->
                        new SyncPolicy(null, null, null, null, null, null, new CanaryPolicy(null, 10)).validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("canary.match.metadata");
        assertThatThrownBy(() -> new SyncPolicy(
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                new CanaryPolicy(new CanaryPolicy.MatchRule(Map.of()), 10))
                        .validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("canary.match.metadata");
        assertThatThrownBy(() -> new SyncPolicy(
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                new CanaryPolicy(new CanaryPolicy.MatchRule(Map.of("v", "a", "env", "b")), 10))
                        .validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("single");
    }

    @Test
    void canaryRejectsBlankKeyAndNullValue() {
        assertThatThrownBy(() -> new SyncPolicy(
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                new CanaryPolicy(new CanaryPolicy.MatchRule(Map.of(" ", "gray")), 10))
                        .validated())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("canary.match.metadata");
        Map<String, String> nullValue = new java.util.HashMap<>();
        nullValue.put("version", null);
        assertThatThrownBy(() -> new CanaryPolicy.MatchRule(nullValue))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("canary.match.metadata");
    }

    @Test
    void canaryMatchesExactMetadataValue() {
        CanaryPolicy canary = canary("version", "gray", 10);
        assertThat(canary.matches(new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("version", "gray"))))
                .isTrue();
        assertThat(canary.matches(new Instance("10.0.0.2", 8002, 1.0, true, true, null, Map.of("version", "stable"))))
                .isFalse();
        assertThat(canary.matches(new Instance("10.0.0.3", 8003, 1.0, true, true, null, Map.of())))
                .isFalse();
    }

    private static CanaryPolicy canary(String key, String value, Integer percent) {
        return new CanaryPolicy(new CanaryPolicy.MatchRule(Map.of(key, value)), percent);
    }
}
