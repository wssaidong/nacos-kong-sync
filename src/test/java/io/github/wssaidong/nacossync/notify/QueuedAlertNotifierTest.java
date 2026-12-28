package io.github.wssaidong.nacossync.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.json.JsonCodec;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * 有界队列、静默窗口去重、退避重试与订阅级优先(issue 29 AC)。
 */
class QueuedAlertNotifierTest {

    private static final long SECOND_NANOS = 1_000_000_000L;
    private static final long WINDOW_NANOS = 300 * SECOND_NANOS;

    private AlertEvent event(AlertEventType type, String service) {
        return new AlertEvent(type, "sub-a", "kong-a", service, "message", Instant.now(), Map.of("k", "v"));
    }

    private static final class RecordingSender implements QueuedAlertNotifier.Sender {

        final List<String> bodies = new CopyOnWriteArrayList<>();
        final List<String> urls = new CopyOnWriteArrayList<>();
        final AtomicInteger attempts = new AtomicInteger();
        Consumer<QueuedAlertNotifier.Sender> onFirstSend;
        int failTimes;

        @Override
        public void send(String url, String body) throws Exception {
            attempts.incrementAndGet();
            if (failTimes > 0) {
                failTimes--;
                throw new IllegalStateException("endpoint down");
            }
            if (onFirstSend != null && attempts.get() == 1) {
                onFirstSend.accept(this);
            }
            urls.add(url);
            bodies.add(body);
        }
    }

    @Test
    void deliversToAllWebhooksMatchingSubscribedEvents() {
        RecordingSender sender = new RecordingSender();
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300),
                subscription -> List.of(
                        new WebhookEndpoint("http://hook-a.example", "generic", null),
                        new WebhookEndpoint("http://hook-b.example", "dingtalk", List.of("sync_failed")),
                        new WebhookEndpoint("http://hook-c.example", "generic", List.of("drain_timeout"))),
                sender,
                new AtomicLong(System.nanoTime())::get,
                ms -> {});

        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertThat(sender.urls).containsExactly("http://hook-a.example", "http://hook-b.example");
            JsonNode generic = JsonCodec.MAPPER.readTree(sender.bodies.get(0));
            assertThat(generic.get("event").asText()).isEqualTo("sync_failed");
            JsonNode dingtalk = JsonCodec.MAPPER.readTree(sender.bodies.get(1));
            assertThat(dingtalk.get("msgtype").asText()).isEqualTo("markdown");
            assertThat(notifier.deliveredCount()).isEqualTo(2);
        });
        notifier.close();
    }

    @Test
    void subscriptionLevelWebhooksWinOverGlobalDefaults() {
        assertThat(NotificationTargets.resolve(null, List.of(new WebhookEndpoint("http://global.example", null, null))))
                .hasSize(1);
        assertThat(NotificationTargets.resolve(
                        List.of(), List.of(new WebhookEndpoint("http://global.example", null, null))))
                .hasSize(1);
        assertThat(NotificationTargets.resolve(
                        List.of(new WebhookEndpoint("http://sub.example", null, null)), List.of()))
                .extracting(WebhookEndpoint::url)
                .containsExactly("http://sub.example");
    }

    @Test
    void silentWindowSuppressesRepeatEventForSameKey() {
        RecordingSender sender = new RecordingSender();
        AtomicLong clock = new AtomicLong(0);
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender,
                clock::get,
                ms -> {});

        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.deliveredCount() == 1);

        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.suppressedCount() == 1);
        assertThat(sender.attempts.get()).isEqualTo(1);

        // 不同服务是不同去重键,不受同一窗口抑制
        notifier.notify(event(AlertEventType.SYNC_FAILED, "other-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.deliveredCount() == 2);

        // 静默窗口过期后同键再次放行
        clock.addAndGet(WINDOW_NANOS + SECOND_NANOS);
        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.deliveredCount() == 3);
        notifier.close();
    }

    @Test
    void deliveryRetriesThreeTimesThenGivesUp() {
        RecordingSender sender = new RecordingSender();
        sender.failTimes = 3;
        AtomicLong clock = new AtomicLong(0);
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender,
                clock::get,
                ms -> {});

        notifier.notify(event(AlertEventType.KONG_UNREACHABLE, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.failedCount() == 1);
        assertThat(sender.attempts.get()).isEqualTo(3);
        assertThat(notifier.deliveredCount()).isEqualTo(0);
        // 失败后静默窗口内不重发同一事件
        assertThat(notifier.suppressedCount()).isEqualTo(0);
        notifier.close();
    }

    @Test
    void deliverySucceedsOnLaterAttempt() {
        RecordingSender sender = new RecordingSender();
        sender.failTimes = 2;
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender,
                new AtomicLong(System.nanoTime())::get,
                ms -> {});

        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.deliveredCount() == 1);
        assertThat(sender.attempts.get()).isEqualTo(3);
        assertThat(sender.bodies).hasSize(1);
        notifier.close();
    }

    @Test
    void queueDropsOldestEventsWhenBoundedCapacityIsExceeded() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        RecordingSender sender = new RecordingSender();
        sender.onFirstSend = ignored -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(2, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender,
                new AtomicLong(System.nanoTime())::get,
                ms -> {});

        AlertEvent first = event(AlertEventType.SYNC_FAILED, "svc-1");
        notifier.notify(first);
        // 等待消费者取走 first 并阻塞在投递里,后续事件按容量 2 进队
        await().atMost(Duration.ofSeconds(5)).until(() -> sender.attempts.get() == 1);

        AlertEvent second = event(AlertEventType.SYNC_FAILED, "svc-2");
        AlertEvent third = event(AlertEventType.DRAIN_TIMEOUT, "svc-2");
        AlertEvent fourth = event(AlertEventType.KONG_UNREACHABLE, "svc-3");
        AlertEvent fifth = event(AlertEventType.KONG_UNREACHABLE, "svc-4");
        notifier.notify(second);
        notifier.notify(third);
        notifier.notify(fourth);
        notifier.notify(fifth);
        assertThat(notifier.droppedCount()).isEqualTo(2);

        release.countDown();
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(sender.urls).hasSize(3));
        assertThat(notifier.deliveredCount()).isEqualTo(3);
        assertThat(notifier.droppedCount()).isEqualTo(2);
        List<JsonNode> delivered = sender.bodies.stream()
                .map(body -> JsonCodec.MAPPER.readTree(body))
                .toList();
        assertThat(delivered.get(1).get("service").asText()).isEqualTo("svc-3");
        assertThat(delivered.get(2).get("service").asText()).isEqualTo("svc-4");
        notifier.close();
    }

    @Test
    void notifyNeverBlocksWhenEndpointHangs() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        RecordingSender sender = new RecordingSender();
        sender.onFirstSend = ignored -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender,
                new AtomicLong(System.nanoTime())::get,
                ms -> {});
        await().atMost(Duration.ofSeconds(5)).until(() -> sender.attempts.get() == 0);

        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> sender.attempts.get() == 1);
        // sender 仍阻塞在第一次投递,notify 已立即返回(此处走到即证明未阻塞)
        assertThat(release.getCount()).isEqualTo(1);
        release.countDown();
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.deliveredCount() == 1);
        notifier.close();
    }

    @Test
    void eventWithNoMatchingWebhookIsDroppedWithoutDedupMark() {
        RecordingSender sender = new RecordingSender();
        List<WebhookEndpoint> configured = new CopyOnWriteArrayList<>();
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300),
                subscription -> configured,
                sender,
                new AtomicLong(System.nanoTime())::get,
                ms -> {});

        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> sender.attempts.get() == 0);
        assertThat(notifier.deliveredCount()).isEqualTo(0);

        configured.add(new WebhookEndpoint("http://hook.example", "generic", null));
        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.deliveredCount() == 1);
        notifier.close();
    }

    @Test
    void closeDropsPendingEventsAndStopsAccepting() {
        RecordingSender sender = new RecordingSender();
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(16, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender,
                new AtomicLong(System.nanoTime())::get,
                ms -> {});
        await().atMost(Duration.ofSeconds(5)).until(() -> sender.attempts.get() == 0);
        notifier.close();
        notifier.notify(event(AlertEventType.SYNC_FAILED, "demo-svc"));
        assertThat(notifier.deliveredCount()).isEqualTo(0);
    }

    @Test
    void queueSizeAndDroppedExposeToMicrometer() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        RecordingSender sender = new RecordingSender();
        sender.onFirstSend = ignored -> {
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        QueuedAlertNotifier notifier = new QueuedAlertNotifier(
                new NotificationSettings(2, 1, 300),
                subscription -> List.of(new WebhookEndpoint("http://hook.example", "generic", null)),
                sender,
                new AtomicLong(System.nanoTime())::get,
                ms -> {});
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new SyncMetrics(registry).bindNotifications(notifier);

        notifier.notify(event(AlertEventType.SYNC_FAILED, "svc-1"));
        await().atMost(Duration.ofSeconds(5)).until(() -> notifier.queueSize() == 0);
        notifier.notify(event(AlertEventType.SYNC_FAILED, "svc-2"));
        notifier.notify(event(AlertEventType.SYNC_FAILED, "svc-3"));
        notifier.notify(event(AlertEventType.KONG_UNREACHABLE, "svc-4"));
        notifier.notify(event(AlertEventType.KONG_UNREACHABLE, "svc-5"));

        assertThat(notifier.droppedCount()).isEqualTo(2);
        assertThat(registry.get("nks.notifications.queue.size").gauge().value()).isEqualTo(2);
        assertThat(registry.get("nks.notifications.dropped").functionCounter().count())
                .isEqualTo(2);

        release.countDown();
        await().atMost(Duration.ofSeconds(5))
                .untilAsserted(() -> assertThat(sender.urls).hasSize(3));
        assertThat(registry.get("nks.notifications.dropped").functionCounter().count())
                .isEqualTo(notifier.droppedCount());
        notifier.close();
    }
}
