package io.github.wssaidong.nacossync.manager;

import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.naming.ServiceUpstreams;
import io.github.wssaidong.nacossync.store.KongClusterRepository;
import io.github.wssaidong.nacossync.store.RegistryRepository;
import io.github.wssaidong.nacossync.store.SubscriptionRepository;
import io.github.wssaidong.nacossync.sync.ActualTarget;
import io.github.wssaidong.nacossync.sync.ServiceState;
import io.github.wssaidong.nacossync.sync.ServiceStatus;
import io.github.wssaidong.nacossync.sync.SubscriptionStatus;
import io.github.wssaidong.nacossync.sync.SyncEngine;
import jakarta.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 订阅管理器(设计第 4、8 节):启动时错开启动所有启用订阅,配置变更只重启受影响的同步器。
 */
@Component
public class SubscriptionManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(SubscriptionManager.class);
    private static final long STARTUP_STAGGER_MAX_MS = 10_000;

    private final SubscriptionRepository subscriptions;
    private final RegistryRepository registries;
    private final KongClusterRepository kongClusters;
    private final SyncEngineFactory engineFactory;
    private final Map<String, SyncEngine> engines = new ConcurrentHashMap<>();

    public SubscriptionManager(
            SubscriptionRepository subscriptions,
            RegistryRepository registries,
            KongClusterRepository kongClusters,
            SyncEngineFactory engineFactory) {
        this.subscriptions = subscriptions;
        this.registries = registries;
        this.kongClusters = kongClusters;
        this.engineFactory = engineFactory;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void startAll() {
        List<Subscription> enabled = subscriptions.findAll(null, null).stream()
                .filter(Subscription::enabled)
                .toList();
        int count = enabled.size();
        for (int i = 0; i < count; i++) {
            long delay = count <= 1 ? 0 : Math.min(STARTUP_STAGGER_MAX_MS, (STARTUP_STAGGER_MAX_MS / count) * i);
            startEngine(enabled.get(i).name(), delay);
        }
    }

    public synchronized void reload(String name) {
        stop(name);
        Optional<Subscription> found = subscriptions.findByName(name);
        if (found.isEmpty() || !found.get().enabled()) {
            return;
        }
        startEngine(name, 0);
    }

    public synchronized void reloadForKongCluster(String clusterName) {
        for (Subscription subscription : subscriptions.findByKongCluster(clusterName)) {
            reload(subscription.name());
        }
    }

    public synchronized void reloadForRegistry(String registryName) {
        for (Subscription subscription : subscriptions.findByRegistry(registryName)) {
            reload(subscription.name());
        }
    }

    public synchronized void remove(String name) {
        stop(name);
    }

    public List<String> triggerSync(String name, List<String> requestedServices) {
        SyncEngine engine = engines.get(name);
        Optional<Subscription> subscription = subscriptions.findByName(name);
        if (subscription.isEmpty()) {
            return List.of();
        }
        List<String> services = new ArrayList<>();
        if (subscription.get().discoverAll()) {
            List<String> known = engine == null ? List.of() : engine.knownServices();
            if (requestedServices == null || requestedServices.isEmpty()) {
                services.addAll(known);
            } else {
                for (String service : requestedServices) {
                    if (known.contains(service)) {
                        services.add(service);
                    }
                }
            }
            if (engine != null) {
                for (String service : services) {
                    engine.trigger(service, 0);
                }
            }
            return services;
        }
        for (var ref : subscription.get().services()) {
            if (requestedServices == null || requestedServices.isEmpty() || requestedServices.contains(ref.service())) {
                services.add(ref.service());
            }
        }
        if (engine != null) {
            for (String service : services) {
                engine.trigger(service, 0);
            }
        }
        return services;
    }

    public Optional<SubscriptionStatus> status(String name) {
        SyncEngine engine = engines.get(name);
        if (engine != null) {
            return Optional.of(engine.status());
        }
        return subscriptions.findByName(name).map(subscription -> disabledOrPendingStatus(subscription));
    }

    public List<SubscriptionStatus> statusesForKongCluster(String clusterName) {
        List<SubscriptionStatus> result = new ArrayList<>();
        for (Subscription subscription : subscriptions.findByKongCluster(clusterName)) {
            result.add(status(subscription.name()).orElseGet(() -> disabledOrPendingStatus(subscription)));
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
        for (String name : new ArrayList<>(engines.keySet())) {
            stop(name);
        }
    }

    @SuppressWarnings("IllegalCatch")
    private void startEngine(String name, long delayMs) {
        Optional<Subscription> found = subscriptions.findByName(name);
        if (found.isEmpty()) {
            return;
        }
        Subscription subscription = found.get();
        Optional<Registry> registry = registries.findByName(subscription.registry());
        Optional<KongCluster> cluster = kongClusters.findByName(subscription.kongCluster());
        if (registry.isEmpty() || cluster.isEmpty()) {
            LOGGER.warn(
                    "subscription [{}] references missing registry [{}] or Kong cluster [{}], not starting",
                    name,
                    subscription.registry(),
                    subscription.kongCluster());
            return;
        }
        try {
            SyncEngine engine = engineFactory.create(subscription, registry.get(), cluster.get());
            engines.put(name, engine);
            engine.start(delayMs);
            LOGGER.info("subscription [{}] sync engine started", name);
        } catch (RuntimeException e) {
            // 启动失败不能让整个进程或其它订阅挂掉,记日志后跳过这一条
            LOGGER.error("cannot start sync engine for subscription [{}]: {}", name, e.getMessage());
        }
    }

    private void stop(String name) {
        SyncEngine engine = engines.remove(name);
        if (engine != null) {
            engine.close();
            LOGGER.info("subscription [{}] sync engine stopped", name);
        }
    }

    private SubscriptionStatus disabledOrPendingStatus(Subscription subscription) {
        Map<String, String> resolved = ServiceUpstreams.resolve(subscription, subscription.registry());
        String state = subscription.enabled() ? ServiceState.PENDING.code() : ServiceState.DISABLED.code();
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
        return new SubscriptionStatus(subscription.name(), state, services);
    }
}
