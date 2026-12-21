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
import io.github.wssaidong.nacossync.source.HttpInstanceSource;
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
        Registry detected = resolve(candidate);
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
        Registry detected = resolve(candidate);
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

    /** webhook 实例变更通知(issue 13):对该注册中心的所有订阅按服务触发对账。 */
    public ApiModels.TriggeredView notify(String name, ApiModels.RegistryNotifyRequest request) {
        find(name);
        List<String> requested = request == null || request.services() == null ? List.of() : request.services();
        List<String> triggered = new java.util.ArrayList<>();
        for (io.github.wssaidong.nacossync.domain.Subscription subscription : subscriptions.findByRegistry(name)) {
            triggered.addAll(manager.triggerSync(subscription.name(), requested));
        }
        audit.log("registry_notify", name, "ok");
        return new ApiModels.TriggeredView(triggered.stream().distinct().toList());
    }

    public RegistryStatusView status(String name) {
        Registry registry = find(name);
        boolean connected = true;
        String error = null;
        String version = registry.version();
        if (registry.isHttpSource()) {
            try (HttpInstanceSource source = new HttpInstanceSource(registry)) {
                source.listServices();
            } catch (NacosRequestException e) {
                connected = false;
                error = e.getMessage();
            }
        } else {
            try {
                String detected = new RegistryVersionDetector().detect(registry);
                version = registry.version() == null ? detected : registry.version();
            } catch (NacosRequestException e) {
                connected = false;
                error = e.getMessage();
            }
        }
        return new RegistryStatusView(
                name,
                registry.type(),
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

    private static <T> T pick(T requested, T existing, T fallback) {
        return requested != null ? requested : (existing == null ? fallback : existing);
    }

    private static Registry toRegistry(String name, RegistryRequest request, Registry existing) {
        String type = resolveType(request.type(), existing);
        List<String> addresses =
                Validators.addresses(pick(request.addresses(), existing == null ? null : existing.addresses(), null));
        String username =
                normalizeOptional(pick(request.username(), existing == null ? null : existing.username(), null));
        String secretEnv = normalizeSecretName(
                pick(request.secretEnv(), existing == null ? null : existing.secretEnv(), null), "secret_env");
        if ((username == null) != (secretEnv == null)) {
            throw ApiException.badRequest("username and secret_env must be both set or both empty");
        }
        Integer pollIntervalSec =
                pick(request.pollIntervalSec(), existing == null ? null : existing.pollIntervalSec(), 10);
        if (pollIntervalSec < 1 || pollIntervalSec > 3600) {
            throw ApiException.badRequest("poll_interval_sec must be between 1 and 3600");
        }
        Integer timeout = pick(request.effectiveTimeoutSec(), existing == null ? null : existing.timeoutSec(), null);
        Boolean tls = pick(
                request.effectiveTlsInsecureSkipVerify(),
                existing == null ? null : existing.tlsInsecureSkipVerify(),
                null);
        String version = pick(request.version(), existing == null ? null : existing.version(), null);
        version = version == null ? null : Validators.version(version);
        String transportText = Validators.transport(pick(
                request.transport(),
                existing == null ? null : existing.transport().name().toLowerCase(Locale.ROOT),
                "auto"));
        String contextPath = Validators.contextPath(
                pick(request.effectiveContextPath(), existing == null ? null : existing.contextPath(), null));
        Vport vport = request.vport() != null
                ? request.vport().toDomain()
                : (existing == null ? Vport.NONE : existing.vport());
        return new Registry(
                name,
                type,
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

    static final List<String> REGISTRY_TYPES = List.of("nacos", "http");

    private static String resolveType(String requested, Registry existing) {
        String type = requested != null
                ? requested.trim().toLowerCase(Locale.ROOT)
                : (existing == null ? "nacos" : existing.type());
        if (!REGISTRY_TYPES.contains(type)) {
            throw ApiException.badRequest("type must be one of " + REGISTRY_TYPES);
        }
        return type;
    }

    /** nacos 走版本探测与凭据校验;http 来源只需探测 /services 可达(issue 13)。 */
    private Registry resolve(Registry candidate) {
        if (candidate.isHttpSource()) {
            return candidate;
        }
        return detectAndVerify(candidate);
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
                registry.type(),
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
