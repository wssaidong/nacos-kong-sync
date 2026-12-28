package io.github.wssaidong.nacossync.sync;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.kong.KongAuthException;
import io.github.wssaidong.nacossync.kong.KongConflictException;
import io.github.wssaidong.nacossync.kong.KongCredentialsMissingException;
import io.github.wssaidong.nacossync.kong.KongException;
import io.github.wssaidong.nacossync.kong.KongNotFoundException;
import io.github.wssaidong.nacossync.metrics.SyncMetrics;
import io.github.wssaidong.nacossync.naming.UpstreamNaming;
import io.github.wssaidong.nacossync.notify.AlertNotifier;
import io.github.wssaidong.nacossync.registry.NacosCredentialsMissingException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 一条订阅一个同步器(设计第 8 节)。按服务串行对账:拉期望、拉实际、先加后减,
 * 空结果先 5 秒复查再按 empty_grace_sec 摘除,失败按 1s/2s/4s.../30s 退避。
 */
public class SyncEngine implements AutoCloseable {

    public static final long DEBOUNCE_MS = 500;
    public static final long PERIODIC_RECONCILE_MS = 30_000;
    static final long EMPTY_RECHECK_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final Logger LOGGER = LoggerFactory.getLogger(SyncEngine.class);

    private final Subscription subscription;
    private final Registry registry;
    private final KongCluster cluster;
    private final Map<String, String> upstreams;
    private final InstanceSource source;
    private final KongGateway gateway;
    private final SyncMetrics metrics;
    private final LongSupplier nanoClock;
    private final EngineAlerts alerts;
    private final EngineGuard guard;
    private final ScheduledExecutorService scheduler;
    private final ExecutorService workers;
    private final Map<String, ServiceRuntime> runtimes = new ConcurrentHashMap<>();
    private final Set<String> discoveredServices = ConcurrentHashMap.newKeySet();
    private final Set<String> retiredServices = ConcurrentHashMap.newKeySet();
    private final Map<String, ScheduledFuture<?>> pending = new ConcurrentHashMap<>();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile boolean discoveryCompleted;

    public SyncEngine(
            Subscription subscription,
            Registry registry,
            KongCluster cluster,
            Map<String, String> upstreams,
            InstanceSource source,
            KongGateway gateway,
            SyncMetrics metrics,
            LongSupplier nanoClock,
            AlertNotifier notifier) {
        this.subscription = subscription;
        this.registry = registry;
        this.cluster = cluster;
        this.upstreams = new ConcurrentHashMap<>(upstreams);
        this.source = source;
        this.gateway = gateway;
        this.metrics = metrics;
        this.nanoClock = nanoClock;
        this.alerts = new EngineAlerts(notifier, subscription, cluster);
        this.guard = new EngineGuard(this.alerts);
        this.scheduler = Executors.newSingleThreadScheduledExecutor(
                runnable -> guard.daemonThread(runnable, "nks-sched-" + subscription.name()));
        this.workers = Executors.newVirtualThreadPerTaskExecutor();
        for (String service : upstreams.keySet()) {
            runtimes.put(service, new ServiceRuntime(service, upstreams.get(service)));
        }
        refreshOverallGauge();
    }

    public void start(long initialDelayMs) {
        if (!started.compareAndSet(false, true) || closed.get()) {
            return;
        }
        if (subscription.discoverAll()) {
            startDiscovery(initialDelayMs);
            return;
        }
        for (String service : runtimes.keySet()) {
            trigger(service, initialDelayMs + DEBOUNCE_MS);
        }
        if ("poll".equals(registry.effectiveTransport())) {
            long periodMs = Math.max(1, registry.pollIntervalSec()) * 1000L;
            scheduler.scheduleAtFixedRate(guard.wrap(() -> triggerAll(0)), periodMs, periodMs, TimeUnit.MILLISECONDS);
        } else {
            for (String service : runtimes.keySet()) {
                source.watch(service, changed -> trigger(changed, DEBOUNCE_MS));
            }
            scheduler.scheduleAtFixedRate(
                    guard.wrap(() -> triggerAll(DEBOUNCE_MS)),
                    PERIODIC_RECONCILE_MS,
                    PERIODIC_RECONCILE_MS,
                    TimeUnit.MILLISECONDS);
        }
    }

    private void startDiscovery(long initialDelayMs) {
        long periodMs = Math.max(1, registry.pollIntervalSec()) * 1000L;
        scheduler.schedule(
                guard.wrap(this::discoverServicesSafely), Math.max(0, initialDelayMs), TimeUnit.MILLISECONDS);
        if ("poll".equals(registry.effectiveTransport())) {
            scheduler.scheduleAtFixedRate(
                    guard.wrap(() -> {
                        discoverServicesSafely();
                        triggerAll(0);
                    }),
                    periodMs,
                    periodMs,
                    TimeUnit.MILLISECONDS);
        } else {
            scheduler.scheduleAtFixedRate(
                    guard.wrap(this::discoverServicesSafely), periodMs, periodMs, TimeUnit.MILLISECONDS);
            scheduler.scheduleAtFixedRate(
                    guard.wrap(() -> triggerAll(DEBOUNCE_MS)),
                    PERIODIC_RECONCILE_MS,
                    PERIODIC_RECONCILE_MS,
                    TimeUnit.MILLISECONDS);
        }
    }

    @SuppressWarnings("IllegalCatch")
    private void discoverServicesSafely() {
        if (closed.get()) {
            return;
        }
        try {
            discoverServices();
        } catch (RuntimeException e) {
            LOGGER.warn("discover services for subscription [{}] failed: {}", subscription.name(), e.getMessage());
        }
    }

    private void discoverServices() {
        Set<String> active = new LinkedHashSet<>();
        for (String service : source.listServices()) {
            if (DiscoveryFilters.shouldDiscover(service)) {
                active.add(service);
            }
        }
        for (String service : active) {
            if (!runtimes.containsKey(service)) {
                addDiscoveredService(service);
            } else if (retiredServices.remove(service)) {
                trigger(service, 0);
            }
            discoveredServices.add(service);
        }
        for (String service : new ArrayList<>(discoveredServices)) {
            if (!active.contains(service)) {
                discoveredServices.remove(service);
                retiredServices.add(service);
                LOGGER.info("service [{}] disappeared from Nacos, draining targets if any", service);
                trigger(service, 0);
            }
        }
        for (String service : new ArrayList<>(retiredServices)) {
            removeIfDrained(service);
        }
        discoveryCompleted = true;
    }

    @SuppressWarnings("IllegalCatch")
    private void addDiscoveredService(String service) {
        String upstream =
                UpstreamNaming.derive(registry.name(), subscription.namespace(), subscription.group(), service);
        synchronized (upstreams) {
            if (upstreams.containsValue(upstream)) {
                LOGGER.warn(
                        "discovered service [{}] maps to upstream [{}] already used in subscription [{}], skipping",
                        service,
                        upstream,
                        subscription.name());
                return;
            }
            upstreams.put(service, upstream);
            runtimes.put(service, new ServiceRuntime(service, upstream));
        }
        if ("push".equals(registry.effectiveTransport())) {
            try {
                source.watch(service, changed -> trigger(changed, DEBOUNCE_MS));
            } catch (RuntimeException e) {
                LOGGER.warn("watch discovered service [{}] failed: {}", service, e.getMessage());
            }
        }
        trigger(service, 0);
        LOGGER.info("discovered Nacos service [{}] as upstream [{}]", service, upstream);
    }

    @SuppressWarnings("IllegalCatch")
    private void removeIfDrained(String service) {
        ServiceRuntime runtime = runtimes.get(service);
        if (runtime == null) {
            retiredServices.remove(service);
            return;
        }
        runtime.lock.lock();
        try {
            if (runtime.state != ServiceState.DRAINED) {
                return;
            }
            runtimes.remove(service);
            synchronized (upstreams) {
                upstreams.remove(service);
            }
            source.unwatch(service);
            retiredServices.remove(service);
            LOGGER.info("removed disappeared service [{}] from subscription [{}]", service, subscription.name());
        } catch (RuntimeException e) {
            LOGGER.warn("unwatch disappeared service [{}] failed: {}", service, e.getMessage());
        } finally {
            runtime.lock.unlock();
        }
    }

    public Subscription subscription() {
        return subscription;
    }

    public Registry registry() {
        return registry;
    }

    public KongCluster cluster() {
        return cluster;
    }

    public void trigger(String service, long delayMs) {
        if (closed.get() || !runtimes.containsKey(service)) {
            return;
        }
        pending.compute(service, (key, existing) -> {
            if (existing != null && !existing.isDone() && delayMs > 0) {
                return existing;
            }
            if (existing != null && !existing.isDone()) {
                existing.cancel(false);
            }
            return scheduleReconcile(service, delayMs);
        });
    }

    public void triggerAll(long delayMs) {
        for (String service : runtimes.keySet()) {
            trigger(service, delayMs);
        }
    }

    /** 同步执行一轮,手动触发与测试使用。 */
    public void reconcileNow(String service) {
        if (runtimes.containsKey(service)) {
            reconcileOnce(service);
        }
    }

    void discoverNow() {
        discoverServicesSafely();
    }

    public SubscriptionStatus status() {
        List<ServiceStatus> services = new ArrayList<>();
        List<ServiceRuntime> ordered = new ArrayList<>(runtimes.values());
        ordered.sort(Comparator.comparing(runtime -> runtime.service));
        for (ServiceRuntime runtime : ordered) {
            services.add(runtime.snapshot());
        }
        return new SubscriptionStatus(subscription.name(), overallState(services), services);
    }

    public List<String> knownServices() {
        List<String> names = new ArrayList<>(runtimes.keySet());
        names.sort(String::compareTo);
        return names;
    }

    private ScheduledFuture<?> scheduleReconcile(String service, long delayMs) {
        return scheduler.schedule(
                guard.wrap(() -> submitReconcile(service)), Math.max(0, delayMs), TimeUnit.MILLISECONDS);
    }

    private void submitReconcile(String service) {
        if (closed.get()) {
            return;
        }
        try {
            workers.execute(guard.wrap(() -> reconcileOnce(service)));
        } catch (RejectedExecutionException e) {
            LOGGER.debug("engine [{}] is closing, dropping reconcile of [{}]", subscription.name(), service);
        }
    }

    @SuppressWarnings("IllegalCatch")
    private void reconcileOnce(String service) {
        ServiceRuntime runtime = runtimes.get(service);
        if (runtime == null) {
            return;
        }
        runtime.lock.lock();
        try {
            if (closed.get()) {
                return;
            }
            long startedNanos = System.nanoTime();
            long now = nanoClock.getAsLong();
            try {
                reconcileLocked(runtime, now);
                metrics.recordReconcile(
                        subscription.name(), registry.name(), "success", System.nanoTime() - startedNanos);
            } catch (RuntimeException e) {
                // 单个服务的任何失败都只落到该服务的 error/unconfigured 状态
                handleFailure(runtime, now, e);
                metrics.recordReconcile(
                        subscription.name(), registry.name(), "error", System.nanoTime() - startedNanos);
            }
        } finally {
            runtime.lock.unlock();
        }
    }

    private void reconcileLocked(ServiceRuntime runtime, long now) {
        List<Instance> raw = source.listInstances(runtime.service);
        DesiredCalculator.Desired desired =
                DesiredCalculator.compute(raw, runtime.service, runtime.upstream, subscription, registry);
        runtime.desired = desired.targets();
        if (desired.weights().isEmpty()) {
            handleEmpty(runtime, desired.reason(), now);
            return;
        }
        if (runtime.drainStartedAt >= 0) {
            runtime.drainStartedAt = -1;
            LOGGER.info("service [{}] got instances again during drain, canceling drain", runtime.service);
        }
        runtime.emptyFirstSeen = -1;
        runtime.emptyConfirmed = -1;
        runtime.drained = false;
        runtime.desiredSeen = true;
        runtime.clearedNotified = false;
        if (cluster.readonly()) {
            Map<String, Target> actual = gateway.listTargets(runtime.upstream);
            int pendingWrites = DesiredCalculator.countPlannedChanges(desired.targets(), actual, tagAware());
            runtime.pendingWrites = pendingWrites;
            markSynced(runtime, desired, actual, pendingWrites == 0 ? ServiceState.SYNCED : ServiceState.PENDING);
            runtime.reason = pendingWrites == 0 ? null : "readonly";
            publishMetrics(runtime);
            return;
        }
        Map<String, Target> actual = loadActual(runtime, desired);
        boolean wrote = applyDiff(runtime, desired, actual);
        runtime.pendingWrites = 0;
        markSynced(runtime, desired, actual, ServiceState.SYNCED);
        if (wrote) {
            runtime.consecutiveWrites++;
            if (runtime.consecutiveWrites == EngineAlerts.DRIFT_ROUNDS_THRESHOLD) {
                alerts.driftUnreconciled(runtime.service, runtime.upstream, runtime.consecutiveWrites);
            }
            if (runtime.consecutiveWrites >= 5) {
                LOGGER.warn(
                        "drift detected: [{}] wrote Kong for [{}] {} rounds in a row",
                        subscription.name(),
                        runtime.upstream,
                        runtime.consecutiveWrites);
            }
        } else {
            runtime.consecutiveWrites = 0;
        }
        publishMetrics(runtime);
    }

    private Map<String, Target> loadActual(ServiceRuntime runtime, DesiredCalculator.Desired desired) {
        if (!desired.weights().isEmpty()) {
            boolean drift = gateway.ensureUpstream(
                    runtime.upstream,
                    subscription.upstreamConfig(),
                    subscription.name(),
                    subscription.syncPolicy().effectiveReconcileUpstreamConfig());
            if (drift) {
                runtime.lastUpstreamDriftAt = Instant.now();
                LOGGER.warn(
                        "upstream [{}] config drifted from subscription [{}] whitelist, reconciled",
                        runtime.upstream,
                        subscription.name());
            }
        }
        return gateway.listTargets(runtime.upstream);
    }

    private void markSynced(
            ServiceRuntime runtime, DesiredCalculator.Desired desired, Map<String, Target> actual, ServiceState state) {
        maybeRecovered(runtime);
        runtime.state = state;
        if (state == ServiceState.SYNCED) {
            runtime.reason = null;
        }
        runtime.error = null;
        runtime.actual = toActual(actual);
        runtime.lastReconcileAt = Instant.now();
        runtime.lastSuccessAt = runtime.lastReconcileAt;
        runtime.backoffAttempt = 0;
        metrics.recordLastSuccess(subscription.name(), registry.name(), runtime.lastSuccessAt.getEpochSecond());
    }

    /** 恢复通知(issue 29):此前连续失败已触发 sync_failed,任一成功路径补发 sync_recovered。 */
    private void maybeRecovered(ServiceRuntime runtime) {
        if (runtime.consecutiveFailures >= EngineAlerts.SYNC_FAILED_THRESHOLD) {
            alerts.recovered(runtime.service, runtime.consecutiveFailures);
        }
        runtime.consecutiveFailures = 0;
    }

    private void handleEmpty(ServiceRuntime runtime, String reason, long now) {
        if (runtime.desiredSeen && !runtime.clearedNotified) {
            runtime.clearedNotified = true;
            alerts.instancesCleared(runtime.service, runtime.upstream);
        }
        runtime.desired = List.of();
        Map<String, Target> actual = gateway.listTargets(runtime.upstream);
        runtime.actual = toActual(actual);
        runtime.lastReconcileAt = Instant.now();
        runtime.error = null;
        runtime.backoffAttempt = 0;
        maybeRecovered(runtime);
        if (runtime.drainStartedAt >= 0) {
            checkDrainElapsed(runtime, actual, reason, now);
            return;
        }
        if (actual.isEmpty()) {
            runtime.reason = reason;
            runtime.state = runtime.drained ? ServiceState.DRAINED : ServiceState.EMPTY;
            touchSuccess(runtime);
            return;
        }
        if (subscription.emptyGraceSec() == -1) {
            LOGGER.warn(
                    "service [{}] has no desired targets but empty_grace_sec=-1, keeping {} targets",
                    runtime.service,
                    actual.size());
            runtime.reason = reason;
            runtime.state = ServiceState.EMPTY;
            touchSuccess(runtime);
            return;
        }
        handleEmptyGrace(runtime, reason, now, actual);
    }

    private void handleEmptyGrace(ServiceRuntime runtime, String reason, long now, Map<String, Target> actual) {
        runtime.reason = reason;
        if (runtime.emptyFirstSeen < 0) {
            runtime.emptyFirstSeen = now;
            runtime.state = ServiceState.EMPTY;
            scheduleRetry(runtime.service, 5_000);
            touchSuccess(runtime);
            return;
        }
        long sinceFirst = now - runtime.emptyFirstSeen;
        if (sinceFirst < EMPTY_RECHECK_NANOS) {
            runtime.state = ServiceState.EMPTY;
            scheduleRetry(runtime.service, nanosToMillis(EMPTY_RECHECK_NANOS - sinceFirst));
            touchSuccess(runtime);
            return;
        }
        if (runtime.emptyConfirmed < 0) {
            runtime.emptyConfirmed = now;
        }
        long graceNanos =
                subscription.emptyGraceSec() <= 0 ? 0 : TimeUnit.SECONDS.toNanos(subscription.emptyGraceSec());
        if (graceNanos == 0 || now - runtime.emptyConfirmed >= graceNanos) {
            drain(runtime, actual, now);
            return;
        }
        runtime.state = ServiceState.EMPTY;
        scheduleRetry(runtime.service, nanosToMillis(graceNanos - (now - runtime.emptyConfirmed)));
        touchSuccess(runtime);
    }

    private void drain(ServiceRuntime runtime, Map<String, Target> actual, long now) {
        int drainSec = subscription.syncPolicy().effectiveDrainSec();
        if (drainSec <= 0) {
            TargetDrain.removeNow(runtime.upstream, gateway, actual);
            runtime.actual = List.of();
            runtime.drained = true;
            runtime.state = ServiceState.DRAINED;
            runtime.lastReconcileAt = Instant.now();
            LOGGER.info(
                    "service [{}] drained {} targets after empty grace of {}s",
                    runtime.service,
                    actual.size(),
                    subscription.emptyGraceSec());
            touchSuccess(runtime);
            return;
        }
        TargetDrain.zeroWeights(runtime.upstream, gateway, actual);
        runtime.drainStartedAt = now;
        runtime.state = ServiceState.DRAINING;
        runtime.lastReconcileAt = Instant.now();
        LOGGER.info(
                "service [{}] zeroed {} targets, waiting drain_sec of {}s before delete",
                runtime.service,
                actual.size(),
                drainSec);
        scheduleRetry(runtime.service, drainSec * 1000L);
        touchSuccess(runtime);
    }

    /** 摘流等待结束:DELETE 全部 target。计时独立于 empty_grace_sec(issue 14)。 */
    private void checkDrainElapsed(ServiceRuntime runtime, Map<String, Target> actual, String reason, long now) {
        long drainNanos = TimeUnit.SECONDS.toNanos(subscription.syncPolicy().effectiveDrainSec());
        long elapsed = now - runtime.drainStartedAt;
        if (elapsed < drainNanos) {
            runtime.state = ServiceState.DRAINING;
            scheduleRetry(runtime.service, nanosToMillis(drainNanos - elapsed));
            touchSuccess(runtime);
            return;
        }
        alerts.drainTimeout(
                runtime.service, runtime.upstream, subscription.syncPolicy().effectiveDrainSec());
        TargetDrain.removeNow(runtime.upstream, gateway, actual);
        runtime.actual = List.of();
        runtime.drained = true;
        runtime.drainStartedAt = -1;
        runtime.state = ServiceState.DRAINED;
        runtime.reason = reason;
        runtime.lastReconcileAt = Instant.now();
        LOGGER.info("service [{}] drained {} targets after drain_sec", runtime.service, actual.size());
        touchSuccess(runtime);
    }

    private boolean applyDiff(ServiceRuntime runtime, DesiredCalculator.Desired desired, Map<String, Target> actual) {
        boolean wrote = addAndPatch(runtime, desired, actual);
        for (Map.Entry<String, Target> entry : new ArrayList<>(actual.entrySet())) {
            if (!desired.weights().containsKey(entry.getKey())) {
                wrote |= removeTarget(runtime, actual, entry.getValue());
            }
        }
        return wrote;
    }

    private boolean addAndPatch(ServiceRuntime runtime, DesiredCalculator.Desired desired, Map<String, Target> actual) {
        boolean wrote = false;
        for (DesiredTarget wanted : desired.targets()) {
            Target existing = actual.get(wanted.target());
            if (existing == null) {
                wrote |= addTarget(runtime, actual, wanted.target(), wanted.weight(), wanted.tags());
            } else if (existing.weight() != wanted.weight() || tagsDiffer(existing, wanted)) {
                wrote |= patchTarget(runtime, actual, existing, wanted.weight(), wanted.tags());
            }
        }
        return wrote;
    }

    /** 仅在订阅配置了 target tags 规则时比较 tags,避免误伤 Kong 侧其他系统打的标签。 */
    private boolean tagsDiffer(Target existing, DesiredTarget wanted) {
        return tagAware() && !existing.tags().equals(wanted.tags());
    }

    private boolean tagAware() {
        SyncPolicy policy = subscription.syncPolicy();
        return policy != null
                && policy.targetTags() != null
                && !policy.targetTags().isEmpty();
    }

    private boolean addTarget(
            ServiceRuntime runtime, Map<String, Target> actual, String target, int weight, List<String> tags) {
        try {
            gateway.addTarget(runtime.upstream, target, weight, tags);
            actual.put(target, new Target("", target, weight, tags));
            return true;
        } catch (KongConflictException first) {
            return resolveConflict(runtime, actual, target, weight, tags);
        }
    }

    private boolean resolveConflict(
            ServiceRuntime runtime, Map<String, Target> actual, String target, int weight, List<String> tags) {
        Map<String, Target> refreshed = gateway.listTargets(runtime.upstream);
        actual.clear();
        actual.putAll(refreshed);
        Target now = actual.get(target);
        if (now != null) {
            if (now.weight() == weight && !tagsDiffer(now, new DesiredTarget(target, weight, tags))) {
                return false;
            }
            return patchTarget(runtime, actual, now, weight, tags);
        }
        try {
            gateway.addTarget(runtime.upstream, target, weight, tags);
            actual.put(target, new Target("", target, weight, tags));
            return true;
        } catch (KongConflictException second) {
            LOGGER.warn("target [{}] on [{}] keeps conflicting, leaving to next round", target, runtime.upstream);
            return false;
        }
    }

    private boolean patchTarget(
            ServiceRuntime runtime, Map<String, Target> actual, Target existing, int weight, List<String> tags) {
        try {
            gateway.setTargetWeight(runtime.upstream, existing.id(), weight, tags);
            actual.put(existing.target(), new Target(existing.id(), existing.target(), weight, tags));
            return true;
        } catch (KongNotFoundException gone) {
            return readdAfterGone(runtime, actual, existing.target(), weight, tags);
        }
    }

    private boolean readdAfterGone(
            ServiceRuntime runtime, Map<String, Target> actual, String target, int weight, List<String> tags) {
        Target refreshed = gateway.listTargets(runtime.upstream).get(target);
        if (refreshed != null) {
            gateway.setTargetWeight(runtime.upstream, refreshed.id(), weight, tags);
            actual.put(target, new Target(refreshed.id(), target, weight, tags));
            return true;
        }
        gateway.addTarget(runtime.upstream, target, weight, tags);
        actual.put(target, new Target("", target, weight, tags));
        return true;
    }

    private boolean removeTarget(ServiceRuntime runtime, Map<String, Target> actual, Target target) {
        try {
            gateway.removeTarget(runtime.upstream, target.id());
        } catch (KongNotFoundException ignored) {
            // 别人已经删了,当作完成
        }
        actual.remove(target.target());
        return true;
    }

    private void handleFailure(ServiceRuntime runtime, long now, RuntimeException error) {
        runtime.lastReconcileAt = Instant.now();
        runtime.error = sanitize(error);
        if (error instanceof KongException) {
            alerts.kongUnreachable(runtime.service, runtime.error);
        }
        runtime.consecutiveFailures++;
        if (runtime.consecutiveFailures >= EngineAlerts.SYNC_FAILED_THRESHOLD) {
            alerts.syncFailed(runtime.service, runtime.consecutiveFailures, runtime.error);
        }
        if (error instanceof NacosCredentialsMissingException || error instanceof KongCredentialsMissingException) {
            runtime.state = ServiceState.UNCONFIGURED;
            scheduleRetry(runtime.service, 30_000);
        } else if (error instanceof KongAuthException) {
            runtime.state = ServiceState.ERROR;
            scheduleRetry(runtime.service, 60_000);
        } else {
            runtime.state = ServiceState.ERROR;
            runtime.backoffAttempt++;
            scheduleRetry(runtime.service, nextBackoff(runtime.backoffAttempt));
        }
        LOGGER.warn("reconcile [{}] service [{}] failed: {}", subscription.name(), runtime.service, runtime.error);
        publishMetrics(runtime);
    }

    private void touchSuccess(ServiceRuntime runtime) {
        maybeRecovered(runtime);
        runtime.lastSuccessAt = runtime.lastReconcileAt;
        runtime.error = null;
        runtime.backoffAttempt = 0;
        metrics.recordLastSuccess(subscription.name(), registry.name(), runtime.lastSuccessAt.getEpochSecond());
        publishMetrics(runtime);
    }

    private void publishMetrics(ServiceRuntime runtime) {
        metrics.recordServiceState(subscription.name(), runtime.upstream, runtime.state.code());
        metrics.recordTargets(subscription.name(), runtime.upstream, "desired", runtime.desired.size());
        metrics.recordTargets(subscription.name(), runtime.upstream, "active", runtime.actual.size());
        refreshOverallGauge();
    }

    private void refreshOverallGauge() {
        String overall = overallState(statusOfAll());
        metrics.recordSubscriptionSynced(subscription.name(), "synced".equals(overall));
    }

    private List<ServiceStatus> statusOfAll() {
        List<ServiceStatus> services = new ArrayList<>();
        for (ServiceRuntime runtime : runtimes.values()) {
            services.add(runtime.snapshot());
        }
        return services;
    }

    private String overallState(List<ServiceStatus> services) {
        if (services.isEmpty()) {
            if (subscription.discoverAll() && discoveryCompleted) {
                return "synced";
            }
            return "pending";
        }
        String worst = "synced";
        for (ServiceStatus status : services) {
            if (stateSeverity(status.state()) > stateSeverity(worst)) {
                worst = status.state();
            }
        }
        return worst;
    }

    /** 状态严重度(设计第 13 节),订阅管理器跨目标聚合时复用(issue 27)。 */
    public static int stateSeverity(String state) {
        return switch (state) {
            case "cleaning_failed" -> 8;
            case "error" -> 7;
            case "unconfigured" -> 6;
            case "disabled" -> 5;
            case "drained" -> 4;
            case "draining" -> 3;
            case "empty" -> 3;
            case "pending" -> 2;
            case "synced" -> 1;
            default -> 0;
        };
    }

    private List<ActualTarget> toActual(Map<String, Target> actual) {
        List<ActualTarget> list = new ArrayList<>();
        actual.forEach(
                (address, target) -> list.add(new ActualTarget(target.id(), address, target.weight(), target.tags())));
        return list;
    }

    private void scheduleRetry(String service, long delayMs) {
        if (closed.get()) {
            return;
        }
        pending.compute(service, (key, existing) -> {
            if (existing != null && !existing.isDone()) {
                existing.cancel(false);
            }
            return scheduleReconcile(service, delayMs);
        });
    }

    private static long nextBackoff(int attempt) {
        return Math.min(30_000L, 1_000L << Math.min(Math.max(attempt, 1) - 1, 5));
    }

    private static long nanosToMillis(long nanos) {
        return Math.max(0, TimeUnit.NANOSECONDS.toMillis(nanos) + 1);
    }

    private static String sanitize(RuntimeException error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return message;
    }

    @Override
    @SuppressWarnings("IllegalCatch")
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        pending.values().forEach(future -> future.cancel(false));
        pending.clear();
        scheduler.shutdownNow();
        try {
            source.close();
        } catch (RuntimeException e) {
            // 关闭源时的失败不能阻止调度器与线程池回收
            LOGGER.warn("closing instance source [{}] failed: {}", subscription.name(), e.getMessage());
        }
        workers.shutdown();
        try {
            if (!workers.awaitTermination(10, TimeUnit.SECONDS)) {
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            workers.shutdownNow();
        }
    }
}
