package io.github.wssaidong.nacossync.notify;

import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 内存有界队列 + 单线程消费的告警通知器(issue 29 ADR):notify 只入队不阻塞;
 * 失败按 1s/5s/25s 指数退避重试 3 次,仍失败记日志+计数;事件按 (event, subscription[,
 * service]) 在静默窗口内去重;队列满丢最旧并计数。通知是尽力而为,绝不反压同步。
 */
public final class QueuedAlertNotifier implements AlertNotifier, AutoCloseable {

    /** webhook 出站通道,失败以异常表达,由通知器统一重试。 */
    public interface Sender {

        void send(String url, String body) throws Exception;
    }

    /** 按订阅名解析当前生效的 webhook 列表(订阅级优先,否则全局默认)。 */
    public interface WebhookResolver {

        List<WebhookEndpoint> webhooksFor(String subscription);
    }

    static final long[] BACKOFF_MS = {1_000, 5_000, 25_000};
    static final int MAX_ATTEMPTS = 3;
    private static final Logger LOGGER = LoggerFactory.getLogger(QueuedAlertNotifier.class);
    private static final int POLL_MS = 200;

    private final BlockingQueue<AlertEvent> queue;
    private final WebhookResolver resolver;
    private final Sender sender;
    private final long silentWindowNanos;
    private final LongSupplier nanoClock;
    private final LongConsumer sleeper;
    private final Thread worker;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<String, Long> lastDispatchNanos = new ConcurrentHashMap<>();
    private final AtomicLong delivered = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong suppressed = new AtomicLong();

    public QueuedAlertNotifier(NotificationSettings settings, WebhookResolver resolver, Sender sender) {
        this(settings, resolver, sender, System::nanoTime, QueuedAlertNotifier::sleepMs);
    }

    QueuedAlertNotifier(
            NotificationSettings settings,
            WebhookResolver resolver,
            Sender sender,
            LongSupplier nanoClock,
            LongConsumer sleeper) {
        this.queue = new ArrayBlockingQueue<>(settings.queueCapacity());
        this.resolver = resolver;
        this.sender = sender;
        this.silentWindowNanos = TimeUnit.SECONDS.toNanos(settings.silentWindowSec());
        this.nanoClock = nanoClock;
        this.sleeper = sleeper;
        this.worker = new Thread(this::consumeLoop, "nks-notify");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    @Override
    public void notify(AlertEvent event) {
        if (closed.get()) {
            return;
        }
        if (!queue.offer(event)) {
            queue.poll();
            dropped.incrementAndGet();
            queue.offer(event);
        }
    }

    public long deliveredCount() {
        return delivered.get();
    }

    public long failedCount() {
        return failed.get();
    }

    public long droppedCount() {
        return dropped.get();
    }

    /** 当前队列深度,供 Micrometer Gauge 采样(issue 47)。 */
    public int queueSize() {
        return queue.size();
    }

    public long suppressedCount() {
        return suppressed.get();
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        worker.interrupt();
        AlertEvent remaining;
        while ((remaining = queue.poll()) != null) {
            deliver(remaining);
        }
        LOGGER.info(
                "alert notifier closed: delivered={} failed={} dropped={} suppressed={}",
                delivered.get(),
                failed.get(),
                dropped.get(),
                suppressed.get());
    }

    @SuppressWarnings("IllegalCatch")
    private void consumeLoop() {
        while (!closed.get()) {
            try {
                AlertEvent event = queue.poll(POLL_MS, TimeUnit.MILLISECONDS);
                if (event != null) {
                    deliver(event);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (RuntimeException e) {
                LOGGER.warn("deliver alert event failed: {}", e.getMessage());
            }
        }
    }

    void deliver(AlertEvent event) {
        List<WebhookEndpoint> endpoints = resolver.webhooksFor(event.subscription()).stream()
                .filter(endpoint -> endpoint.subscribes(event.type()))
                .toList();
        if (endpoints.isEmpty()) {
            return;
        }
        String key = event.dedupKey();
        long now = nanoClock.getAsLong();
        Long last = lastDispatchNanos.get(key);
        if (last != null && now - last < silentWindowNanos) {
            suppressed.incrementAndGet();
            return;
        }
        lastDispatchNanos.put(key, now);
        for (WebhookEndpoint endpoint : endpoints) {
            deliverToOne(endpoint, event);
        }
    }

    @SuppressWarnings("IllegalCatch")
    private void deliverToOne(WebhookEndpoint endpoint, AlertEvent event) {
        String body = WebhookBodies.build(endpoint, event);
        Exception last = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            if (closed.get() || Thread.currentThread().isInterrupted()) {
                return;
            }
            try {
                sender.send(endpoint.url(), body);
                delivered.incrementAndGet();
                return;
            } catch (Exception e) {
                last = e;
                if (attempt < MAX_ATTEMPTS) {
                    sleeper.accept(BACKOFF_MS[attempt - 1]);
                }
            }
        }
        failed.incrementAndGet();
        LOGGER.warn(
                "webhook [{}] delivery of event [{}] failed after {} attempts: {}",
                endpoint.url(),
                event.type().code(),
                MAX_ATTEMPTS,
                last == null ? "unknown" : last.getMessage());
    }

    private static void sleepMs(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
