package io.github.wssaidong.nacossync.sync;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.InstanceFilter;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.TargetTagRule;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class DesiredCalculatorTest {

    private final Registry registry = new Registry(
            "reg-a", List.of("127.0.0.1:8848"), "2.x", RegistryTransport.POLL, 10, null, null, "/nacos", 5, false);

    private DesiredCalculator.Desired compute(SyncPolicy policy, List<Instance> instances) {
        Subscription subscription = new Subscription(
                "sub-a",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(),
                false,
                null,
                300,
                true,
                false,
                policy);
        return DesiredCalculator.compute(instances, "demo-svc", "nacos.reg-a.public.demo-svc", subscription, registry);
    }

    @Test
    void defaultPolicyScalesByHundredAndClamps() {
        DesiredCalculator.Desired desired = compute(
                SyncPolicy.DEFAULT,
                List.of(
                        new Instance("10.0.0.1", 8001, 2.0, true, true),
                        new Instance("10.0.0.2", 8002, 0.001, true, true),
                        new Instance("10.0.0.3", 8003, 1000.0, true, true)));
        assertThat(desired.targets())
                .containsExactly(
                        new DesiredTarget("10.0.0.1:8001", 200),
                        new DesiredTarget("10.0.0.2:8002", 1),
                        new DesiredTarget("10.0.0.3:8003", 65535));
        assertThat(desired.reason()).isNull();
    }

    @Test
    void rawStrategyUsesRoundedNacosValue() {
        DesiredCalculator.Desired desired = compute(
                new SyncPolicy("raw", null, null, null, null, null),
                List.of(
                        new Instance("10.0.0.1", 8001, 2.0, true, true),
                        new Instance("10.0.0.2", 8002, 0.5, true, true)));
        assertThat(desired.targets())
                .containsExactly(new DesiredTarget("10.0.0.1:8001", 2), new DesiredTarget("10.0.0.2:8002", 1));
    }

    @Test
    void normalizeWritesOneWhenAllEqualAndFallsBackToScaleOtherwise() {
        DesiredCalculator.Desired equal = compute(
                new SyncPolicy("normalize", null, null, null, null, null),
                List.of(
                        new Instance("10.0.0.1", 8001, 3.0, true, true),
                        new Instance("10.0.0.2", 8002, 3.0, true, true)));
        assertThat(equal.targets())
                .containsExactly(new DesiredTarget("10.0.0.1:8001", 1), new DesiredTarget("10.0.0.2:8002", 1));

        DesiredCalculator.Desired mixed = compute(
                new SyncPolicy("normalize", null, null, null, null, null),
                List.of(
                        new Instance("10.0.0.1", 8001, 3.0, true, true),
                        new Instance("10.0.0.2", 8002, 1.0, true, true)));
        assertThat(mixed.targets())
                .containsExactly(new DesiredTarget("10.0.0.1:8001", 300), new DesiredTarget("10.0.0.2:8002", 100));
    }

    @Test
    void fixedStrategyWritesConstantWeight() {
        DesiredCalculator.Desired desired = compute(
                new SyncPolicy("fixed", 50.0, null, null, null, null),
                List.of(
                        new Instance("10.0.0.1", 8001, 9.0, true, true),
                        new Instance("10.0.0.2", 8002, 0.1, true, true)));
        assertThat(desired.targets())
                .containsExactly(new DesiredTarget("10.0.0.1:8001", 50), new DesiredTarget("10.0.0.2:8002", 50));
    }

    @Test
    void targetTagsAreGeneratedFromRule() {
        TargetTagRule rule = new TargetTagRule(Map.of("ver", "v:"), List.of("az-a"));
        DesiredCalculator.Desired desired = compute(
                new SyncPolicy(null, null, null, rule, null, null),
                List.of(
                        new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("ver", "1.2")),
                        new Instance("10.0.0.2", 8002, 1.0, true, true, null, Map.of())));
        assertThat(desired.targets())
                .containsExactly(
                        new DesiredTarget("10.0.0.1:8001", 100, List.of("az-a", "v:1.2")),
                        new DesiredTarget("10.0.0.2:8002", 100, List.of("az-a")));
    }

    @Test
    void sameAddressKeepsFirstInstancesTags() {
        TargetTagRule rule = new TargetTagRule(Map.of("ver", "v:"), List.of());
        DesiredCalculator.Desired desired = compute(
                new SyncPolicy(null, null, null, rule, null, null),
                List.of(
                        new Instance("10.0.0.1", 8001, 2.0, true, true, null, Map.of("ver", "1")),
                        new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("ver", "2"))));
        assertThat(desired.targets()).containsExactly(new DesiredTarget("10.0.0.1:8001", 200, List.of("v:1")));
    }

    @Test
    void filterIncludesOnlyMatchingInstances() {
        InstanceFilter filter = new InstanceFilter(Map.of("gray", "false"), null, List.of("prod"), null);
        DesiredCalculator.Desired desired = compute(
                new SyncPolicy(null, null, filter, null, null, null),
                List.of(
                        new Instance("10.0.0.1", 8001, 1.0, true, true, "prod", Map.of("gray", "false")),
                        new Instance("10.0.0.2", 8002, 1.0, true, true, "prod", Map.of("gray", "true")),
                        new Instance("10.0.0.3", 8003, 1.0, true, true, "gray", Map.of("gray", "false"))));
        assertThat(desired.targets()).containsExactly(new DesiredTarget("10.0.0.1:8001", 100));
    }

    @Test
    void filterExcludeOnlyReportsAllFiltered() {
        InstanceFilter filter = new InstanceFilter(null, Map.of("env", "perf"), null, null);
        DesiredCalculator.Desired desired = compute(
                new SyncPolicy(null, null, filter, null, null, null),
                List.of(new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("env", "perf"))));
        assertThat(desired.weights()).isEmpty();
        assertThat(desired.reason()).isEqualTo("all_filtered");
    }

    @Test
    void mcpBridgeAndUnusableInstancesAreSkipped() {
        DesiredCalculator.Desired desired = compute(
                SyncPolicy.DEFAULT,
                List.of(
                        new Instance(
                                "10.0.0.9", 8009, 1.0, true, true, null, Map.of("register-resource", "mcp-bridge")),
                        new Instance("10.0.0.1", 8001, 0.0, true, true),
                        new Instance("10.0.0.2", 8002, 1.0, false, true),
                        new Instance("10.0.0.3", 8003, 1.0, true, false),
                        new Instance("10.0.0.4", 0, 1.0, true, true)));
        assertThat(desired.weights()).isEmpty();
        assertThat(desired.reason()).isEqualTo("all_disabled");
    }

    @Test
    void emptyReasonsFollowPriority() {
        assertThat(compute(SyncPolicy.DEFAULT, List.of()).reason()).isEqualTo("no_instances");
        assertThat(compute(SyncPolicy.DEFAULT, List.of(new Instance("10.0.0.1", 8001, 1.0, false, true)))
                        .reason())
                .isEqualTo("all_unhealthy");
        assertThat(compute(SyncPolicy.DEFAULT, List.of(new Instance("10.0.0.1", 8001, 1.0, true, false)))
                        .reason())
                .isEqualTo("all_disabled");
    }

    @Test
    void kongWeightClampsAcrossStrategies() {
        assertThat(DesiredCalculator.kongWeight(SyncPolicy.DEFAULT, 0.001, false))
                .isEqualTo(1);
        assertThat(DesiredCalculator.kongWeight(SyncPolicy.DEFAULT, 1.234, false))
                .isEqualTo(123);
        assertThat(DesiredCalculator.kongWeight(SyncPolicy.DEFAULT, 1000, false))
                .isEqualTo(65535);
        assertThat(DesiredCalculator.kongWeight(SyncPolicy.DEFAULT, 655.35, false))
                .isEqualTo(65535);
        assertThat(DesiredCalculator.kongWeight(new SyncPolicy("fixed", 1.0, null, null, null, null), 999, false))
                .isEqualTo(1);
        assertThat(DesiredCalculator.kongWeight(new SyncPolicy("raw", null, null, null, null, null), 0.4, false))
                .isEqualTo(1);
    }
}
