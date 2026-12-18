package io.github.wssaidong.nacossync.domain;

import java.util.List;

/**
 * Kong 上已存在的 upstream 摘要(归属校验与只读状态用)。
 */
public record UpstreamInfo(String id, String name, List<String> tags) {

    public UpstreamInfo {
        tags = tags == null ? List.of() : List.copyOf(tags);
    }
}
