package io.github.wssaidong.nacossync.manager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.ReplicationRule;
import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.TargetOverride;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.UpstreamInfo;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.notify.AlertEvent;
import io.github.wssaidong.nacossync.notify.AlertEventType;
import io.github.wssaidong.nacossync.store.KongClusterRepository;
import io.github.wssaidong.nacossync.store.RegistryRepository;
import io.github.wssaidong.nacossync.store.ReplicationRuleRepository;
import io.github.wssaidong.nacossync.store.SubscriptionRepository;
import io.github.wssaidong.nacossync.sync.InstanceSource;
import io.github.wssaidong.nacossync.sync.KongGateway;
import io.github.wssaidong.nacossync.sync.RecordingAlerts;
import io.github.wssaidong.nacossync.sync.SubscriptionStatus;
import io.github.wssaidong.nacossync.sync.SyncEngine;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 复制规则的引擎扇出(issue 27):一次订阅对账按规则扇出到多个目标集群,
 * 单目标失败独立退避,不影响其他目标;无规则订阅与单引擎行为完全一致。
 */
class SubscriptionManagerTest {

    private SubscriptionRepository subscriptions;
    private RegistryRepository registries;
    private KongClusterRepository kongClusters;
    private ReplicationRuleRepository replicationRules;
    private SyncEngineFactory engineFactory;
    private SubscriptionManager manager;
    private final RecordingAlerts alerts = new RecordingAlerts();

    private final Map<String, TestSource> sources = new LinkedHashMap<>();
    private final Map<String, TestGateway> gateways = new LinkedHashMap<>();

    @BeforeEach
    void setUp() {
        subscriptions = mock(SubscriptionRepository.class);
        registries = mock(RegistryRepository.class);
        kongClusters = mock(KongClusterRepository.class);
        replicationRules = mock(ReplicationRuleRepository.class);
        engineFactory = mock(SyncEngineFactory.class);
        manager = new SubscriptionManager(
                subscriptions, registries, kongClusters, replicationRules, engineFactory, alerts);
        when(engineFactory.create(any(), any(), any(), any())).thenAnswer(invocation -> {
            Subscription subscription = invocation.getArgument(0);
            KongCluster cluster = invocation.getArgument(2);
            SyncPolicy override = invocation.getArgument(3);
            TestSource source = sources.computeIfAbsent(cluster.name(), key -> new TestSource());
            TestGateway gateway = gateways.computeIfAbsent(cluster.name(), key -> new TestGateway());
            assertThat(override).isNull();
            return new SyncEngine(
                    subscription,
                    invocation.getArgument(1),
                    cluster,
                    Map.of("demo-svc", "nacos.reg-a.public.demo-svc"),
                    source,
                    gateway,
                    new SyncMetrics(new SimpleMeterRegistry()),
                    System::nanoTime,
                    alerts);
        });
    }

    private Subscription subscription(String kongCluster) {
        return new Subscription(
                "sub-a",
                kongCluster,
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc")),
                false,
                UpstreamConfig.EMPTY,
                300,
                true);
    }

    private void stubHappyStack(Subscription subscription, ReplicationRule... rules) {
        when(subscriptions.findByName("sub-a")).thenReturn(Optional.of(subscription));
        when(subscriptions.findAll(null, null)).thenReturn(List.of(subscription));
        when(registries.findByName("reg-a"))
                .thenReturn(Optional.of(new Registry(
                        "reg-a",
                        List.of("127.0.0.1:8848"),
                        "2.x",
                        RegistryTransport.POLL,
                        3600,
                        null,
                        null,
                        "/nacos",
                        5,
                        false)));
        when(kongClusters.findByName(anyString()))
                .thenAnswer(invocation -> Optional.of(new KongCluster(
                        invocation.getArgument(0), "http://127.0.0.1:8001", null, null, 5, false, false, "3.9.2")));
        when(replicationRules.findBySubscription("sub-a")).thenReturn(List.of(rules));
    }

    private void registerInstances(String cluster, String address, double weight) {
        sources.computeIfAbsent(cluster, key -> new TestSource()).instances = List.of(
                new Instance(address.split(":")[0], Integer.parseInt(address.split(":")[1]), weight, true, true));
    }

    @Test
    void noRulesKeepsSingleEngineBehaviorWithoutTargets() {
        stubHappyStack(subscription("kong-a"));
        registerInstances("kong-a", "10.0.0.1:8001", 1.0);

        manager.startAll();
        manager.triggerSync("sub-a", null);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            SubscriptionStatus status = manager.status("sub-a").orElseThrow();
            assertThat(status.state()).isEqualTo("synced");
            assertThat(status.targets()).isNull();
        });
        assertThat(gateways.get("kong-a").added).hasSize(1);
    }

    @Test
    void fansOutToOneEnginePerRuleTarget() {
        stubHappyStack(subscription("kong-a"), new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true));
        registerInstances("kong-a", "10.0.0.1:8001", 1.0);
        registerInstances("kong-b", "10.0.0.1:8001", 1.0);

        manager.startAll();
        List<String> triggered = manager.triggerSync("sub-a", null);

        assertThat(triggered).containsExactly("demo-svc");
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(gateways.get("kong-a").added).hasSize(1);
            assertThat(gateways.get("kong-b").added).hasSize(1);
            SubscriptionStatus status = manager.status("sub-a").orElseThrow();
            assertThat(status.state()).isEqualTo("synced");
            assertThat(status.targets()).hasSize(2);
            assertThat(status.targets()).extracting(t -> t.cluster()).containsExactly("kong-a", "kong-b");
            assertThat(status.targets()).allSatisfy(t -> assertThat(t.state()).isEqualTo("synced"));
        });
    }

    @Test
    void ruleTargetFailureIsIsolatedWithIndependentBackoffAndCatchUp() {
        stubHappyStack(subscription("kong-a"), new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true));
        registerInstances("kong-a", "10.0.0.1:8001", 1.0);
        registerInstances("kong-b", "10.0.0.1:8001", 1.0);

        manager.startAll();
        gateways.get("kong-b").failListTargets = true;
        manager.triggerSync("sub-a", null);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            SubscriptionStatus status = manager.status("sub-a").orElseThrow();
            assertThat(status.state()).isEqualTo("error");
            assertThat(status.targets()).hasSize(2);
            assertThat(status.targets().get(0).cluster()).isEqualTo("kong-a");
            assertThat(status.targets().get(0).state()).isEqualTo("synced");
            assertThat(status.targets().get(1).cluster()).isEqualTo("kong-b");
            assertThat(status.targets().get(1).state()).isEqualTo("error");
        });
        // 主集群不受目标 B 故障影响,已同步完成
        assertThat(gateways.get("kong-a").added).hasSize(1);

        // 目标 B 宕机期间错过的变更:权重 100 → 300
        registerInstances("kong-b", "10.0.0.1:8001", 3.0);
        gateways.get("kong-b").failListTargets = false;
        manager.triggerSync("sub-a", null);

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(gateways.get("kong-b").added).hasSize(1);
            assertThat(gateways.get("kong-b").added.get(0).weight()).isEqualTo(300);
            assertThat(manager.status("sub-a").orElseThrow().state()).isEqualTo("synced");
        });
    }

    @Test
    void reloadAppliesRuleChangesAndStopsRetiredEngines() {
        Subscription subscription = subscription("kong-a");
        stubHappyStack(subscription);
        registerInstances("kong-a", "10.0.0.1:8001", 1.0);

        manager.startAll();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(
                        () -> assertThat(manager.status("sub-a").orElseThrow().state())
                                .isEqualTo("synced"));

        TestSource addedSource = new TestSource();
        TestGateway addedGateway = new TestGateway();
        addedSource.instances = List.of(new Instance("10.0.0.2", 8002, 1.0, true, true));
        sources.put("kong-b", addedSource);
        gateways.put("kong-b", addedGateway);
        when(replicationRules.findBySubscription("sub-a"))
                .thenReturn(List.of(new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true)));

        manager.reload("sub-a");

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
            assertThat(addedGateway.added).hasSize(1);
            assertThat(manager.status("sub-a").orElseThrow().targets()).hasSize(2);
        });
        // 旧引擎(无规则时启动的那条)已随 reload 关闭
        assertThat(sources.get("kong-a").closed).isTrue();

        when(replicationRules.findBySubscription("sub-a")).thenReturn(List.of());
        manager.reload("sub-a");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(addedSource.closed).isTrue());
        assertThat(manager.status("sub-a").orElseThrow().targets()).isNull();
    }

    @Test
    void statusesForKongClusterIncludesRuleOnlySubscriptions() {
        stubHappyStack(subscription("kong-a"), new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true));
        Subscription subscription = subscription("kong-a");
        when(subscriptions.findByKongCluster("kong-a")).thenReturn(List.of(subscription));
        when(subscriptions.findByKongCluster("kong-b")).thenReturn(List.of());
        when(replicationRules.findSubscriptionNamesByCluster("kong-b")).thenReturn(List.of("sub-a"));
        when(replicationRules.findSubscriptionNamesByCluster("kong-a")).thenReturn(List.of());

        manager.startAll();

        assertThat(manager.statusesForKongCluster("kong-b")).hasSize(1);
        assertThat(manager.statusesForKongCluster("kong-b").get(0).name()).isEqualTo("sub-a");
        assertThat(manager.statusesForKongCluster("kong-a")).hasSize(1);
        assertThat(manager.statusesForKongCluster("kong-a").get(0).name()).isEqualTo("sub-a");
    }

    @Test
    void disabledRuleDoesNotStartEngineButEnabledRuleShowsInPendingStatus() {
        stubHappyStack(
                subscription("kong-a"),
                new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, false),
                new ReplicationRule("sub-a", "kong-c", TargetOverride.EMPTY, true));

        SubscriptionStatus status = manager.status("sub-a").orElseThrow();
        assertThat(status.targets()).hasSize(1);
        assertThat(status.targets().get(0).cluster()).isEqualTo("kong-c");
        assertThat(status.targets().get(0).state()).isEqualTo("pending");
    }

    @Test
    void engineStoppedFiresOnlyForNonUserShutdown() {
        stubHappyStack(subscription("kong-a"));
        registerInstances("kong-a", "10.0.0.1:8001", 1.0);

        manager.startAll();
        manager.reload("sub-a");
        manager.remove("sub-a");
        assertThat(alerts.of(AlertEventType.ENGINE_STOPPED)).isEmpty();

        manager.startAll();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(
                        () -> assertThat(manager.status("sub-a").orElseThrow().state())
                                .isEqualTo("synced"));
        manager.closeAll();
        assertThat(alerts.of(AlertEventType.ENGINE_STOPPED)).hasSize(1);
        AlertEvent stopped = alerts.of(AlertEventType.ENGINE_STOPPED).get(0);
        assertThat(stopped.subscription()).isEqualTo("sub-a");
        assertThat(stopped.cluster()).isEqualTo("kong-a");
        assertThat(stopped.service()).isNull();
        assertThat(stopped.severity()).isEqualTo("critical");
        assertThat(stopped.data()).containsEntry("reason", "process_shutdown");
    }

    static final class TestSource implements InstanceSource {

        List<Instance> instances = List.of();
        final List<String> watched = new ArrayList<>();
        boolean closed;

        @Override
        public void watch(String service, Consumer<String> changed) {
            watched.add(service);
        }

        @Override
        public List<Instance> listInstances(String service) {
            return instances;
        }

        @Override
        public List<String> listServices() {
            return List.of();
        }

        @Override
        public void unwatch(String service) {
            watched.remove(service);
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    static final class TestGateway implements KongGateway {

        boolean failListTargets;
        final List<Added> added = new ArrayList<>();
        final Map<String, Map<String, Target>> targets = new LinkedHashMap<>();

        record Added(String upstream, String target, int weight) {}

        @Override
        public boolean ensureUpstream(String name, UpstreamConfig config, String subscriptionName, boolean reconcile) {
            return false;
        }

        @Override
        public Map<String, Target> listTargets(String upstream) {
            if (failListTargets) {
                throw new IllegalStateException("kong cluster down");
            }
            return targets.getOrDefault(upstream, Map.of());
        }

        @Override
        public void addTarget(String upstream, String target, int weight, List<String> tags) {
            added.add(new Added(upstream, target, weight));
            targets.computeIfAbsent(upstream, key -> new LinkedHashMap<>())
                    .put(target, new Target("", target, weight, tags));
        }

        @Override
        public void setTargetWeight(String upstream, String targetId, int weight, List<String> tags) {
            // 测试只关心 add 路径
        }

        @Override
        public void removeTarget(String upstream, String targetId) {
            // 测试只关心 add 路径
        }

        @Override
        public Optional<UpstreamInfo> findUpstream(String name) {
            return Optional.empty();
        }

        @Override
        public void addUpstreamTags(String name, List<String> tags) {
            // 测试不关心
        }
    }
}
