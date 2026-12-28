package io.github.wssaidong.nacossync.sync;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.TargetTagRule;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.Vport;
import io.github.wssaidong.nacossync.kong.KongAuthException;
import io.github.wssaidong.nacossync.kong.KongCredentialsMissingException;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.registry.NacosCredentialsMissingException;
import io.github.wssaidong.nacossync.registry.NacosRequestException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SyncEngineTest {

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final SyncMetrics metrics = new SyncMetrics(meterRegistry);

    private Subscription subscription(int graceSec) {
        return new Subscription(
                "sub-a",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc")),
                false,
                new UpstreamConfig("round-robin", null, null, null, null, null),
                graceSec,
                true);
    }

    private Registry registry(RegistryTransport transport) {
        return new Registry("reg-a", List.of("127.0.0.1:8848"), "2.x", transport, 10, null, null, "/nacos", 5, false);
    }

    private KongCluster kongCluster(boolean readonly) {
        return new KongCluster("kong-a", "http://127.0.0.1:8001", null, null, 5, false, readonly, "3.9.2");
    }

    private SyncEngine engine(
            Subscription subscription,
            Registry registry,
            KongCluster cluster,
            FakeSource source,
            FakeGateway gateway,
            AtomicLong clock) {
        return new SyncEngine(
                subscription,
                registry,
                cluster,
                Map.of("demo-svc", "nacos.reg-a.public.demo-svc"),
                source,
                gateway,
                metrics,
                clock::get,
                new RecordingAlerts());
    }

    @Test
    void addsTargetsWithConvertedWeightsAndFiltersInstances() {
        FakeSource source = new FakeSource();
        source.instances = List.of(
                new Instance("10.0.0.1", 8001, 2.0, true, true),
                new Instance("10.0.0.1", 8001, 3.0, true, true),
                new Instance("10.0.0.2", 8002, 0.001, true, true),
                new Instance("10.0.0.3", 8003, 0.0, true, true),
                new Instance("10.0.0.4", 8004, 1.0, false, true),
                new Instance("10.0.0.5", 8005, 1.0, true, false),
                new Instance("10.0.0.6", 0, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.ensured).containsExactly("nacos.reg-a.public.demo-svc");
        assertThat(gateway.added)
                .containsExactly(
                        new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.1:8001", 300),
                        new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.2:8002", 1));
        ServiceStatus status = engine.status().services().get(0);
        assertThat(status.state()).isEqualTo("synced");
        assertThat(status.desired()).hasSize(2);
        assertThat(status.actual()).hasSize(2);
        assertThat(status.lastSuccessAt()).isNotNull();
        assertThat(engine.status().state()).isEqualTo("synced");
        assertThat(meterRegistry
                        .get("nks.reconcile.total")
                        .tag("result", "success")
                        .counter()
                        .count())
                .isEqualTo(1.0);
        engine.close();
    }

    @Test
    void addsAndPatchesBeforeRemoving() {
        FakeSource source = new FakeSource();
        source.instances = List.of(
                new Instance("10.0.0.1", 8001, 3.0, true, true), new Instance("10.0.0.2", 8002, 2.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100));
        gateway.targets.put("10.0.0.9:8009", new Target("id-9", "10.0.0.9:8009", 100));
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.patched)
                .containsExactly(new FakeGateway.Patched("nacos.reg-a.public.demo-svc", "id-1", 300));
        assertThat(gateway.added)
                .containsExactly(new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.2:8002", 200));
        assertThat(gateway.removed).containsExactly(new FakeGateway.Removed("nacos.reg-a.public.demo-svc", "id-9"));
        assertThat(gateway.events.indexOf("add")).isLessThan(gateway.events.indexOf("remove"));
        assertThat(engine.status().services().get(0).state()).isEqualTo("synced");
        engine.close();
    }

    @Test
    void resolvesAddConflictByRefreshingAndPatchingOrRetrying() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 2.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.conflictOnce = true;
        gateway.existingOnRefresh.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 50));
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.added).isEmpty();
        assertThat(gateway.patched)
                .containsExactly(new FakeGateway.Patched("nacos.reg-a.public.demo-svc", "id-1", 200));
        assertThat(engine.status().services().get(0).state()).isEqualTo("synced");
        engine.close();
    }

    @Test
    void addConflictWithNoExistingTargetRetriesOnce() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.conflictTimes = 1;
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.addAttempts).isEqualTo(2);
        assertThat(gateway.added).hasSize(1);
        engine.close();
    }

    @Test
    void patchNotFoundRefreshesAndReaddsOrPatches() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 2.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("stale", "10.0.0.1:8001", 100));
        gateway.patchGoneOnce = true;
        gateway.existingOnRefresh.put("10.0.0.1:8001", new Target("fresh", "10.0.0.1:8001", 100));
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.patched)
                .containsExactly(new FakeGateway.Patched("nacos.reg-a.public.demo-svc", "fresh", 200));
        engine.close();
    }

    @Test
    void patchGoneAndStillMissingReadds() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 2.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("stale", "10.0.0.1:8001", 100));
        gateway.patchGoneOnce = true;
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.added)
                .containsExactly(new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.1:8001", 200));
        engine.close();
    }

    @Test
    void emptyGraceZeroDrainsAfterFiveSecondRecheck() {
        FakeSource source = new FakeSource();
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100));
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        SyncEngine engine =
                engine(subscription(0), registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);

        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("empty");
        assertThat(gateway.removed).isEmpty();

        clock.addAndGet(1_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("empty");

        clock.addAndGet(4_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("drained");
        assertThat(gateway.removed).hasSize(1);

        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("drained");
        assertThat(gateway.removed).hasSize(1);
        engine.close();
    }

    @Test
    void positiveGraceWaitsFullDuration() {
        FakeSource source = new FakeSource();
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100));
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        SyncEngine engine =
                engine(subscription(300), registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);

        engine.reconcileNow("demo-svc");
        clock.addAndGet(5_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("empty");
        clock.addAndGet(299_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("empty");
        assertThat(gateway.removed).isEmpty();
        clock.addAndGet(1_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("drained");
        assertThat(gateway.removed).hasSize(1);
        engine.close();
    }

    @Test
    void negativeGraceNeverDrains() {
        FakeSource source = new FakeSource();
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100));
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        SyncEngine engine =
                engine(subscription(-1), registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);

        engine.reconcileNow("demo-svc");
        clock.addAndGet(3_600_000_000_000L);
        engine.reconcileNow("demo-svc");

        assertThat(state(engine)).isEqualTo("empty");
        assertThat(gateway.removed).isEmpty();
        engine.close();
    }

    @Test
    void emptyWithNoTargetsDoesNotDrainAndNonEmptyResetsDrainState() {
        FakeSource source = new FakeSource();
        FakeGateway gateway = new FakeGateway();
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        SyncEngine engine =
                engine(subscription(0), registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);

        engine.reconcileNow("demo-svc");
        ServiceStatus status = engine.status().services().get(0);
        assertThat(status.state()).isEqualTo("empty");
        assertThat(status.reason()).isEqualTo("no_instances");
        assertThat(gateway.removed).isEmpty();

        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100));
        engine.reconcileNow("demo-svc");
        clock.addAndGet(5_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("drained");

        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("synced");
        assertThat(gateway.added).hasSize(1);
        engine.close();
    }

    @Test
    void emptyReasonsDistinguishUnhealthyAndDisabled() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, false, true));
        FakeGateway gateway = new FakeGateway();
        AtomicLong clock = new AtomicLong(1000);
        SyncEngine engine =
                engine(subscription(300), registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);
        engine.reconcileNow("demo-svc");
        assertThat(engine.status().services().get(0).reason()).isEqualTo("all_unhealthy");

        source.instances = List.of(new Instance("10.0.0.1", 8001, 0.0, true, true));
        engine.reconcileNow("demo-svc");
        assertThat(engine.status().services().get(0).reason()).isEqualTo("all_disabled");
        engine.close();
    }

    @Test
    void failuresSetErrorOrUnconfiguredAndRecover() {
        FakeSource source = new FakeSource();
        source.failure = new NacosRequestException("registry down");
        FakeGateway gateway = new FakeGateway();
        AtomicLong clock = new AtomicLong(1000);
        SyncEngine engine =
                engine(subscription(300), registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);

        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("error");
        assertThat(engine.status().services().get(0).error()).contains("registry down");

        source.failure = new NacosCredentialsMissingException("credentials missing");
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("unconfigured");

        source.failure = new KongCredentialsMissingException("Kong secret missing");
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("unconfigured");

        source.failure = new KongAuthException("401");
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("error");

        source.failure = null;
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("synced");
        engine.close();
    }

    @Test
    void gatewayFailuresSetErrorAndRecover() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.ensureFailure = new NacosRequestException("kong down");
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("error");
        engine.close();
    }

    @Test
    void readonlyComputesPlannedWritesWithoutTouchingUpstream() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(true),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        ServiceStatus status = engine.status().services().get(0);
        assertThat(status.state()).isEqualTo("pending");
        assertThat(status.reason()).isEqualTo("readonly");
        assertThat(status.pendingWrites()).isEqualTo(1);
        assertThat(gateway.ensured).isEmpty();
        assertThat(gateway.added).isEmpty();

        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100));
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("synced");
        assertThat(engine.status().services().get(0).pendingWrites()).isZero();
        engine.close();
    }

    @Test
    void targetTagsPatchWhenConfigured() {
        Subscription subscription = new Subscription(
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
                new SyncPolicy(null, null, null, new TargetTagRule(Map.of("ver", "v:"), List.of()), null, null));
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true, null, Map.of("ver", "1.2")));
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100, List.of("legacy")));
        SyncEngine engine = engine(
                subscription,
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.patched)
                .containsExactly(new FakeGateway.Patched("nacos.reg-a.public.demo-svc", "id-1", 100));
        assertThat(gateway.patchedTags.get("id-1")).containsExactly("v:1.2");
        engine.close();
    }

    @Test
    void foreignTagsDoNotTriggerPatchWhenRuleNotConfigured() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 100, List.of("legacy")));
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(gateway.patched).isEmpty();
        assertThat(state(engine)).isEqualTo("synced");
        engine.close();
    }

    @Test
    void upstreamConfigDriftIsReportedInStatus() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.nextDrift = true;
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));

        engine.reconcileNow("demo-svc");

        assertThat(engine.status().services().get(0).upstreamDriftAt()).isNotNull();
        engine.close();
    }

    @Test
    void gracefulDrainZeroesFirstThenDeletesAfterDrainSec() {
        Subscription subscription = new Subscription(
                "sub-a",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc")),
                false,
                UpstreamConfig.EMPTY,
                0,
                true,
                false,
                new SyncPolicy(null, null, null, null, 30, null));
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        AtomicLong clock = new AtomicLong(1000);
        SyncEngine engine =
                engine(subscription, registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);

        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("synced");

        source.instances = List.of();
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("empty");

        clock.addAndGet(6_000_000_000L);
        engine.reconcileNow("demo-svc");

        assertThat(gateway.removed).isEmpty();
        assertThat(gateway.patched)
                .containsExactly(new FakeGateway.Patched("nacos.reg-a.public.demo-svc", "generated-1", 0));
        assertThat(state(engine)).isEqualTo("draining");

        clock.addAndGet(31_000_000_000L);
        engine.reconcileNow("demo-svc");

        assertThat(gateway.removed).hasSize(1);
        assertThat(state(engine)).isEqualTo("drained");
        engine.close();
    }

    @Test
    void drainIsCanceledWhenInstancesReturn() {
        Subscription subscription = new Subscription(
                "sub-a",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc")),
                false,
                UpstreamConfig.EMPTY,
                0,
                true,
                false,
                new SyncPolicy(null, null, null, null, 60, null));
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        AtomicLong clock = new AtomicLong(1000);
        SyncEngine engine =
                engine(subscription, registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock);

        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("synced");

        source.instances = List.of();
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("empty");

        clock.addAndGet(6_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(state(engine)).isEqualTo("draining");

        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        engine.reconcileNow("demo-svc");

        assertThat(state(engine)).isEqualTo("synced");
        assertThat(gateway.added).hasSize(1);
        assertThat(gateway.removed).isEmpty();
        engine.close();
    }

    @Test
    void pollEngineStartsWithInitialReconcileAndWatchIsSkipped() throws Exception {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));
        try {
            engine.start(0);
            long deadline = System.currentTimeMillis() + 3_000;
            while (source.listCalls == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertThat(source.listCalls).isGreaterThan(0);
            assertThat(source.watched).isEmpty();
            assertThat(engine.status().state()).isEqualTo("synced");
        } finally {
            engine.close();
            engine.close();
        }
    }

    @Test
    void pushEngineWatchesServicesAndManualTriggersReconcile() throws Exception {
        FakeSource source = new FakeSource();
        FakeGateway gateway = new FakeGateway();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.PUSH),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));
        try {
            engine.start(0);
            assertThat(source.watched).containsExactly("demo-svc");
            engine.trigger("demo-svc", 0);
            engine.trigger("unknown", 0);
            long deadline = System.currentTimeMillis() + 3_000;
            while (source.listCalls == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertThat(source.listCalls).isGreaterThan(0);
            source.triggerCallback("demo-svc");
            engine.triggerAll(0);
            engine.reconcileNow("unknown");
            assertThat(engine.status().state()).isEqualTo("empty");
        } finally {
            engine.close();
        }
    }

    @Test
    void vportOverridesKongTargetPort() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        Registry registry = new Registry(
                "reg-a",
                List.of("127.0.0.1:8848"),
                "2.x",
                RegistryTransport.POLL,
                10,
                null,
                null,
                "/nacos",
                5,
                false,
                new Vport(0, Map.of("demo-svc", 9090)));
        SyncEngine engine = new SyncEngine(
                subscription(300),
                registry,
                kongCluster(false),
                Map.of("demo-svc", "nacos.reg-a.public.demo-svc"),
                source,
                gateway,
                metrics,
                new AtomicLong(1000)::get,
                new RecordingAlerts());
        engine.reconcileNow("demo-svc");
        assertThat(gateway.added)
                .containsExactly(new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.1:9090", 100));
        engine.close();
    }

    @Test
    void mcpBridgeRegistrationResourceIsFiltered() {
        FakeSource source = new FakeSource();
        Instance resource = new Instance("10.0.0.1", 8001, 1.0, true, true, Map.of("register-resource", "mcp-bridge"));
        source.instances = List.of(resource);
        FakeGateway gateway = new FakeGateway();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000));
        engine.reconcileNow("demo-svc");
        assertThat(engine.status().services().get(0).state()).isEqualTo("empty");
        assertThat(engine.status().services().get(0).reason()).isEqualTo("all_filtered");
        assertThat(gateway.ensured).isEmpty();
        assertThat(gateway.added).isEmpty();

        source.instances = List.of(resource, new Instance("10.0.0.2", 8002, 1.0, true, true));
        engine.reconcileNow("demo-svc");
        assertThat(gateway.added)
                .containsExactly(new FakeGateway.Added("nacos.reg-a.public.demo-svc", "10.0.0.2:8002", 100));
        engine.close();
    }

    @Test
    void wildcardDiscoversFiltersDrainsAndRehandlesServices() throws Exception {
        FakeSource source = new FakeSource();
        source.services = new ArrayList<>(List.of("svc-a", "consumers:ignored", "svc-b"));
        source.instancesByService.put("svc-a", List.of(new Instance("10.0.0.1", 8001, 1.0, true, true)));
        source.instancesByService.put("svc-b", List.of(new Instance("10.0.0.2", 8002, 1.0, true, true)));
        FakeGateway gateway = new FakeGateway();
        gateway.isolatedTargets = true;
        AtomicLong clock = new AtomicLong(1000);
        SyncEngine engine = wildcardEngine(source, gateway, clock);
        try {
            engine.start(0);
            awaitCondition(() -> engine.knownServices().equals(List.of("svc-a", "svc-b"))
                    && "synced".equals(engine.status().state()));
            assertThat(gateway.ensured).contains("nacos.reg-a.public.svc-a", "nacos.reg-a.public.svc-b");
            source.services = new ArrayList<>(List.of("svc-a"));
            source.instancesByService.remove("svc-b");
            engine.discoverNow();
            drainAndRemove(engine, gateway, clock);
            assertThat(engine.knownServices()).containsExactly("svc-a");
            assertThat(gateway.removed).anyMatch(item -> item.upstream().equals("nacos.reg-a.public.svc-b"));

            source.services = new ArrayList<>(List.of("svc-a", "svc-b"));
            source.instancesByService.put("svc-b", List.of(new Instance("10.0.0.2", 8002, 1.0, true, true)));
            engine.discoverNow();
            awaitCondition(() -> engine.knownServices().contains("svc-b")
                    && "synced".equals(engine.status().state()));
        } finally {
            engine.close();
        }
    }

    private static String state(SyncEngine engine) {
        return engine.status().services().get(0).state();
    }

    private SyncEngine wildcardEngine(FakeSource source, FakeGateway gateway, AtomicLong clock) {
        Subscription wildcard = new Subscription(
                "sub-wild",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(),
                false,
                UpstreamConfig.EMPTY,
                0,
                true,
                true);
        Registry registry = new Registry(
                "reg-a", List.of("127.0.0.1:8848"), "2.x", RegistryTransport.POLL, 1, null, null, "/nacos", 5, false);
        return new SyncEngine(
                wildcard,
                registry,
                kongCluster(false),
                Map.of(),
                source,
                gateway,
                metrics,
                clock::get,
                new RecordingAlerts());
    }

    private void drainAndRemove(SyncEngine engine, FakeGateway gateway, AtomicLong clock) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while ((engine.knownServices().contains("svc-b") || gateway.removed.isEmpty())
                && System.nanoTime() < deadline) {
            clock.addAndGet(6_000_000_000L);
            engine.reconcileNow("svc-b");
            engine.discoverNow();
            Thread.sleep(20);
        }
    }

    private static void awaitCondition(Check condition) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!condition.ok() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(condition.ok()).isTrue();
    }

    @FunctionalInterface
    private interface Check {
        boolean ok() throws Exception;
    }
}
