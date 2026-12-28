package io.github.wssaidong.nacossync.sync;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.CanaryPolicy;
import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * 金丝雀发布权重策略(issue 28)引擎侧验收:灰度权重作为常规 target 写入落账、
 * 空灰度组全量回落 base 不产生空期望、比例配置经引擎重建后即时重算生效。
 */
class CanarySyncEngineTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final SyncMetrics metrics = new SyncMetrics(meterRegistry);

    private Subscription canarySubscription(int percent) {
        return new Subscription(
                "sub-a",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc")),
                false,
                UpstreamConfig.EMPTY,
                300,
                true,
                false,
                new SyncPolicy(
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        new CanaryPolicy(new CanaryPolicy.MatchRule(Map.of("version", "gray")), percent)));
    }

    private Registry registry(RegistryTransport transport) {
        return new Registry("reg-a", List.of("127.0.0.1:8848"), "2.x", transport, 10, null, null, "/nacos", 5, false);
    }

    private KongCluster kongCluster() {
        return new KongCluster("kong-a", "http://127.0.0.1:8001", null, null, 5, false, false, "3.9.2");
    }

    private SyncEngine engine(Subscription subscription, FakeSource source, FakeGateway gateway) {
        return new SyncEngine(
                subscription,
                registry(RegistryTransport.POLL),
                kongCluster(),
                Map.of("demo-svc", "nacos.reg-a.public.demo-svc"),
                source,
                gateway,
                metrics,
                new AtomicLong(1000)::get,
                new RecordingAlerts());
    }

    @Test
    void canaryWeightAdjustmentFlowsThroughGatewayWrites() {
        Subscription subscription = canarySubscription(10);
        FakeSource source = new FakeSource();
        source.instances = List.of(
                new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.2", 8002, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.9", 8009, 1.0, true, true, null, Map.of("version", "gray")));
        FakeGateway gateway = new FakeGateway();
        SyncEngine engine = engine(subscription, source, gateway);

        engine.reconcileNow("demo-svc");

        // 灰度调整作为常规 target 写入落账(issue 47 的 nks.targets.changes 由此自然产生)
        assertThat(gateway.added)
                .containsExactly(
                        new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.1:8001", 100),
                        new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.2:8002", 100),
                        new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.9:8009", 22));
        engine.close();
    }

    @Test
    void canaryEmptyGrayGroupKeepsBaseTargets() {
        Subscription subscription = canarySubscription(10);
        FakeSource source = new FakeSource();
        source.instances = List.of(
                new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.2", 8002, 1.0, true, true, null, Map.of("version", "stable")));
        FakeGateway gateway = new FakeGateway();
        SyncEngine engine = engine(subscription, source, gateway);

        engine.reconcileNow("demo-svc");

        // 空灰度组自动全量回落 base:期望 target 不为空、状态 synced,不会 503
        assertThat(gateway.added)
                .containsExactly(
                        new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.1:8001", 100),
                        new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.2:8002", 100));
        assertThat(engine.status().services().get(0).state()).isEqualTo("synced");
        assertThat(engine.status().services().get(0).desired()).hasSize(2);
        engine.close();
    }

    /** 比例热更新:manager.reload 用新订阅重建引擎后,同一实例集期望权重按新比例重算。 */
    @Test
    void canaryPercentHotUpdateRecomputesDesiredWeights() {
        FakeSource source = new FakeSource();
        source.instances = List.of(
                new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.2", 8002, 1.0, true, true, null, Map.of("version", "stable")),
                new Instance("10.0.0.9", 8009, 1.0, true, true, null, Map.of("version", "gray")));

        FakeGateway gateway10 = new FakeGateway();
        SyncEngine engine10 = engine(canarySubscription(10), source, gateway10);
        engine10.reconcileNow("demo-svc");
        assertThat(gateway10.added).contains(new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.9:8009", 22));
        engine10.close();

        FakeGateway gateway50 = new FakeGateway();
        SyncEngine engine50 = engine(canarySubscription(50), source, gateway50);
        engine50.reconcileNow("demo-svc");
        assertThat(gateway50.added)
                .contains(new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.9:8009", 200));
        engine50.close();
    }
}
