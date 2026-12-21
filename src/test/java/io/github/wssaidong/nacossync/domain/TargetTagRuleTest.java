package io.github.wssaidong.nacossync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TargetTagRuleTest {

    private Instance instance(Map<String, String> metadata) {
        return new Instance("10.0.0.1", 8001, 1.0, true, true, null, metadata);
    }

    @Test
    void tagsCombineFixedPrefixAndMetadataValuesInKeyOrder() {
        TargetTagRule rule = new TargetTagRule(Map.of("region", "reg:", "ver", "v:"), List.of("az-a"));
        List<String> tags = rule.tagsFor(instance(Map.of("ver", "1.2", "region", "cn-north")));
        assertThat(tags).containsExactly("az-a", "reg:cn-north", "v:1.2");
    }

    @Test
    void emptyPrefixUsesMetadataValueDirectly() {
        TargetTagRule rule = new TargetTagRule(Map.of("ver", ""), List.of());
        assertThat(rule.tagsFor(instance(Map.of("ver", "1.2")))).containsExactly("1.2");
    }

    @Test
    void missingMetadataKeyIsSkipped() {
        TargetTagRule rule = new TargetTagRule(Map.of("ver", "v:"), List.of("fixed"));
        assertThat(rule.tagsFor(instance(Map.of()))).containsExactly("fixed");
        assertThat(rule.tagsFor(instance(Map.of("ver", "")))).containsExactly("fixed");
    }

    @Test
    void duplicatesAreRemovedKeepingFirstOccurrence() {
        TargetTagRule rule = new TargetTagRule(Map.of("ver", ""), List.of("tag"));
        assertThat(rule.tagsFor(instance(Map.of("ver", "tag")))).containsExactly("tag");
    }

    @Test
    void emptyRuleGeneratesNothing() {
        assertThat(TargetTagRule.NONE.isEmpty()).isTrue();
        assertThat(TargetTagRule.NONE.tagsFor(instance(Map.of("k", "v")))).isEmpty();
    }
}
