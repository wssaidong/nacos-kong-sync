package io.github.wssaidong.nacossync.metrics;

import io.github.wssaidong.nacossync.notify.QueuedAlertNotifier;
import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * 设计第 13 节的指标定义。
 */
@Component
public class SyncMetrics {

    private final MeterRegistry registry;
    private final Map<String, AtomicReference<Double>> lastSuccess = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> serviceStates = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> subscriptionSynced = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> targetCounts = new ConcurrentHashMap<>();

    public SyncMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordReconcile(String subscription, String registryName, String result, long durationNanos) {
        registry.counter(
                        "nks.reconcile.total", "subscription", subscription, "registry", registryName, "result", result)
                .increment();
        Timer.builder("nks.reconcile.duration")
                .tag("subscription", subscription)
                .tag("registry", registryName)
                // 客户端分位近似(0.5/0.95/0.99),明确不开 bucket histogram,避免 series 膨胀(issue 47)
                .publishPercentiles(0.5, 0.95, 0.99)
                .register(registry)
                .record(durationNanos, TimeUnit.NANOSECONDS);
    }

    /** target 增/删/权重调整计数,operation ∈ added|removed|reweighted,按订阅分组可视化(issue 47)。 */
    public void recordTargetChange(String subscription, String operation) {
        registry.counter("nks.targets.changes", "subscription", subscription, "operation", operation)
                .increment();
    }

    /** 告警队列深度 Gauge 与 dropped 计数接入 Micrometer;dropped 是单调值,以 FunctionCounter 适配(issue 47)。 */
    public void bindNotifications(QueuedAlertNotifier notifier) {
        Gauge.builder("nks.notifications.queue.size", notifier, QueuedAlertNotifier::queueSize)
                .register(registry);
        FunctionCounter.builder("nks.notifications.dropped", notifier, QueuedAlertNotifier::droppedCount)
                .register(registry);
    }

    public void recordLastSuccess(String subscription, String registryName, double epochSeconds) {
        String key = subscription + '\u0000' + registryName;
        AtomicReference<Double> value = lastSuccess.computeIfAbsent(key, k -> {
            AtomicReference<Double> ref = new AtomicReference<>(0.0);
            Gauge.builder("nks.last.success.timestamp", ref, AtomicReference::get)
                    .tag("subscription", subscription)
                    .tag("registry", registryName)
                    .register(registry);
            return ref;
        });
        value.set(epochSeconds);
    }

    public void recordSubscriptionSynced(String subscription, boolean synced) {
        subscriptionSynced
                .computeIfAbsent(subscription, key -> {
                    AtomicInteger value = new AtomicInteger(0);
                    Gauge.builder("nks.subscription.synced", value, AtomicInteger::get)
                            .tag("subscription", subscription)
                            .register(registry);
                    return value;
                })
                .set(synced ? 1 : 0);
    }

    public void recordTargets(String subscription, String upstream, String side, int count) {
        String key = subscription + '\u0000' + upstream + '\u0000' + side;
        targetCounts
                .computeIfAbsent(key, k -> {
                    AtomicInteger value = new AtomicInteger(0);
                    Gauge.builder("nks.targets", value, AtomicInteger::get)
                            .tag("subscription", subscription)
                            .tag("upstream", upstream)
                            .tag("side", side)
                            .register(registry);
                    return value;
                })
                .set(count);
    }

    public void recordServiceState(String subscription, String upstream, String state) {
        String prefix = subscription + '\u0000' + upstream + '\u0000';
        for (String known :
                new String[] {"pending", "synced", "empty", "drained", "error", "unconfigured", "disabled"}) {
            AtomicInteger gauge = serviceStates.computeIfAbsent(prefix + known, k -> {
                AtomicInteger value = new AtomicInteger(0);
                Gauge.builder("nks.service.state", value, AtomicInteger::get)
                        .tag("subscription", subscription)
                        .tag("upstream", upstream)
                        .tag("state", known)
                        .register(registry);
                return value;
            });
            gauge.set(known.equals(state) ? 1 : 0);
        }
    }
}
