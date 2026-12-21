package io.github.wssaidong.nacossync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InstanceFilterTest {

    private Instance instance(Map<String, String> metadata, String cluster) {
        return new Instance("10.0.0.1", 8001, 1.0, true, true, cluster, metadata);
    }

    @Test
    void emptyFilterAcceptsEverything() {
        assertThat(InstanceFilter.NONE.accepts(instance(Map.of("k", "v"), "c1")))
                .isTrue();
        assertThat(new InstanceFilter(null, null, null, null).accepts(instance(Map.of(), null)))
                .isTrue();
    }

    @Test
    void metadataIncludeRequiresAllEntries() {
        InstanceFilter filter = new InstanceFilter(Map.of("ver", "v2", "az", "a"), null, null, null);
        assertThat(filter.accepts(instance(Map.of("ver", "v2", "az", "a"), null)))
                .isTrue();
        assertThat(filter.accepts(instance(Map.of("ver", "v2"), null))).isFalse();
        assertThat(filter.accepts(instance(Map.of("ver", "v2", "az", "b"), null)))
                .isFalse();
    }

    @Test
    void metadataExcludeDropsAnyMatch() {
        InstanceFilter filter = new InstanceFilter(null, Map.of("gray", "true"), null, null);
        assertThat(filter.accepts(instance(Map.of("gray", "true"), null))).isFalse();
        assertThat(filter.accepts(instance(Map.of("gray", "false"), null))).isTrue();
        assertThat(filter.accepts(instance(Map.of(), null))).isTrue();
    }

    @Test
    void clusterRulesMatchClusterName() {
        InstanceFilter include = new InstanceFilter(null, null, List.of("c1", "c2"), null);
        assertThat(include.accepts(instance(Map.of(), "c1"))).isTrue();
        assertThat(include.accepts(instance(Map.of(), "c3"))).isFalse();
        assertThat(include.accepts(instance(Map.of(), null))).isFalse();

        InstanceFilter exclude = new InstanceFilter(null, null, null, List.of("gray"));
        assertThat(exclude.accepts(instance(Map.of(), "gray"))).isFalse();
        assertThat(exclude.accepts(instance(Map.of(), "prod"))).isTrue();
    }

    @Test
    void excludeWinsOverInclude() {
        InstanceFilter filter =
                new InstanceFilter(Map.of("ver", "v2"), Map.of("env", "perf"), List.of("c1"), List.of("c1"));
        assertThat(filter.accepts(instance(Map.of("ver", "v2"), "c1"))).isFalse();
    }

    @Test
    void emptyRuleSetsNormalizeToNullInSyncPolicy() {
        assertThat(new SyncPolicy(null, null, InstanceFilter.NONE, null, null, null).filters())
                .isNull();
    }
}
