package io.github.wssaidong.nacossync.domain;

import java.util.List;

/**
 * 一条订阅:把某个注册中心里某些服务的实例同步到某个 Kong 集群(设计第 6 节)。
 * notifications 为订阅级告警 webhook(issue 29),空列表即未配置、行为与结构完全不变。
 */
public record Subscription(
        String name,
        String kongCluster,
        String registry,
        String namespace,
        String group,
        List<ServiceRef> services,
        boolean adoptExisting,
        UpstreamConfig upstreamConfig,
        int emptyGraceSec,
        boolean enabled,
        boolean discoverAll,
        SyncPolicy syncPolicy,
        List<WebhookEndpoint> notifications) {

    public Subscription {
        services = List.copyOf(services);
        syncPolicy = syncPolicy == null ? SyncPolicy.DEFAULT : syncPolicy;
        notifications = notifications == null ? List.of() : List.copyOf(notifications);
    }

    public Subscription(
            String name,
            String kongCluster,
            String registry,
            String namespace,
            String group,
            List<ServiceRef> services,
            boolean adoptExisting,
            UpstreamConfig upstreamConfig,
            int emptyGraceSec,
            boolean enabled,
            boolean discoverAll,
            SyncPolicy syncPolicy) {
        this(
                name,
                kongCluster,
                registry,
                namespace,
                group,
                services,
                adoptExisting,
                upstreamConfig,
                emptyGraceSec,
                enabled,
                discoverAll,
                syncPolicy,
                List.of());
    }

    public Subscription(
            String name,
            String kongCluster,
            String registry,
            String namespace,
            String group,
            List<ServiceRef> services,
            boolean adoptExisting,
            UpstreamConfig upstreamConfig,
            int emptyGraceSec,
            boolean enabled,
            boolean discoverAll) {
        this(
                name,
                kongCluster,
                registry,
                namespace,
                group,
                services,
                adoptExisting,
                upstreamConfig,
                emptyGraceSec,
                enabled,
                discoverAll,
                SyncPolicy.DEFAULT,
                List.of());
    }

    public Subscription(
            String name,
            String kongCluster,
            String registry,
            String namespace,
            String group,
            List<ServiceRef> services,
            boolean adoptExisting,
            UpstreamConfig upstreamConfig,
            int emptyGraceSec,
            boolean enabled) {
        this(
                name,
                kongCluster,
                registry,
                namespace,
                group,
                services,
                adoptExisting,
                upstreamConfig,
                emptyGraceSec,
                enabled,
                false,
                SyncPolicy.DEFAULT,
                List.of());
    }
}
