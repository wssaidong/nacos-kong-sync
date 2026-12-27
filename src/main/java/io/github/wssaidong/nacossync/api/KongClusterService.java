package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.api.ApiModels.KongClusterRequest;
import io.github.wssaidong.nacossync.api.ApiModels.KongClusterStatusView;
import io.github.wssaidong.nacossync.api.ApiModels.KongClusterView;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.kong.KongAdminClient;
import io.github.wssaidong.nacossync.kong.KongException;
import io.github.wssaidong.nacossync.manager.SubscriptionManager;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import io.github.wssaidong.nacossync.store.KongClusterRepository;
import io.github.wssaidong.nacossync.store.ReplicationRuleRepository;
import io.github.wssaidong.nacossync.store.SubscriptionRepository;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * Kong 集群管理(设计第 7 节):新增/修改时连一次 Admin API 探测版本,只接受 3.x。
 */
@Service
public class KongClusterService {

    private final KongClusterRepository repository;
    private final SubscriptionRepository subscriptions;
    private final ReplicationRuleRepository replicationRules;
    private final SubscriptionManager manager;
    private final SecretLookup secrets;
    private final AuditLogger audit;

    public KongClusterService(
            KongClusterRepository repository,
            SubscriptionRepository subscriptions,
            ReplicationRuleRepository replicationRules,
            SubscriptionManager manager,
            SecretLookup secrets,
            AuditLogger audit) {
        this.repository = repository;
        this.subscriptions = subscriptions;
        this.replicationRules = replicationRules;
        this.manager = manager;
        this.secrets = secrets;
        this.audit = audit;
    }

    public List<KongClusterView> list() {
        return repository.findAll().stream().map(KongClusterView::from).toList();
    }

    public KongClusterView get(String name) {
        return KongClusterView.from(find(name));
    }

    public KongClusterView create(KongClusterRequest request) {
        String name = Validators.resourceName(request.name(), "name");
        if (repository.exists(name)) {
            throw ApiException.conflict("Kong cluster [" + name + "] already exists");
        }
        KongCluster cluster = toCluster(name, request, null);
        String version = detectSupportedVersion(cluster);
        KongCluster saved = withVersion(cluster, version);
        repository.insert(saved);
        audit.log("create_kong_cluster", name, "ok");
        return KongClusterView.from(saved);
    }

    public KongClusterView update(String name, KongClusterRequest request) {
        KongCluster existing = find(name);
        Validators.resourceName(request.name() == null ? name : request.name(), "name");
        if (request.name() != null && !name.equals(request.name())) {
            throw ApiException.badRequest("kong cluster name cannot be changed");
        }
        KongCluster updated = toCluster(name, request, existing);
        String version = detectSupportedVersion(updated);
        KongCluster saved = withVersion(updated, version);
        repository.update(saved);
        manager.reloadForKongCluster(name);
        audit.log("update_kong_cluster", name, "ok");
        return KongClusterView.from(saved);
    }

    public void delete(String name) {
        find(name);
        if (subscriptions.countByKongCluster(name) > 0) {
            throw ApiException.conflict("Kong cluster [" + name + "] is still used by subscriptions");
        }
        if (replicationRules.countByCluster(name) > 0) {
            throw ApiException.conflict("Kong cluster [" + name + "] is still used by replication targets");
        }
        repository.delete(name);
        manager.reloadForKongCluster(name);
        audit.log("delete_kong_cluster", name, "ok");
    }

    public KongClusterStatusView status(String name) {
        KongCluster cluster = find(name);
        boolean connected = true;
        String error = null;
        String version = cluster.version();
        try {
            version = KongAdminClient.detectVersion(cluster, secrets);
        } catch (KongException e) {
            connected = false;
            error = e.getMessage();
        }
        return new KongClusterStatusView(
                name,
                connected,
                version,
                cluster.readonly(),
                cluster.tlsInsecureSkipVerify(),
                error,
                manager.statusesForKongCluster(name));
    }

    private KongCluster find(String name) {
        return repository
                .findByName(name)
                .orElseThrow(() -> ApiException.notFound("Kong cluster [" + name + "] not found"));
    }

    private static KongCluster toCluster(String name, KongClusterRequest request, KongCluster existing) {
        String adminUrl = Validators.adminUrl(
                request.adminUrl() == null && existing != null ? existing.adminUrl() : request.adminUrl());
        String workspace = request.workspace() != null || existing == null
                ? Validators.workspace(request.workspace())
                : existing.workspace();
        String authHeader = normalizeSecretName(
                request.authHeader() == null && existing != null ? existing.authHeader() : request.authHeader(),
                "auth_header");
        String secretEnv = normalizeSecretName(
                request.secretEnv() == null && existing != null ? existing.secretEnv() : request.secretEnv(),
                "secret_env");
        if ((authHeader == null) != (secretEnv == null)) {
            throw ApiException.badRequest("auth_header and secret_env must be both set or both empty");
        }
        Integer timeout = request.effectiveTimeoutSec() != null
                ? request.effectiveTimeoutSec()
                : (existing == null ? null : existing.timeoutSec());
        Boolean tls = request.effectiveTlsInsecureSkipVerify() != null
                ? request.effectiveTlsInsecureSkipVerify()
                : (existing == null ? null : existing.tlsInsecureSkipVerify());
        Boolean readonly =
                request.readonly() != null ? request.readonly() : (existing == null ? null : existing.readonly());
        return new KongCluster(
                name,
                adminUrl,
                authHeader,
                secretEnv,
                Validators.timeoutSec(timeout, 10),
                Boolean.TRUE.equals(tls),
                Boolean.TRUE.equals(readonly),
                existing == null ? null : existing.version(),
                workspace);
    }

    private static String normalizeSecretName(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        if (!trimmed.matches("[A-Za-z0-9._-]+") || trimmed.contains("..")) {
            throw ApiException.badRequest(field + " contains illegal characters");
        }
        return trimmed;
    }

    private String detectSupportedVersion(KongCluster cluster) {
        try {
            String version = KongAdminClient.detectVersion(cluster, secrets);
            if (!version.startsWith("3.")) {
                throw ApiException.unprocessable(
                        "Kong version [" + version + "] is not supported; only 3.x is supported");
            }
            return version;
        } catch (io.github.wssaidong.nacossync.kong.KongCredentialsMissingException e) {
            throw ApiException.unprocessable(e.getMessage());
        } catch (KongException e) {
            throw ApiException.unprocessable("cannot reach Kong admin API: " + e.getMessage());
        }
    }

    private static KongCluster withVersion(KongCluster cluster, String version) {
        return new KongCluster(
                cluster.name(),
                cluster.adminUrl(),
                cluster.authHeader(),
                cluster.secretEnv(),
                cluster.timeoutSec(),
                cluster.tlsInsecureSkipVerify(),
                cluster.readonly(),
                version,
                cluster.workspace());
    }
}
