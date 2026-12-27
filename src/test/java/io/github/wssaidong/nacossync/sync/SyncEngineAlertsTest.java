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
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.kong.KongRequestException;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.notify.AlertEvent;
import io.github.wssaidong.nacossync.notify.AlertEventType;
import io.github.wssaidong.nacossync.registry.NacosRequestException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * 引擎侧六类触发器(issue 29):sync_failed/sync_recovered、kong_unreachable、
 * all_instances_cleared、drain_timeout、drift_unreconciled 与 payload 字段完整性。
 */
class SyncEngineAlertsTest {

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
            AtomicLong clock,
            RecordingAlerts alerts) {
        return new SyncEngine(
                subscription,
                registry,
                cluster,
                Map.of("demo-svc", "nacos.reg-a.public.demo-svc"),
                source,
                gateway,
                metrics,
                clock::get,
                alerts);
    }

    @Test
    void syncFailedFiresAtThirdConsecutiveFailureAndRecovers() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        RecordingAlerts alerts = new RecordingAlerts();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000),
                alerts);

        source.failure = new NacosRequestException("nacos down");
        engine.reconcileNow("demo-svc");
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.SYNC_FAILED)).isEmpty();

        engine.reconcileNow("demo-svc");
        List<AlertEvent> failed = alerts.of(AlertEventType.SYNC_FAILED);
        assertThat(failed).hasSize(1);
        AlertEvent first = failed.get(0);
        assertThat(first.subscription()).isEqualTo("sub-a");
        assertThat(first.cluster()).isEqualTo("kong-a");
        assertThat(first.service()).isEqualTo("demo-svc");
        assertThat(first.severity()).isEqualTo("warning");
        assertThat(first.message()).contains("连续 3 次").contains("nacos down");
        assertThat(first.occurredAt()).isNotNull();
        assertThat(first.data()).containsEntry("consecutive_failures", 3).containsEntry("error", "nacos down");

        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.SYNC_FAILED)).hasSize(2);

        source.failure = null;
        engine.reconcileNow("demo-svc");
        List<AlertEvent> recovered = alerts.of(AlertEventType.SYNC_RECOVERED);
        assertThat(recovered).hasSize(1);
        assertThat(recovered.get(0).severity()).isEqualTo("info");
        assertThat(recovered.get(0).data()).containsEntry("recovered_after_failures", 4);
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.SYNC_RECOVERED)).hasSize(1);
        engine.close();
    }

    @Test
    void kongUnreachableFiresImmediatelyForKongSideErrorsOnly() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.ensureFailure = new KongRequestException("connection refused");
        RecordingAlerts alerts = new RecordingAlerts();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000),
                alerts);

        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.KONG_UNREACHABLE)).hasSize(1);
        assertThat(alerts.of(AlertEventType.KONG_UNREACHABLE).get(0).severity()).isEqualTo("critical");
        assertThat(alerts.of(AlertEventType.KONG_UNREACHABLE).get(0).data())
                .containsEntry("error", "connection refused");
        assertThat(alerts.of(AlertEventType.SYNC_FAILED)).isEmpty();

        gateway.ensureFailure = null;
        source.failure = new NacosRequestException("nacos down");
        alerts.events.clear();
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.KONG_UNREACHABLE)).isEmpty();
        assertThat(alerts.of(AlertEventType.SYNC_FAILED)).isEmpty();
        engine.close();
    }

    @Test
    void instancesClearedFiresOncePerEpisodeAndNotAtStartupEmpty() {
        FakeSource source = new FakeSource();
        source.instances = List.of();
        FakeGateway gateway = new FakeGateway();
        RecordingAlerts alerts = new RecordingAlerts();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000),
                alerts);

        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.ALL_INSTANCES_CLEARED)).isEmpty();

        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        engine.reconcileNow("demo-svc");
        source.instances = List.of();
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.ALL_INSTANCES_CLEARED)).hasSize(1);
        AlertEvent cleared = alerts.of(AlertEventType.ALL_INSTANCES_CLEARED).get(0);
        assertThat(cleared.service()).isEqualTo("demo-svc");
        assertThat(cleared.data()).containsEntry("upstream", "nacos.reg-a.public.demo-svc");

        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.ALL_INSTANCES_CLEARED)).hasSize(1);

        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        engine.reconcileNow("demo-svc");
        source.instances = List.of();
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.ALL_INSTANCES_CLEARED)).hasSize(2);
        engine.close();
    }

    @Test
    void drainTimeoutFiresWhenDrainWindowExpires() {
        Subscription subscription = new Subscription(
                "sub-a",
                "kong-a",
                "reg-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc")),
                false,
                new UpstreamConfig("round-robin", null, null, null, null, null),
                0,
                true,
                false,
                new SyncPolicy(null, null, null, null, 10, null));
        FakeSource source = new FakeSource();
        source.instances = List.of();
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.9:8009", new Target("id-9", "10.0.0.9:8009", 100));
        RecordingAlerts alerts = new RecordingAlerts();
        AtomicLong clock = new AtomicLong(1_000_000_000L);
        SyncEngine engine = engine(
                subscription, registry(RegistryTransport.POLL), kongCluster(false), source, gateway, clock, alerts);

        engine.reconcileNow("demo-svc");
        clock.addAndGet(6_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(engine.status().services().get(0).state()).isEqualTo("draining");
        assertThat(alerts.of(AlertEventType.DRAIN_TIMEOUT)).isEmpty();

        clock.addAndGet(11_000_000_000L);
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.DRAIN_TIMEOUT)).hasSize(1);
        AlertEvent timeout = alerts.of(AlertEventType.DRAIN_TIMEOUT).get(0);
        assertThat(timeout.data()).containsEntry("drain_sec", 10);
        assertThat(gateway.removed).extracting(FakeGateway.Removed::targetId).containsExactly("id-9");
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.DRAIN_TIMEOUT)).hasSize(1);
        engine.close();
    }

    @Test
    void driftUnreconciledFiresAtFiveConsecutiveWriteRounds() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 50));
        RecordingAlerts alerts = new RecordingAlerts();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000),
                alerts);

        for (int round = 0; round < 5; round++) {
            gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 50 + round));
            engine.reconcileNow("demo-svc");
        }
        assertThat(alerts.of(AlertEventType.DRIFT_UNRECONCILED)).hasSize(1);
        AlertEvent drift = alerts.of(AlertEventType.DRIFT_UNRECONCILED).get(0);
        assertThat(drift.data()).containsEntry("rounds", 5).containsEntry("upstream", "nacos.reg-a.public.demo-svc");

        gateway.targets.put("10.0.0.1:8001", new Target("id-1", "10.0.0.1:8001", 70));
        engine.reconcileNow("demo-svc");
        assertThat(alerts.of(AlertEventType.DRIFT_UNRECONCILED)).hasSize(1);
        engine.close();
    }

    @Test
    void engineStoppedFiresWhenEngineThreadDiesUncaught() throws Exception {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        source.fatalFailure = new AssertionError("kong exploded");
        FakeGateway gateway = new FakeGateway();
        RecordingAlerts alerts = new RecordingAlerts();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000),
                alerts);

        engine.start(0);
        for (int i = 0; i < 100 && alerts.of(AlertEventType.ENGINE_STOPPED).isEmpty(); i++) {
            Thread.sleep(100);
        }
        assertThat(alerts.of(AlertEventType.ENGINE_STOPPED)).hasSize(1);
        AlertEvent stopped = alerts.of(AlertEventType.ENGINE_STOPPED).get(0);
        assertThat(stopped.subscription()).isEqualTo("sub-a");
        assertThat(stopped.cluster()).isEqualTo("kong-a");
        assertThat(stopped.service()).isNull();
        assertThat(stopped.severity()).isEqualTo("critical");
        assertThat(stopped.data()).containsEntry("reason", "uncaught_exception");
        assertThat(stopped.data().get("error").toString()).contains("kong exploded");
        engine.close();
        assertThat(alerts.of(AlertEventType.ENGINE_STOPPED)).hasSize(1);
    }

    @Test
    void normalCloseDoesNotFireEngineStopped() {
        FakeSource source = new FakeSource();
        source.instances = List.of(new Instance("10.0.0.1", 8001, 1.0, true, true));
        FakeGateway gateway = new FakeGateway();
        RecordingAlerts alerts = new RecordingAlerts();
        SyncEngine engine = engine(
                subscription(300),
                registry(RegistryTransport.POLL),
                kongCluster(false),
                source,
                gateway,
                new AtomicLong(1000),
                alerts);

        engine.reconcileNow("demo-svc");
        assertThat(engine.status().services().get(0).state()).isEqualTo("synced");
        engine.start(0);
        engine.close();
        assertThat(alerts.of(AlertEventType.ENGINE_STOPPED)).isEmpty();
    }
}
