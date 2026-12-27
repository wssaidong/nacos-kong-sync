package io.github.wssaidong.nacossync.domain;

/**
 * 复制规则的按集群覆盖(issue 27):当前仅支持 sync_policy(如灾站降权);
 * 为空即沿用订阅自身策略,同步语义零分叉。
 */
public record TargetOverride(SyncPolicy syncPolicy) {

    public static final TargetOverride EMPTY = new TargetOverride(null);

    /** 订阅策略与规则覆盖的合成:规则未覆盖 sync_policy 时用订阅自身的。 */
    public SyncPolicy effectiveSyncPolicy(SyncPolicy subscriptionPolicy) {
        if (syncPolicy != null) {
            return syncPolicy;
        }
        return subscriptionPolicy == null ? SyncPolicy.DEFAULT : subscriptionPolicy;
    }

    public TargetOverride validated() {
        if (syncPolicy != null) {
            syncPolicy.validated();
        }
        return this;
    }
}
