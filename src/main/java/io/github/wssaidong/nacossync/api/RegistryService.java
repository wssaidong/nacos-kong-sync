package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.api.ApiModels.RegistryRequest;
import io.github.wssaidong.nacossync.api.ApiModels.RegistryStatusView;
import io.github.wssaidong.nacossync.api.ApiModels.RegistryView;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.Vport;
import io.github.wssaidong.nacossync.manager.SubscriptionManager;
import io.github.wssaidong.nacossync.registry.NacosCredentials;
import io.github.wssaidong.nacossync.registry.NacosCredentialsMissingException;
import io.github.wssaidong.nacossync.registry.NacosInstanceSource;
import io.github.wssaidong.nacossync.registry.NacosRequestException;
import io.github.wssaidong.nacossync.registry.RegistryVersionDetector;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import io.github.wssaidong.nacossync.store.RegistryRepository;
import io.github.wssaidong.nacossync.store.SubscriptionRepository;
import java.util.List;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * Nacos 注册中心管理(设计第 7、9 节):新增/修改时探测版本并用一次真实查询验凭据。
 */
@Service
public class RegistryService {

    private final RegistryRepository repository;
    private final SubscriptionRepository subscriptions;
    private final SubscriptionManager manager;
    private final SecretLookup secrets;
    private final AuditLogger audit;

    public RegistryService(
            RegistryRepository repository,
            SubscriptionRepository subscriptions,
            SubscriptionManager manager,
            SecretLookup secrets,
            AuditLogger audit) {
        this.repository = repository;
        this.subscriptions = subscriptions;
        this.manager = manager;
        this.secrets = secrets;
        this.audit = audit;
    }

    public List<RegistryView> list() {
        return repository.findAll().stream().map(RegistryView::from).toList();
    }

    public RegistryView get(String name) {
        return RegistryView.from(find(name));
    }

    public RegistryView create(RegistryRequest request) {
        String name = Validators.resourceName(request.name(), "name");
        if (repository.exists(name)) {
            throw ApiException.conflict("registry [" + name + "] already exists");
        }
        Registry candidate = toRegistry(name, request, null);
        Registry detected = detectAndVerify(candidate);
        repository.insert(detected);
        audit.log("create_registry", name, "ok");
        return RegistryView.from(detected);
    }

    public RegistryView update(String name, RegistryRequest request) {
        Registry existing = find(name);
        Validators.resourceName(request.name() == null ? name : request.name(), "name");
        if (request.name() != null && !name.equals(request.name())) {
            throw ApiException.badRequest("registry name cannot be changed");
        }
        Registry candidate = toRegistry(name, request, existing);
        Registry detected = detectAndVerify(candidate);
        repository.update(detected);
        manager.reloadForRegistry(name);
        audit.log("update_registry", name, "ok");
        return RegistryView.from(detected);
    }

    public void delete(String name) {
        find(name);
        if (subscriptions.countByRegistry(name) > 0) {
            throw ApiException.conflict("registry [" + name + "] is still used by subscriptions");
        }
        repository.delete(name);
        manager.reloadForRegistry(name);
        audit.log("delete_registry", name, "ok");
    }

    public RegistryStatusView status(String name) {
        Registry registry = find(name);
        boolean connected = true;
        String error = null;
        String version = registry.version();
        try {
            String detected = new RegistryVersionDetector().detect(registry);
            version = registry.version() == null ? detected : registry.version();
        } catch (NacosRequestException e) {
            connected = false;
            error = e.getMessage();
        }
        return new RegistryStatusView(
                name,
                connected,
                version,
                registry.transport().name().toLowerCase(Locale.ROOT),
                registry.effectiveTransport(),
                registry.tlsInsecureSkipVerify(),
                error,
                manager.statusesForRegistry(name));
    }

    private Registry find(String name) {
        return repository
                .findByName(name)
                .orElseThrow(() -> ApiException.notFound("registry [" + name + "] not found"));
    }

    private static Registry toRegistry(String name, RegistryRequest request, Registry existing) {
        List<String> addresses = Validators.addresses(
                request.addresses() == null && existing != null ? existing.addresses() : request.addresses());
        String username = normalizeOptional(
                request.username() == null && existing != null ? existing.username() : request.username());
        String secretEnv = normalizeSecretName(
                request.secretEnv() == null && existing != null ? existing.secretEnv() : request.secretEnv(),
                "secret_env");
        if ((username == null) != (secretEnv == null)) {
            throw ApiException.badRequest("username and secret_env must be both set or both empty");
        }
        Integer pollIntervalSec = request.pollIntervalSec() != null
                ? request.pollIntervalSec()
                : (existing == null ? 10 : existing.pollIntervalSec());
        if (pollIntervalSec < 1 || pollIntervalSec > 3600) {
            throw ApiException.badRequest("poll_interval_sec must be between 1 and 3600");
        }
        Integer timeout = request.effectiveTimeoutSec() != null
                ? request.effectiveTimeoutSec()
                : (existing == null ? null : existing.timeoutSec());
        Boolean tls = request.effectiveTlsInsecureSkipVerify() != null
                ? request.effectiveTlsInsecureSkipVerify()
                : (existing == null ? null : existing.tlsInsecureSkipVerify());
        String version = request.version() != null
                ? Validators.version(request.version())
                : (existing == null ? null : existing.version());
        String transportText = request.transport() != null
                ? Validators.transport(request.transport())
                : (existing == null ? "auto" : existing.transport().name().toLowerCase(Locale.ROOT));
        String contextPath = Validators.contextPath(
                request.effectiveContextPath() != null
                        ? request.effectiveContextPath()
                        : (existing == null ? null : existing.contextPath()));
        Vport vport = request.vport() != null
                ? request.vport().toDomain()
                : (existing == null ? Vport.NONE : existing.vport());
        return new Registry(
                name,
                addresses,
                version,
                RegistryTransport.valueOf(transportText.toUpperCase(Locale.ROOT)),
                pollIntervalSec,
                username,
                secretEnv,
                contextPath,
                Validators.timeoutSec(timeout, 10),
                Boolean.TRUE.equals(tls),
                vport);
    }

    private Registry detectAndVerify(Registry candidate) {
        String version = candidate.version();
        try {
            if (version == null) {
                version = new RegistryVersionDetector().detect(candidate);
            }
            if (candidate.transport() == RegistryTransport.PUSH && "1.x".equals(version)) {
                throw ApiException.badRequest("transport=push is not supported for Nacos 1.x");
            }
            Registry withVersion = withVersion(candidate, version);
            verifyCredentials(withVersion);
            return withVersion;
        } catch (ApiException e) {
            throw e;
        } catch (NacosCredentialsMissingException e) {
            throw ApiException.unprocessable(e.getMessage());
        } catch (NacosRequestException e) {
            throw ApiException.unprocessable("cannot reach Nacos: " + e.getMessage());
        }
    }

    private void verifyCredentials(Registry registry) {
        NacosCredentials credentials = new NacosCredentials(secrets);
        try (NacosInstanceSource source =
                new NacosInstanceSource(registry, "public", "DEFAULT_GROUP", credentials, null)) {
            source.listInstances("__nks_verify__");
        } catch (NacosCredentialsMissingException e) {
            throw ApiException.unprocessable("registry credentials are not configured");
        } catch (NacosRequestException e) {
            throw ApiException.unprocessable("Nacos verification failed: " + e.getMessage());
        }
    }

    private static Registry withVersion(Registry registry, String version) {
        return new Registry(
                registry.name(),
                registry.addresses(),
                version,
                registry.transport(),
                registry.pollIntervalSec(),
                registry.username(),
                registry.secretEnv(),
                registry.contextPath(),
                registry.timeoutSec(),
                registry.tlsInsecureSkipVerify(),
                registry.vport());
    }

    private static String normalizeOptional(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String normalizeSecretName(String value, String field) {
        String trimmed = normalizeOptional(value);
        if (trimmed != null && (!trimmed.matches("[A-Za-z0-9._-]+") || trimmed.contains(".."))) {
            throw ApiException.badRequest(field + " contains illegal characters");
        }
        return trimmed;
    }
}
