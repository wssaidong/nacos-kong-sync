package io.github.wssaidong.nacossync.manager;

import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.ReplicationRule;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.naming.ServiceUpstreams;
import io.github.wssaidong.nacossync.notify.AlertNotifier;
import io.github.wssaidong.nacossync.store.KongClusterRepository;
import io.github.wssaidong.nacossync.store.RegistryRepository;
import io.github.wssaidong.nacossync.store.ReplicationRuleRepository;
import io.github.wssaidong.nacossync.store.SubscriptionRepository;
import io.github.wssaidong.nacossync.sync.ActualTarget;
import io.github.wssaidong.nacossync.sync.ServiceState;
import io.github.wssaidong.nacossync.sync.ServiceStatus;
import io.github.wssaidong.nacossync.sync.SubscriptionStatus;
import io.github.wssaidong.nacossync.sync.SyncEngine;
import io.github.wssaidong.nacossync.sync.TargetStatus;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 订阅管理器(设计第 4、8 节):启动时错开启动所有启用订阅,配置变更只重启受影响的同步器。
 * 复制规则(issue 27):一条订阅为主集群 + N 条规则各起一条引擎流水线,失败互相独立。
 */
@Component
public class SubscriptionManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(SubscriptionManager.class);
    private static final long STARTUP_STAGGER_MAX_MS = 10_000;

    private record EngineKey(String subscription, String cluster) {}

    private final SubscriptionRepository subscriptions;
    private final RegistryRepository registries;
    private final KongClusterRepository kongClusters;
    private final ReplicationRuleRepository replicationRules;
    private final SyncEngineFactory engineFactory;
    private final AlertNotifier notifier;
    private final Map<EngineKey, SyncEngine> engines = new ConcurrentHashMap<>();

    public SubscriptionManager(
            SubscriptionRepository subscriptions,
            RegistryRepository registries,
            KongClusterRepository kongClusters,
            ReplicationRuleRepository replicationRules,
            SyncEngineFactory engineFactory,
            AlertNotifier notifier) {
        this.subscriptions = subscriptions;
        this.registries = registries;
        this.kongClusters = kongClusters;
        this.replicationRules = replicationRules;
        this.engineFactory = engineFactory;
        this.notifier = notifier;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startAll() {
        List<Subscription> enabled = subscriptions.findAll(null, null).stream()
                .filter(Subscription::enabled)
                .toList();
        int count = enabled.size();
        for (int i = 0; i < count; i++) {
            long delay = count <= 1 ? 0 : Math.min(STARTUP_STAGGER_MAX_MS, (STARTUP_STAGGER_MAX_MS / count) * i);
            startEngines(enabled.get(i).name(), delay);
        }
    }

    public synchronized void reload(String name) {
        stopAll(name);
        Optional<Subscription> found = subscriptions.findByName(name);
        if (found.isEmpty() || !found.get().enabled()) {
            return;
        }
        startEngines(name, 0);
    }

    public synchronized void reloadForKongCluster(String clusterName) {
        Set<String> names = new TreeSet<>();
        for (Subscription subscription : subscriptions.findByKongCluster(clusterName)) {
            names.add(subscription.name());
        }
        names.addAll(replicationRules.findSubscriptionNamesByCluster(clusterName));
        for (String name : names) {
            reload(name);
        }
    }

    public synchronized void reloadForRegistry(String registryName) {
        for (Subscription subscription : subscriptions.findByRegistry(registryName)) {
            reload(subscription.name());
        }
    }

    public synchronized void remove(String name) {
        stopAll(name);
    }

    public List<String> triggerSync(String name, List<String> requestedServices) {
        Optional<Subscription> subscription = subscriptions.findByName(name);
        if (subscription.isEmpty()) {
            return List.of();
        }
        List<SyncEngine> targetEngines = enginesFor(name);
        if (subscription.get().discoverAll()) {
            Set<String> known = new TreeSet<>();
            for (SyncEngine engine : targetEngines) {
                known.addAll(engine.knownServices());
            }
            List<String> services = selectServices(requestedServices, new ArrayList<>(known));
            for (SyncEngine engine : targetEngines) {
                for (String service : services) {
                    engine.trigger(service, 0);
                }
            }
            return services;
        }
        List<String> declared = new ArrayList<>();
        for (var ref : subscription.get().services()) {
            if (requestedServices == null || requestedServices.isEmpty() || requestedServices.contains(ref.service())) {
                declared.add(ref.service());
            }
        }
        for (SyncEngine engine : targetEngines) {
            for (String service : declared) {
                engine.trigger(service, 0);
            }
        }
        return declared;
    }

    public Optional<SubscriptionStatus> status(String name) {
        if (isCleaningFailed(name)) {
            return subscriptions
                    .findByName(name)
                    .map(subscription -> staticStatus(subscription, SubscriptionRepository.STATE_CLEANING_FAILED));
        }
        List<SyncEngine> targetEngines = enginesFor(name);
        if (!targetEngines.isEmpty()) {
            return Optional.of(aggregatedStatus(name, targetEngines));
        }
        return subscriptions.findByName(name).map(subscription -> disabledOrPendingStatus(subscription));
    }

    public List<SubscriptionStatus> statusesForKongCluster(String clusterName) {
        Set<String> names = new TreeSet<>();
        for (Subscription subscription : subscriptions.findByKongCluster(clusterName)) {
            names.add(subscription.name());
        }
        names.addAll(replicationRules.findSubscriptionNamesByCluster(clusterName));
        List<SubscriptionStatus> result = new ArrayList<>();
        for (String name : names) {
            Optional<Subscription> subscription = subscriptions.findByName(name);
            if (subscription.isEmpty()) {
                continue;
            }
            result.add(status(name).orElseGet(() -> disabledOrPendingStatus(subscription.get())));
        }
        return result;
    }

    public List<SubscriptionStatus> statusesForRegistry(String registryName) {
        List<SubscriptionStatus> result = new ArrayList<>();
        for (Subscription subscription : subscriptions.findByRegistry(registryName)) {
            result.add(status(subscription.name()).orElseGet(() -> disabledOrPendingStatus(subscription)));
        }
        return result;
    }

    @PreDestroy
    public synchronized void closeAll() {
        for (EngineKey key : new ArrayList<>(engines.keySet())) {
            stopOne(key);
        }
    }

    private SubscriptionStatus aggregatedStatus(String name, List<SyncEngine> targetEngines) {
        if (targetEngines.size() == 1) {
            return targetEngines.get(0).status();
        }
        Optional<Subscription> subscription = subscriptions.findByName(name);
        String primary = subscription.map(Subscription::kongCluster).orElse(null);
        Map<String, SubscriptionStatus> byCluster = new java.util.LinkedHashMap<>();
        for (SyncEngine engine : targetEngines) {
            byCluster.put(engine.cluster().name(), engine.status());
        }
        List<TargetStatus> targets = new ArrayList<>();
        List<ServiceStatus> primaryServices = List.of();
        String worst = "synced";
        for (Map.Entry<String, SubscriptionStatus> entry : byCluster.entrySet()) {
            targets.add(new TargetStatus(
                    entry.getKey(), entry.getValue().state(), entry.getValue().services()));
            if (SyncEngine.stateSeverity(entry.getValue().state()) > SyncEngine.stateSeverity(worst)) {
                worst = entry.getValue().state();
            }
            if (entry.getKey().equals(primary)) {
                primaryServices = entry.getValue().services();
            }
        }
        if (primary != null && !byCluster.containsKey(primary) && !byCluster.isEmpty()) {
            primaryServices = byCluster.values().iterator().next().services();
        }
        return new SubscriptionStatus(name, worst, primaryServices, targets);
    }

    @SuppressWarnings("IllegalCatch")
    private void startEngines(String name, long delayMs) {
        if (isCleaningFailed(name)) {
            // 清理失败的订阅引擎保持停止,等待 resume 决策;重启进程也不静默恢复同步(issue 34)
            LOGGER.warn("subscription [{}] is in cleaning_failed state, engines stay stopped until resumed", name);
            return;
        }
        Optional<Subscription> found = subscriptions.findByName(name);
        if (found.isEmpty()) {
            return;
        }
        Subscription subscription = found.get();
        Optional<Registry> registry = registries.findByName(subscription.registry());
        if (registry.isEmpty()) {
            LOGGER.warn(
                    "subscription [{}] references missing registry [{}], not starting", name, subscription.registry());
            return;
        }
        List<TargetPlan> plans = targetPlans(subscription);
        for (TargetPlan plan : plans) {
            EngineKey key = new EngineKey(name, plan.cluster().name());
            if (engines.containsKey(key)) {
                continue;
            }
            try {
                SyncEngine engine =
                        engineFactory.create(subscription, registry.get(), plan.cluster(), plan.policyOverride());
                engines.put(key, engine);
                engine.start(delayMs);
                LOGGER.info(
                        "subscription [{}] sync engine started for target [{}]",
                        name,
                        plan.cluster().name());
            } catch (RuntimeException e) {
                // 单个目标的启动失败不能让整个进程或其它订阅挂掉,记日志后跳过这一条
                LOGGER.error(
                        "cannot start sync engine for subscription [{}] target [{}]: {}",
                        name,
                        plan.cluster().name(),
                        e.getMessage());
            }
        }
    }

    /** 主集群在前、复制规则按集群名排序在后;缺失的集群配置只记警告并跳过该目标。 */
    private List<TargetPlan> targetPlans(Subscription subscription) {
        List<TargetPlan> plans = new ArrayList<>();
        Optional<KongCluster> primary = kongClusters.findByName(subscription.kongCluster());
        if (primary.isEmpty()) {
            LOGGER.warn(
                    "subscription [{}] references missing Kong cluster [{}], not starting",
                    subscription.name(),
                    subscription.kongCluster());
            return plans;
        }
        plans.add(new TargetPlan(primary.get(), null));
        for (ReplicationRule rule : replicationRules.findBySubscription(subscription.name())) {
            if (!rule.enabled()) {
                continue;
            }
            Optional<KongCluster> cluster = kongClusters.findByName(rule.kongCluster());
            if (cluster.isEmpty()) {
                LOGGER.warn(
                        "subscription [{}] rule references missing Kong cluster [{}], skipping target",
                        subscription.name(),
                        rule.kongCluster());
                continue;
            }
            plans.add(new TargetPlan(cluster.get(), rule.configOverride().syncPolicy()));
        }
        return plans;
    }

    private List<SyncEngine> enginesFor(String name) {
        List<SyncEngine> result = new ArrayList<>();
        for (Map.Entry<EngineKey, SyncEngine> entry : engines.entrySet()) {
            if (entry.getKey().subscription().equals(name)) {
                result.add(entry.getValue());
            }
        }
        String primary =
                subscriptions.findByName(name).map(Subscription::kongCluster).orElse(null);
        result.sort(Comparator.comparing(
                        (SyncEngine engine) -> engine.cluster().name().equals(primary) ? 0 : 1)
                .thenComparing(engine -> engine.cluster().name()));
        return result;
    }

    private void stopAll(String name) {
        for (EngineKey key : new ArrayList<>(engines.keySet())) {
            if (key.subscription().equals(name)) {
                stopOne(key);
            }
        }
    }

    private boolean isCleaningFailed(String name) {
        return subscriptions
                .findState(name)
                .map(SubscriptionRepository.STATE_CLEANING_FAILED::equals)
                .orElse(false);
    }

    private void stopOne(EngineKey key) {
        SyncEngine engine = engines.remove(key);
        if (engine != null) {
            engine.close();
            LOGGER.info("subscription [{}] sync engine stopped for target [{}]", key.subscription(), key.cluster());
        }
    }

    private static List<String> selectServices(List<String> requestedServices, List<String> known) {
        List<String> services = new ArrayList<>();
        if (requestedServices == null || requestedServices.isEmpty()) {
            services.addAll(known);
        } else {
            for (String service : requestedServices) {
                if (known.contains(service)) {
                    services.add(service);
                }
            }
        }
        return services;
    }

    private SubscriptionStatus disabledOrPendingStatus(Subscription subscription) {
        return staticStatus(
                subscription, subscription.enabled() ? ServiceState.PENDING.code() : ServiceState.DISABLED.code());
    }

    /** 引擎不在跑时的静态状态视图:订阅级与每个服务都标同一状态,targets 沿用规则集群。 */
    private SubscriptionStatus staticStatus(Subscription subscription, String state) {
        Map<String, String> resolved = ServiceUpstreams.resolve(subscription, subscription.registry());
        List<ServiceStatus> services = new ArrayList<>();
        for (Map.Entry<String, String> entry : resolved.entrySet()) {
            services.add(new ServiceStatus(
                    entry.getKey(),
                    entry.getValue(),
                    state,
                    null,
                    List.of(),
                    List.<ActualTarget>of(),
                    null,
                    null,
                    null,
                    0,
                    null));
        }
        List<TargetStatus> targets = null;
        List<ReplicationRule> rules = replicationRules.findBySubscription(subscription.name());
        if (!rules.isEmpty()) {
            targets = new ArrayList<>();
            for (ReplicationRule rule : rules) {
                if (rule.enabled()) {
                    targets.add(new TargetStatus(rule.kongCluster(), state, services));
                }
            }
            if (targets.isEmpty()) {
                targets = null;
            }
        }
        return new SubscriptionStatus(subscription.name(), state, services, targets);
    }

    private record TargetPlan(KongCluster cluster, SyncPolicy policyOverride) {}
}
