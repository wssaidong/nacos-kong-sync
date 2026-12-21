package io.github.wssaidong.nacossync.sync;

import java.util.List;

/**
 * Kong 上当前的一条 target 记录(状态接口展示用,含 Kong 侧实际 tags)。
 */
public record ActualTarget(String id, String target, int weight, List<String> tags) {

    public ActualTarget {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public ActualTarget(String id, String target, int weight) {
        this(id, target, weight, List.of());
    }
}
