package io.github.wssaidong.nacossync.domain;

/**
 * 复制规则(issue 27,方案 B):一条订阅向另一个 Kong 集群的 1→1 复制目标;
 * 引擎按规则扇出,ownership tag 仍为 nacos-sync:<订阅名>。无规则的订阅行为不变。
 */
public record ReplicationRule(String subscription, String kongCluster, TargetOverride configOverride, boolean enabled) {

    public ReplicationRule {
        configOverride = configOverride == null ? TargetOverride.EMPTY : configOverride;
    }
}
