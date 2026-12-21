package io.github.wssaidong.nacossync.manager;

import io.github.wssaidong.nacossync.config.NksProperties;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.kong.KongAdminClient;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.naming.ServiceUpstreams;
import io.github.wssaidong.nacossync.registry.NacosCredentials;
import io.github.wssaidong.nacossync.registry.NacosInstanceSource;
import io.github.wssaidong.nacossync.registry.NacosNotifier;
import io.github.wssaidong.nacossync.registry.NacosNotifierFactory;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import io.github.wssaidong.nacossync.source.HttpInstanceSource;
import io.github.wssaidong.nacossync.store.TargetEventRepository;
import io.github.wssaidong.nacossync.sync.InstanceSource;
import io.github.wssaidong.nacossync.sync.KongGateway;
import io.github.wssaidong.nacossync.sync.RecordingKongGateway;
import io.github.wssaidong.nacossync.sync.SyncEngine;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 把一条订阅的配置装配成同步器;生产用真实 Nacos/Kong 客户端,测试可用假实现替换。
 */
@Component
public class SyncEngineFactory {

    private final NacosNotifierFactory notifierFactory;
    private final SecretLookup secrets;
    private final SyncMetrics metrics;
    private final TargetEventRepository targetEvents;
    private final NksProperties properties;

    public SyncEngineFactory(
            NacosNotifierFactory notifierFactory,
            SecretLookup secrets,
            SyncMetrics metrics,
            TargetEventRepository targetEvents,
            NksProperties properties) {
        this.notifierFactory = notifierFactory;
        this.secrets = secrets;
        this.metrics = metrics;
        this.targetEvents = targetEvents;
        this.properties = properties;
    }

    public SyncEngine create(Subscription subscription, Registry registry, KongCluster cluster) {
        Map<String, String> resolved = ServiceUpstreams.resolve(subscription, registry.name());
        InstanceSource source = createSource(subscription, registry);
        KongGateway gateway = new RecordingKongGateway(
                new KongAdminClient(cluster, secrets),
                targetEvents,
                subscription.name(),
                resolved,
                properties.getMaxTargetEvents());
        return new SyncEngine(subscription, registry, cluster, resolved, source, gateway, metrics, System::nanoTime);
    }

    /** 按 registry.type 装配实例来源(issue 13):nacos 走 Nacos SDK 通道,http 走通用 HTTP 端点。 */
    private InstanceSource createSource(Subscription subscription, Registry registry) {
        if (registry.isHttpSource()) {
            return new HttpInstanceSource(registry);
        }
        NacosCredentials credentials = new NacosCredentials(secrets);
        NacosNotifier notifier = createNotifierIfPush(subscription, registry, credentials);
        return new NacosInstanceSource(registry, subscription.namespace(), subscription.group(), credentials, notifier);
    }

    private NacosNotifier createNotifierIfPush(
            Subscription subscription, Registry registry, NacosCredentials credentials) {
        if (!"push".equals(registry.effectiveTransport())) {
            return null;
        }
        Optional<NacosCredentials.Resolved> resolved = credentials.resolve(registry);
        if (resolved.isEmpty()) {
            return null;
        }
        return notifierFactory.create(registry, subscription.namespace(), resolved.get());
    }
}
