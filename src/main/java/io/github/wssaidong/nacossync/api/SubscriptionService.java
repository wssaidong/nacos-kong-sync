package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.api.ApiModels.CleanupSkippedView;
import io.github.wssaidong.nacossync.api.ApiModels.CleanupTargetView;
import io.github.wssaidong.nacossync.api.ApiModels.CleanupUpstreamView;
import io.github.wssaidong.nacossync.api.ApiModels.CleanupWarningView;
import io.github.wssaidong.nacossync.api.ApiModels.ReplicationTargetRequest;
import io.github.wssaidong.nacossync.api.ApiModels.ReplicationTargetView;
import io.github.wssaidong.nacossync.api.ApiModels.ResumeRequest;
import io.github.wssaidong.nacossync.api.ApiModels.ResumeView;
import io.github.wssaidong.nacossync.api.ApiModels.SubscriptionCleanupView;
import io.github.wssaidong.nacossync.api.ApiModels.SubscriptionRequest;
import io.github.wssaidong.nacossync.api.ApiModels.SubscriptionView;
import io.github.wssaidong.nacossync.api.ApiModels.SyncRequest;
import io.github.wssaidong.nacossync.api.ApiModels.TargetEventView;
import io.github.wssaidong.nacossync.api.ApiModels.TriggeredView;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.KongServiceInfo;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.ReplicationRule;
import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.TargetOverride;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.UpstreamInfo;
import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.kong.KongAdminClient;
import io.github.wssaidong.nacossync.kong.KongException;
import io.github.wssaidong.nacossync.manager.SubscriptionManager;
import io.github.wssaidong.nacossync.naming.NameValidationException;
import io.github.wssaidong.nacossync.naming.ServiceUpstreams;
import io.github.wssaidong.nacossync.naming.UpstreamNaming;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import io.github.wssaidong.nacossync.store.KongClusterRepository;
import io.github.wssaidong.nacossync.store.RegistryRepository;
import io.github.wssaidong.nacossync.store.ReplicationRuleRepository;
import io.github.wssaidong.nacossync.store.SubscriptionRepository;
import io.github.wssaidong.nacossync.store.TargetEvent;
import io.github.wssaidong.nacossync.store.TargetEventRepository;
import io.github.wssaidong.nacossync.sync.SubscriptionStatus;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * 订阅管理(设计第 7、8、10、11 节):解析 upstream 名、校验归属与冲突、读写 SQLite 并通知管理器;
 * 复制规则(issue 27)在订阅之下按目标集群增删,引擎随之扇出。
 */
@Service
public class SubscriptionService {

    private static final int DEFAULT_EVENT_LIMIT = 100;
    private static final int MAX_EVENT_LIMIT = 1000;

    private final SubscriptionRepository subscriptions;
    private final RegistryRepository registries;
    private final KongClusterRepository kongClusters;
    private final ReplicationRuleRepository replicationRules;
    private final SubscriptionManager manager;
    private final SecretLookup secrets;
    private final AuditLogger audit;
    private final TargetEventRepository targetEvents;

    public SubscriptionService(
            SubscriptionRepository subscriptions,
            RegistryRepository registries,
            KongClusterRepository kongClusters,
            ReplicationRuleRepository replicationRules,
            SubscriptionManager manager,
            SecretLookup secrets,
            AuditLogger audit,
            TargetEventRepository targetEvents) {
        this.subscriptions = subscriptions;
        this.registries = registries;
        this.kongClusters = kongClusters;
        this.replicationRules = replicationRules;
        this.manager = manager;
        this.secrets = secrets;
        this.audit = audit;
        this.targetEvents = targetEvents;
    }

    public List<SubscriptionView> list(String kongCluster, String registry) {
        List<SubscriptionView> views = new ArrayList<>();
        for (Subscription subscription : subscriptions.findAll(kongCluster, registry)) {
            views.add(viewOf(subscription, subscriptions.findResolved(subscription.name())));
        }
        return views;
    }

    public SubscriptionView get(String name) {
        Subscription subscription = find(name);
        return viewOf(subscription, subscriptions.findResolved(name));
    }

    private SubscriptionView viewOf(Subscription subscription, Map<String, String> resolved) {
        List<ReplicationTargetView> targets = replicationRules.findBySubscription(subscription.name()).stream()
                .map(ReplicationTargetView::from)
                .toList();
        return SubscriptionView.from(subscription, resolved, targets);
    }

    public SubscriptionView create(SubscriptionRequest request) {
        String name = Validators.resourceName(request.name(), "name");
        if (subscriptions.exists(name)) {
            throw ApiException.conflict("subscription [" + name + "] already exists");
        }
        Subscription subscription = build(name, request, null);
        Registry registry = findRegistry(subscription.registry());
        KongCluster cluster = findCluster(subscription.kongCluster());
        Map<String, String> resolved = resolve(subscription, registry);
        if (!subscription.discoverAll()) {
            checkCollision(subscription, resolved);
            checkOwnership(subscription, resolved, Map.of(), cluster);
        }
        subscriptions.insert(subscription, resolved);
        manager.reload(name);
        audit.log("create_subscription", name, "ok");
        return viewOf(subscription, resolved);
    }

    public SubscriptionView update(String name, SubscriptionRequest request) {
        Subscription existing = find(name);
        requireNotCleaningFailed(name);
        Validators.resourceName(request.name() == null ? name : request.name(), "name");
        if (request.name() != null && !name.equals(request.name())) {
            throw ApiException.badRequest("subscription name cannot be changed");
        }
        Subscription updated = build(name, request, existing);
        Registry registry = findRegistry(updated.registry());
        KongCluster cluster = findCluster(updated.kongCluster());
        Map<String, String> resolved = resolve(updated, registry);
        Map<String, String> oldResolved = subscriptions.findResolved(name);
        if (!updated.discoverAll()) {
            checkCollision(updated, resolved);
            checkOwnership(updated, resolved, oldResolved, cluster);
        }
        subscriptions.update(updated, resolved);
        manager.reload(name);
        audit.log("update_subscription", name, "ok");
        return viewOf(updated, resolved);
    }

    public void delete(String name) {
        find(name);
        requireNotCleaningFailed(name);
        replicationRules.deleteBySubscription(name);
        subscriptions.delete(name);
        manager.remove(name);
        audit.log("delete_subscription", name, "ok");
    }

    /**
     * 解绑并可选清理 Kong 侧已同步对象(issue 22,方案 C):
     * cleanup=true 先停同步引擎(消除清理期间 reconciler 对账重建对象的并发窗口),
     * 再走 ownership 校验 + dry-run + 引用检查三道防护清 Kong,先删 Targets 再删 Upstream;
     * dryRun=true 只返回将删清单不执行、也不停引擎;清理成功才删除本地绑定,失败可重试。
     * 复制规则(issue 27):主集群与所有规则集群逐一遍历,任一失败即中止、整单可重试,语义与单目标一致。
     * 清理失败(issue 34 方案 A):引擎停止、绑定保留,订阅显式进入 cleaning_failed,等待 resume 决策。
     */
    public SubscriptionCleanupView deleteWithCleanup(String name, boolean cleanup, boolean dryRun) {
        if (!cleanup) {
            delete(name);
            return null;
        }
        Subscription subscription = find(name);
        List<KongCluster> targets = cleanupTargets(subscription);
        if (!dryRun) {
            manager.remove(name);
        }
        List<CleanupTargetView> perTarget = new ArrayList<>();
        List<CleanupUpstreamView> deleted = new ArrayList<>();
        List<CleanupSkippedView> skipped = new ArrayList<>();
        List<CleanupWarningView> warnings = new ArrayList<>();
        try {
            for (KongCluster cluster : targets) {
                CleanupTargetView report = cleanupUpstreams(subscription, cluster, dryRun);
                perTarget.add(report);
                deleted.addAll(report.deleted());
                skipped.addAll(report.skipped());
                warnings.addAll(report.warnings());
            }
        } catch (ApiException e) {
            if (!dryRun) {
                subscriptions.markCleaningFailed(name);
            }
            throw e;
        }
        if (!dryRun) {
            replicationRules.deleteBySubscription(name);
            subscriptions.delete(name);
            audit.log("delete_subscription", name, "ok");
            audit.log("cleanup_upstreams", name, "ok");
        }
        return new SubscriptionCleanupView(
                subscription.name(), dryRun, deleted, skipped, warnings, targets.size() > 1 ? perTarget : null);
    }

    /**
     * 清理失败恢复(issue 34 方案 A):action 二选一。
     * resume_sync 清除 cleaning_failed 并重启引擎(保留绑定),幂等:常规订阅上是空操作;
     * continue_cleanup 重试清理直到完成,幂等:失败后可反复重试,成功即删除订阅。
     */
    public ResumeView resume(String name, ResumeRequest request) {
        find(name);
        String action = request == null ? null : request.action();
        switch (action == null ? "" : action) {
            case "resume_sync" -> {
                boolean wasCleaningFailed = isCleaningFailed(name);
                subscriptions.clearCleaningState(name);
                if (wasCleaningFailed) {
                    manager.reload(name);
                }
                audit.log("resume_subscription", name, "ok");
                SubscriptionStatus status = manager.status(name)
                        .orElseThrow(() -> ApiException.notFound("subscription [" + name + "] not found"));
                return new ResumeView("resume_sync", status, null);
            }
            case "continue_cleanup" -> {
                if (isCleaningFailed(name)) {
                    SubscriptionCleanupView report = deleteWithCleanup(name, true, false);
                    audit.log("resume_subscription", name, "ok");
                    return new ResumeView("continue_cleanup", null, report);
                }
                throw ApiException.conflict("subscription [" + name + "] is not in cleaning_failed state; use "
                        + "DELETE /api/v1/subscriptions/" + name + "?cleanup=true to delete with cleanup");
            }
            default -> throw ApiException.badRequest("action must be \"resume_sync\" or \"continue_cleanup\"");
        }
    }

    private boolean isCleaningFailed(String name) {
        return subscriptions
                .findState(name)
                .map(SubscriptionRepository.STATE_CLEANING_FAILED::equals)
                .orElse(false);
    }

    /** AC(issue 34):cleaning_failed 订阅的常规操作明确拒绝并指引 resume 两条路径。 */
    private void requireNotCleaningFailed(String name) {
        if (isCleaningFailed(name)) {
            throw ApiException.conflict("subscription [" + name + "] is in cleaning_failed state: cleanup failed and "
                    + "sync engines are stopped. Call POST /api/v1/subscriptions/" + name + "/resume with "
                    + "{\"action\":\"resume_sync\"} to keep the binding and resume sync, or {\"action\":"
                    + "\"continue_cleanup\"} to finish the cleanup and delete");
        }
    }

    /** 主集群在前、规则集群按名排序在后;规则指向的集群记录缺失时跳过并告警。 */
    private List<KongCluster> cleanupTargets(Subscription subscription) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        names.add(subscription.kongCluster());
        for (ReplicationRule rule : replicationRules.findBySubscription(subscription.name())) {
            names.add(rule.kongCluster());
        }
        List<KongCluster> clusters = new ArrayList<>();
        for (String name : names) {
            Optional<KongCluster> cluster = kongClusters.findByName(name);
            if (cluster.isEmpty()) {
                throw ApiException.notFound("Kong cluster [" + name + "] not found");
            }
            clusters.add(cluster.get());
        }
        return clusters;
    }

    private CleanupTargetView cleanupUpstreams(Subscription subscription, KongCluster cluster, boolean dryRun) {
        KongAdminClient client = new KongAdminClient(cluster, secrets);
        List<UpstreamInfo> candidates;
        List<KongServiceInfo> services;
        try {
            candidates = client.listUpstreamsByTag("nacos-sync:" + subscription.name());
            services = client.listServices();
        } catch (KongException e) {
            throw ApiException.unprocessable(
                    "cannot inspect Kong cluster [" + cluster.name() + "] for cleanup: " + e.getMessage());
        }
        List<CleanupUpstreamView> deleted = new ArrayList<>();
        List<CleanupSkippedView> skipped = new ArrayList<>();
        List<CleanupWarningView> warnings = new ArrayList<>();
        for (UpstreamInfo candidate : candidates) {
            String upstream = candidate.name();
            if (!UpstreamNaming.isToolOwned(upstream)) {
                warnings.add(new CleanupWarningView(upstream, "not managed by nacos-sync naming convention (nacos.*)"));
                continue;
            }
            List<String> referencedBy = services.stream()
                    .filter(service -> upstream.equals(service.host()))
                    .map(KongServiceInfo::name)
                    .toList();
            if (!referencedBy.isEmpty()) {
                skipped.add(new CleanupSkippedView(upstream, "referenced by Kong service", referencedBy));
                continue;
            }
            List<String> targets = drainTargets(client, cluster, upstream, dryRun);
            deleted.add(new CleanupUpstreamView(upstream, targets));
        }
        return new CleanupTargetView(cluster.name(), deleted, skipped, warnings);
    }

    private List<String> drainTargets(KongAdminClient client, KongCluster cluster, String upstream, boolean dryRun) {
        Map<String, Target> targets;
        try {
            targets = client.listTargets(upstream);
        } catch (KongException e) {
            throw ApiException.unprocessable("cannot list targets of upstream [" + upstream + "]: " + e.getMessage());
        }
        List<String> addresses = new ArrayList<>(targets.keySet());
        if (dryRun) {
            return addresses;
        }
        for (Target target : targets.values()) {
            try {
                client.removeTarget(upstream, target.id());
            } catch (KongException e) {
                throw ApiException.unprocessable("cannot delete target [" + target.target() + "] of upstream ["
                        + upstream + "]: " + e.getMessage());
            }
        }
        try {
            client.deleteUpstream(upstream);
        } catch (KongException e) {
            throw ApiException.unprocessable("cannot delete upstream [" + upstream + "]: " + e.getMessage());
        }
        return addresses;
    }

    public List<ReplicationTargetView> listTargets(String name) {
        find(name);
        return replicationRules.findBySubscription(name).stream()
                .map(ReplicationTargetView::from)
                .toList();
    }

    public ReplicationTargetView addTarget(String name, ReplicationTargetRequest request) {
        Subscription subscription = find(name);
        String clusterName = Validators.resourceName(request.kongCluster(), "kong_cluster");
        if (clusterName.equals(subscription.kongCluster())) {
            throw ApiException.conflict(
                    "Kong cluster [" + clusterName + "] is already the subscription's primary cluster");
        }
        if (replicationRules.exists(name, clusterName)) {
            throw ApiException.conflict(
                    "replication target [" + clusterName + "] already exists for subscription [" + name + "]");
        }
        KongCluster cluster = findCluster(clusterName);
        TargetOverride override = request.configOverride() == null
                ? TargetOverride.EMPTY
                : request.configOverride().toDomain();
        boolean enabled = request.enabled() == null || request.enabled();
        verifyTargetOwnership(subscription, cluster);
        replicationRules.insert(new ReplicationRule(name, clusterName, override, enabled));
        manager.reload(name);
        audit.log("add_replication_target", name + "/" + clusterName, "ok");
        return ReplicationTargetView.from(
                replicationRules.find(name, clusterName).orElseThrow());
    }

    public ReplicationTargetView updateTarget(String name, String clusterName, ReplicationTargetRequest request) {
        Subscription subscription = find(name);
        String cluster = Validators.resourceName(clusterName, "kong_cluster");
        ReplicationRule existing = replicationRules
                .find(name, cluster)
                .orElseThrow(() -> ApiException.notFound(
                        "replication target [" + cluster + "] not found for subscription [" + name + "]"));
        findCluster(cluster);
        TargetOverride override =
                request.configOverride() != null ? request.configOverride().toDomain() : existing.configOverride();
        Boolean enabled = request.enabled() == null ? existing.enabled() : request.enabled();
        if (override.syncPolicy() != null) {
            verifyTargetOwnership(subscription, kongClusters.findByName(cluster).orElseThrow());
        }
        replicationRules.update(new ReplicationRule(name, cluster, override, enabled));
        manager.reload(name);
        audit.log("update_replication_target", name + "/" + cluster, "ok");
        return ReplicationTargetView.from(replicationRules.find(name, cluster).orElseThrow());
    }

    public ReplicationTargetView removeTarget(String name, String clusterName) {
        find(name);
        String cluster = Validators.resourceName(clusterName, "kong_cluster");
        ReplicationRule existing = replicationRules
                .find(name, cluster)
                .orElseThrow(() -> ApiException.notFound(
                        "replication target [" + cluster + "] not found for subscription [" + name + "]"));
        replicationRules.delete(name, cluster);
        manager.reload(name);
        audit.log("remove_replication_target", name + "/" + cluster, "ok");
        return ReplicationTargetView.from(existing);
    }

    public SubscriptionStatus status(String name) {
        find(name);
        return manager.status(name).orElseThrow(() -> ApiException.notFound("subscription [" + name + "] not found"));
    }

    public List<TargetEventView> events(String name, String service, String cluster, Integer limit) {
        find(name);
        int effective = limit == null ? DEFAULT_EVENT_LIMIT : Math.max(1, Math.min(limit, MAX_EVENT_LIMIT));
        List<TargetEvent> rows = targetEvents.find(name, service, cluster, effective);
        List<TargetEventView> views = new ArrayList<>(rows.size());
        for (TargetEvent row : rows) {
            views.add(TargetEventView.from(row));
        }
        return views;
    }

    public TriggeredView trigger(String name, SyncRequest request) {
        Subscription subscription = find(name);
        List<String> requested = request == null ? List.of() : request.services();
        if (requested == null) {
            requested = List.of();
        }
        if (!subscription.discoverAll()) {
            List<String> known =
                    subscription.services().stream().map(ServiceRef::service).toList();
            for (String service : requested) {
                if (!known.contains(service)) {
                    throw ApiException.badRequest("service [" + service + "] is not in subscription [" + name + "]");
                }
            }
        }
        List<String> triggered = manager.triggerSync(name, requested);
        audit.log("trigger_sync", name, "ok");
        return new TriggeredView(triggered);
    }

    private Subscription find(String name) {
        return subscriptions
                .findByName(name)
                .orElseThrow(() -> ApiException.notFound("subscription [" + name + "] not found"));
    }

    private Registry findRegistry(String name) {
        return registries
                .findByName(name)
                .orElseThrow(() -> ApiException.notFound("registry [" + name + "] not found"));
    }

    private KongCluster findCluster(String name) {
        return kongClusters
                .findByName(name)
                .orElseThrow(() -> ApiException.notFound("Kong cluster [" + name + "] not found"));
    }

    private static Subscription build(String name, SubscriptionRequest request, Subscription existing) {
        Identity identity = resolveIdentity(request, existing);
        ServicePlan plan = resolveServices(request, existing);
        boolean adoptExisting = request.adoptExisting() != null
                ? request.adoptExisting()
                : (existing != null && existing.adoptExisting());
        UpstreamConfig upstreamConfig = request.upstreamConfig() != null
                ? request.upstreamConfig().toDomain()
                : (existing == null ? UpstreamConfig.EMPTY : existing.upstreamConfig());
        int emptyGraceSec = request.emptyGraceSec() != null
                ? request.emptyGraceSec()
                : (existing == null ? 300 : existing.emptyGraceSec());
        if (emptyGraceSec < 0 && emptyGraceSec != -1) {
            throw ApiException.badRequest("empty_grace_sec must be -1 or >= 0");
        }
        boolean enabled = request.enabled() != null ? request.enabled() : (existing == null || existing.enabled());
        SyncPolicy syncPolicy = request.syncPolicy() != null
                ? request.syncPolicy().toDomain()
                : (existing == null ? SyncPolicy.DEFAULT : existing.syncPolicy());
        List<WebhookEndpoint> notifications = resolveNotifications(request, existing);
        return new Subscription(
                name,
                identity.kongCluster(),
                identity.registry(),
                identity.namespace(),
                identity.group(),
                plan.services(),
                adoptExisting,
                upstreamConfig == null ? UpstreamConfig.EMPTY : upstreamConfig,
                emptyGraceSec,
                enabled,
                plan.discoverAll(),
                syncPolicy,
                notifications);
    }

    /** 通知配置(issue 29):请求携带 notifications 即整体替换,未携带保持既有;缺省为空列表。 */
    private static List<WebhookEndpoint> resolveNotifications(SubscriptionRequest request, Subscription existing) {
        if (request.notifications() != null) {
            return request.notifications().stream()
                    .map(ApiModels.WebhookEndpointView::toDomain)
                    .toList();
        }
        return existing == null ? List.of() : existing.notifications();
    }

    private static Identity resolveIdentity(SubscriptionRequest request, Subscription existing) {
        String kongCluster = request.kongCluster() != null
                ? request.kongCluster()
                : (existing == null ? null : existing.kongCluster());
        String registry =
                request.registry() != null ? request.registry() : (existing == null ? null : existing.registry());
        if (kongCluster == null || kongCluster.isBlank() || registry == null || registry.isBlank()) {
            throw ApiException.badRequest("kong_cluster and registry are required");
        }
        if (existing != null
                && (!existing.kongCluster().equals(kongCluster)
                        || !existing.registry().equals(registry))) {
            throw ApiException.badRequest("kong_cluster and registry cannot be changed after creation");
        }
        String namespace = request.namespace() != null
                ? request.namespace()
                : (existing == null ? "public" : existing.namespace());
        if (namespace.isBlank()) {
            throw ApiException.badRequest("namespace must not be blank");
        }
        if (existing != null && !existing.namespace().equals(namespace)) {
            throw ApiException.badRequest("namespace cannot be changed after creation");
        }
        String group =
                request.group() != null ? request.group() : (existing == null ? "DEFAULT_GROUP" : existing.group());
        if (group.isBlank()) {
            throw ApiException.badRequest("group must not be blank");
        }
        return new Identity(kongCluster, registry, namespace, group);
    }

    private static ServicePlan resolveServices(SubscriptionRequest request, Subscription existing) {
        if (request.services() != null) {
            if (request.isWildcard()) {
                return new ServicePlan(List.of(), true);
            }
            return new ServicePlan(request.parseServices(), false);
        }
        if (existing != null) {
            return new ServicePlan(existing.services(), existing.discoverAll());
        }
        throw ApiException.badRequest("services is required");
    }

    private static Map<String, String> resolve(Subscription subscription, Registry registry) {
        try {
            return ServiceUpstreams.resolve(subscription, registry.name());
        } catch (NameValidationException e) {
            throw ApiException.badRequest(e.getMessage());
        }
    }

    private void checkCollision(Subscription subscription, Map<String, String> resolved) {
        for (String upstream : resolved.values()) {
            if (subscriptions.upstreamInUse(subscription.kongCluster(), upstream, subscription.name())) {
                throw ApiException.conflict("upstream [" + upstream + "] is already managed by another subscription");
            }
        }
    }

    private void checkOwnership(
            Subscription subscription,
            Map<String, String> resolved,
            Map<String, String> oldResolved,
            KongCluster cluster) {
        Map<String, ServiceRef> refs = new LinkedHashMap<>();
        for (ServiceRef ref : subscription.services()) {
            refs.put(ref.service(), ref);
        }
        KongAdminClient client = new KongAdminClient(cluster, secrets);
        for (Map.Entry<String, String> entry : resolved.entrySet()) {
            String service = entry.getKey();
            String upstream = entry.getValue();
            if (upstream.equals(oldResolved.get(service))) {
                continue;
            }
            verifyOneUpstream(client, subscription, refs.get(service), upstream);
        }
    }

    /** 复制目标的归属与冲突检查(issue 27):与订阅创建同语义,只是作用在目标集群上。 */
    private void verifyTargetOwnership(Subscription subscription, KongCluster cluster) {
        if (subscription.discoverAll()) {
            return;
        }
        Registry registry = findRegistry(subscription.registry());
        Map<String, String> resolved = resolve(subscription, registry);
        for (String upstream : resolved.values()) {
            if (subscriptions.upstreamInUse(cluster.name(), upstream, subscription.name())) {
                throw ApiException.conflict("upstream [" + upstream + "] is already managed by another subscription");
            }
        }
        KongAdminClient client = new KongAdminClient(cluster, secrets);
        for (String upstream : resolved.values()) {
            verifyOneUpstream(client, subscription, null, upstream);
        }
    }

    private void verifyOneUpstream(KongAdminClient client, Subscription subscription, ServiceRef ref, String upstream) {
        Optional<UpstreamInfo> info;
        try {
            info = client.findUpstream(upstream);
        } catch (KongException e) {
            throw ApiException.unprocessable("cannot verify upstream [" + upstream + "]: " + e.getMessage());
        }
        if (info.isEmpty()) {
            return;
        }
        boolean ours = info.get().tags().contains("nacos-sync");
        boolean explicit = ref != null && ref.upstream() != null;
        if (!ours && !(explicit && subscription.adoptExisting())) {
            throw ApiException.conflict("upstream [" + upstream + "] already exists and is not managed by nacos-sync; "
                    + "use an explicit upstream name with adopt_existing=true to take it over");
        }
        if (!info.get().tags().contains("nacos-sync:" + subscription.name())) {
            try {
                client.addUpstreamTags(upstream, List.of("nacos-sync", "nacos-sync:" + subscription.name()));
            } catch (KongException e) {
                throw ApiException.unprocessable("cannot tag upstream [" + upstream + "]: " + e.getMessage());
            }
        }
    }

    private record Identity(String kongCluster, String registry, String namespace, String group) {}

    private record ServicePlan(List<ServiceRef> services, boolean discoverAll) {}
}
