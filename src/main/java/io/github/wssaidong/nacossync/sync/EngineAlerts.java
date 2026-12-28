package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.notify.AlertEvent;
import io.github.wssaidong.nacossync.notify.AlertEventType;
import io.github.wssaidong.nacossync.notify.AlertNotifier;
import java.time.Instant;
import java.util.Map;

/**
 * 引擎侧告警装配(issue 29):把既有状态点翻译成 AlertEvent,只入队不阻塞。
 * 阈值沿用既有信号:连续失败 3 次告警 sync_failed,连续 5 轮写入告警 drift_unreconciled。
 */
final class EngineAlerts {

    static final int SYNC_FAILED_THRESHOLD = 3;
    static final int DRIFT_ROUNDS_THRESHOLD = 5;

    private final AlertNotifier notifier;
    private final String subscription;
    private final String cluster;

    EngineAlerts(AlertNotifier notifier, Subscription subscription, KongCluster cluster) {
        this.notifier = notifier;
        this.subscription = subscription.name();
        this.cluster = cluster.name();
    }

    void syncFailed(String service, int attempts, String error) {
        notifier.notify(new AlertEvent(
                AlertEventType.SYNC_FAILED,
                subscription,
                cluster,
                service,
                "订阅 [%s] 服务 [%s] 在 Kong 集群 [%s] 连续 %d 次对账失败: %s"
                        .formatted(subscription, service, cluster, attempts, error),
                Instant.now(),
                Map.of("consecutive_failures", attempts, "error", error)));
    }

    void recovered(String service, int attempts) {
        notifier.notify(new AlertEvent(
                AlertEventType.SYNC_RECOVERED,
                subscription,
                cluster,
                service,
                "订阅 [%s] 服务 [%s] 在 Kong 集群 [%s] 对账已恢复(此前连续 %d 次失败)".formatted(subscription, service, cluster, attempts),
                Instant.now(),
                Map.of("recovered_after_failures", attempts)));
    }

    void kongUnreachable(String service, String error) {
        notifier.notify(new AlertEvent(
                AlertEventType.KONG_UNREACHABLE,
                subscription,
                cluster,
                service,
                "订阅 [%s] 服务 [%s] 调用 Kong 集群 [%s] Admin API 失败: %s".formatted(subscription, service, cluster, error),
                Instant.now(),
                Map.of("error", error)));
    }

    void instancesCleared(String service, String upstream) {
        notifier.notify(new AlertEvent(
                AlertEventType.ALL_INSTANCES_CLEARED,
                subscription,
                cluster,
                service,
                "订阅 [%s] 服务 [%s](upstream [%s])期望实例已全部清空".formatted(subscription, service, upstream),
                Instant.now(),
                Map.of("upstream", upstream)));
    }

    void drainTimeout(String service, String upstream, int drainSec) {
        notifier.notify(new AlertEvent(
                AlertEventType.DRAIN_TIMEOUT,
                subscription,
                cluster,
                service,
                "订阅 [%s] 服务 [%s](upstream [%s])摘流等待超过 drain_sec=%ds,强制删除 targets"
                        .formatted(subscription, service, upstream, drainSec),
                Instant.now(),
                Map.of("upstream", upstream, "drain_sec", drainSec)));
    }

    void driftUnreconciled(String service, String upstream, int rounds) {
        notifier.notify(new AlertEvent(
                AlertEventType.DRIFT_UNRECONCILED,
                subscription,
                cluster,
                service,
                "订阅 [%s] 服务 [%s](upstream [%s])对 Kong 连续 %d 轮写入仍未收敛,疑似外部漂移"
                        .formatted(subscription, service, upstream, rounds),
                Instant.now(),
                Map.of("upstream", upstream, "rounds", rounds)));
    }

    /** 引擎停机(issue 29):引擎线程未捕获异常死亡时由守卫触发,正常关闭不触发。 */
    void engineStopped(Throwable error) {
        notifier.notify(new AlertEvent(
                AlertEventType.ENGINE_STOPPED,
                subscription,
                cluster,
                null,
                "订阅 [%s] 在 Kong 集群 [%s] 的同步引擎因未捕获异常停机: %s".formatted(subscription, cluster, error),
                Instant.now(),
                Map.of("reason", "uncaught_exception", "error", String.valueOf(error))));
    }
}
