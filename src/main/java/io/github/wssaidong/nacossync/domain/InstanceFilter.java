package io.github.wssaidong.nacossync.domain;

import java.util.List;
import java.util.Map;

/**
 * 实例过滤规则(issue 17):include 全部命中才保留,exclude 命中任一即排除。
 * metadata 键值匹配,cluster 按 Nacos 实例的 clusterName;空规则表示不过滤。
 * group 维度由订阅级 group 查询参数承担(Nacos 单次查询只返回一个 group 的实例)。
 */
public record InstanceFilter(
        Map<String, String> metadataInclude,
        Map<String, String> metadataExclude,
        List<String> clustersInclude,
        List<String> clustersExclude) {

    public static final InstanceFilter NONE = new InstanceFilter(Map.of(), Map.of(), List.of(), List.of());

    public InstanceFilter {
        metadataInclude = metadataInclude == null ? Map.of() : Map.copyOf(metadataInclude);
        metadataExclude = metadataExclude == null ? Map.of() : Map.copyOf(metadataExclude);
        clustersInclude = clustersInclude == null ? List.of() : List.copyOf(clustersInclude);
        clustersExclude = clustersExclude == null ? List.of() : List.copyOf(clustersExclude);
    }

    InstanceFilter normalized() {
        if (metadataInclude.isEmpty()
                && metadataExclude.isEmpty()
                && clustersInclude.isEmpty()
                && clustersExclude.isEmpty()) {
            return null;
        }
        return this;
    }

    public boolean isEmpty() {
        return metadataInclude.isEmpty()
                && metadataExclude.isEmpty()
                && clustersInclude.isEmpty()
                && clustersExclude.isEmpty();
    }

    /** 过滤判定:返回 true 表示实例通过。cluster 为空的实例只受 metadata 规则约束。 */
    public boolean accepts(Instance instance) {
        if (isEmpty()) {
            return true;
        }
        String cluster = instance.clusterName();
        for (Map.Entry<String, String> entry : metadataExclude.entrySet()) {
            if (entry.getValue().equals(instance.metadata().get(entry.getKey()))) {
                return false;
            }
        }
        if (!clustersExclude.isEmpty() && cluster != null && clustersExclude.contains(cluster)) {
            return false;
        }
        for (Map.Entry<String, String> entry : metadataInclude.entrySet()) {
            if (!entry.getValue().equals(instance.metadata().get(entry.getKey()))) {
                return false;
            }
        }
        if (!clustersInclude.isEmpty() && (cluster == null || !clustersInclude.contains(cluster))) {
            return false;
        }
        return true;
    }
}
