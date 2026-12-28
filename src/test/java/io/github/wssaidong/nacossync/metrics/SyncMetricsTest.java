package io.github.wssaidong.nacossync.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.notify.AlertEvent;
import io.github.wssaidong.nacossync.notify.AlertEventType;
import io.github.wssaidong.nacossync.notify.NotificationSettings;
import io.github.wssaidong.nacossync.notify.QueuedAlertNotifier;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

/**
 * 指标契约测试(issue 47):reconcile Timer 分位配置、target 变更计数按 operation 分组、
 * 通知队列 Gauge/dropped Counter、Prometheus 渲染名与 Grafana 面板用名零漂移。
 */
class SyncMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final SyncMetrics metrics = new SyncMetrics(registry);

    @Test
    void reconcileTimerCarriesConfiguredPercentilesWithoutBucketHistogram() {
        for (int i = 1; i <= 100; i++) {
            metrics.recordReconcile("sub-a", "reg-a", "success", TimeUnit.MILLISECONDS.toNanos(i));
        }

        Timer timer = registry.get("nks.reconcile.duration")
                .tag("subscription", "sub-a")
                .timer();
        assertThat(timer.percentile(0.5, TimeUnit.MILLISECONDS)).isFinite().isPositive();
        assertThat(timer.percentile(0.95, TimeUnit.MILLISECONDS)).isFinite().isPositive();
        assertThat(timer.percentile(0.99, TimeUnit.MILLISECONDS)).isFinite().isPositive();
        assertThat(timer.takeSnapshot().histogramCounts()).isEmpty();
    }

    @Test
    void targetChangesCounterGroupsByOperation() {
        metrics.recordTargetChange("sub-a", "added");
        metrics.recordTargetChange("sub-a", "added");
        metrics.recordTargetChange("sub-a", "removed");
        metrics.recordTargetChange("sub-b", "reweighted");

        assertThat(counterCount("sub-a", "added")).isEqualTo(2);
        assertThat(counterCount("sub-a", "removed")).isEqualTo(1);
        assertThat(counterCount("sub-b", "reweighted")).isEqualTo(1);
        assertThat(registry.get("nks.targets.changes").meters()).hasSize(3);
    }

    @Test
    void notificationsBindingTracksQueueSizeAndDroppedCount() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        QueuedAlertNotifier notifier = blockedNotifier(release);
        metrics.bindNotifications(notifier);

        // 消费者取走第一个事件并阻塞在投递里,容量 2 的队列再进 4 个,丢最旧 2 个
        notifier.notify(event("svc-1"));
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> notifier.queueSize() == 0);
        notifier.notify(event("svc-2"));
        notifier.notify(event("svc-3"));
        notifier.notify(event("svc-4"));
        notifier.notify(event("svc-5"));

        assertThat(notifier.droppedCount()).isEqualTo(2);
        assertThat(registry.get("nks.notifications.queue.size").gauge().value()).isEqualTo(2);
        assertThat(registry.get("nks.notifications.dropped").functionCounter().count())
                .isEqualTo(2);

        release.countDown();
        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() -> notifier.deliveredCount() == 3);
        notifier.close();
    }

    @Test
    void prometheusScrapeRendersNamesThatDashboardsExpect() {
        PrometheusMeterRegistry prometheus = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        SyncMetrics promMetrics = new SyncMetrics(prometheus);
        QueuedAlertNotifier notifier = idleNotifier();
        promMetrics.bindNotifications(notifier);
        promMetrics.recordReconcile("sub-a", "reg-a", "success", 1_000_000);
        promMetrics.recordTargetChange("sub-a", "added");

        String body = prometheus.scrape();

        assertThat(body).contains("nks_notifications_queue_size");
        assertThat(body).contains("nks_notifications_dropped_total");
        assertThat(body).contains("nks_targets_changes_total");
        assertThat(body).contains("nks_reconcile_duration_seconds{");
        assertThat(body).contains("quantile=\"0.5\"");
        assertThat(body).contains("quantile=\"0.95\"");
        assertThat(body).contains("quantile=\"0.99\"");
        // 明确不启用 bucket histogram:不得出现 _bucket 系列(issue 47 方案取舍)
        assertThat(body).doesNotContain("nks_reconcile_duration_seconds_bucket");
        notifier.close();
    }

    private double counterCount(String subscription, String operation) {
        return registry.get("nks.targets.changes")
                .tag("subscription", subscription)
                .tag("operation", operation)
                .counter()
                .count();
    }

    private AlertEvent event(String service) {
        return new AlertEvent(
                AlertEventType.SYNC_FAILED, "sub-a", "kong-a", service, "message", Instant.now(), Map.of());
    }

    /** 首次投递即阻塞在 sender 里的通知器,消费线程停住以便确定性地制造队列满。 */
    private static QueuedAlertNotifier blockedNotifier(CountDownLatch release) {
        QueuedAlertNotifier.Sender sender = (url, body) -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        return new QueuedAlertNotifier(
                new NotificationSettings(2, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender);
    }

    /** 空 webhook 列表的轻量通知器:什么都不投递,只用于注册 Gauge/Counter。 */
    private static QueuedAlertNotifier idleNotifier() {
        return new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300), subscription -> List.of(), (url, body) -> {});
    }
}
