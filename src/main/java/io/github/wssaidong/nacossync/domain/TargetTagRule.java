package io.github.wssaidong.nacossync.domain;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * target tags 规则(issue 11):fromMetadata 把实例 metadata 的值映射成 tag,
 * 映射值作为前缀(分隔符需自带,如 "ver:"),前缀为空则直接用 metadata 值;
 * fixed 是与实例无关的固定 tags。两者都为空表示不下发 tags。
 */
public record TargetTagRule(Map<String, String> fromMetadata, List<String> fixed) {

    public static final TargetTagRule NONE = new TargetTagRule(Map.of(), List.of());

    public TargetTagRule {
        fromMetadata = fromMetadata == null ? Map.of() : Map.copyOf(fromMetadata);
        fixed = fixed == null ? List.of() : List.copyOf(fixed);
    }

    TargetTagRule normalized() {
        if (fromMetadata.isEmpty() && fixed.isEmpty()) {
            return null;
        }
        return this;
    }

    public boolean isEmpty() {
        return fromMetadata.isEmpty() && fixed.isEmpty();
    }

    /** 生成一个实例的 tags:固定 tags 在前,metadata 映射按键名排序,去重保序。 */
    public List<String> tagsFor(Instance instance) {
        if (isEmpty()) {
            return List.of();
        }
        List<String> tags = new ArrayList<>(fixed);
        Map<String, String> ordered = new TreeMap<>(fromMetadata);
        for (Map.Entry<String, String> entry : ordered.entrySet()) {
            String value = instance.metadata().get(entry.getKey());
            if (value == null || value.isEmpty()) {
                continue;
            }
            tags.add(entry.getValue() + value);
        }
        return List.copyOf(new LinkedHashSet<>(tags));
    }
}
