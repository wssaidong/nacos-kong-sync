package io.github.wssaidong.nacossync.sync;

import java.util.List;

/**
 * 期望写入 Kong 的一个 target(地址已归一化,权重已换算,tags 按 issue 11 规则生成;空列表不下发)。
 */
public record DesiredTarget(String target, int weight, List<String> tags) {

    public DesiredTarget {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public DesiredTarget(String target, int weight) {
        this(target, weight, List.of());
    }
}
