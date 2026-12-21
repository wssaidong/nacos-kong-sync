package io.github.wssaidong.nacossync.domain;

import java.util.List;

/**
 * Kong 上的一条 target 记录。id 是列表接口返回的记录 id,PATCH 和 DELETE 都用它;
 * target 是 Kong 归一化后的地址,直接当比较键;tags 是 Kong 侧实际标签。
 */
public record Target(String id, String target, int weight, List<String> tags) {

    public Target {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }

    public Target(String id, String target, int weight) {
        this(id, target, weight, List.of());
    }
}
