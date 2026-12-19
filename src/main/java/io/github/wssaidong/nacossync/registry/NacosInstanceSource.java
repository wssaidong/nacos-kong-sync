package io.github.wssaidong.nacossync.registry;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.sync.InstanceSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * HTTP 现拉实例(设计第 9 节)。三个版本都走主端口加 context_path;
 * 不传 udpPort 和 healthyOnly,过滤在同步器那边做。
 */
public final class NacosInstanceSource implements InstanceSource {

    static final int SERVICE_PAGE_SIZE = 50;
    private final Registry registry;
    private final String namespace;
    private final String group;
    private final NacosCredentials credentials;
    private final NacosHttp http;
    private final NacosNotifier notifier;
    private final Object tokenLock = new Object();
    private volatile String token;
    private final List<Watched> watched = new ArrayList<>();

    private record Watched(String service, String group, Consumer<String> consumer) {}

    public NacosInstanceSource(
            Registry registry, String namespace, String group, NacosCredentials credentials, NacosNotifier notifier) {
        this.registry = registry;
        this.namespace = namespace;
        this.group = group;
        this.credentials = credentials;
        this.http = new NacosHttp(registry);
        this.notifier = notifier;
    }

    @Override
    public void watch(String service, Consumer<String> changed) {
        Watched watchedService = new Watched(service, group, changed);
        synchronized (watched) {
            watched.add(watchedService);
        }
        if (notifier != null) {
            notifier.subscribe(service, group, changed);
        }
    }

    @Override
    public List<Instance> listInstances(String service) {
        String path = listPath();
        NacosHttpResult result = fetchAuthorized(path, query(service));
        if (result.status() != 200) {
            throw new NacosRequestException("instance list of [" + service + "] returned HTTP " + result.status());
        }
        return registry.version().equals("3.x")
                ? NacosInstanceParser.parseV3(result.body())
                : NacosInstanceParser.parseV1(result.body());
    }

    @Override
    public List<String> listServices() {
        if (registry.version() == null) {
            throw new NacosRequestException("registry [" + registry.name() + "] version unknown");
        }
        boolean v3 = "3.x".equals(registry.version());
        String path = v3 ? "/v3/admin/ns/service/list" : "/v1/ns/service/list";
        List<String> services = new ArrayList<>();
        int total = Integer.MAX_VALUE;
        for (int page = 1; page <= 10_000; page++) {
            NacosHttpResult result = fetchAuthorized(path, serviceListQuery(page, v3));
            if (result.status() != 200) {
                throw new NacosRequestException(
                        "service list of registry [" + registry.name() + "] returned HTTP " + result.status());
            }
            NacosServiceListParser.Page parsed =
                    v3 ? NacosServiceListParser.parseV3(result.body()) : NacosServiceListParser.parseV1(result.body());
            services.addAll(parsed.services());
            total = parsed.totalCount();
            if (parsed.services().isEmpty()
                    || services.size() >= total
                    || parsed.services().size() < SERVICE_PAGE_SIZE) {
                break;
            }
        }
        return services;
    }

    @Override
    public void close() {
        List<Watched> all;
        synchronized (watched) {
            all = new ArrayList<>(watched);
            watched.clear();
        }
        if (notifier != null) {
            for (Watched watchedService : all) {
                notifier.unsubscribe(watchedService.service(), watchedService.group(), watchedService.consumer());
            }
            notifier.shutdownIfEmpty();
        }
    }

    @Override
    public void unwatch(String service) {
        List<Watched> removed = new ArrayList<>();
        synchronized (watched) {
            watched.removeIf(item -> {
                if (item.service().equals(service)) {
                    removed.add(item);
                    return true;
                }
                return false;
            });
        }
        if (notifier != null) {
            for (Watched item : removed) {
                notifier.unsubscribe(item.service(), item.group(), item.consumer());
            }
        }
    }

    private String listPath() {
        if (registry.version() == null) {
            throw new NacosRequestException("registry [" + registry.name() + "] version unknown");
        }
        return registry.version().equals("3.x") ? "/v3/client/ns/instance/list" : "/v1/ns/instance/list";
    }

    private NacosHttpResult fetchAuthorized(String path, Map<String, String> query) {
        NacosCredentials.Resolved creds = credentials
                .resolve(registry)
                .orElseThrow(() -> new NacosCredentialsMissingException(
                        "registry [" + registry.name() + "] credentials not resolvable"));
        boolean withAuth = !creds.username().isEmpty();
        if (withAuth && token == null) {
            login(creds);
        }
        NacosHttpResult result = http.get(path, query, token);
        if (result.status() == 403 && withAuth) {
            login(creds);
            result = http.get(path, query, token);
        }
        return result;
    }

    private Map<String, String> query(String service) {
        Map<String, String> params = new HashMap<>();
        params.put("namespaceId", namespace);
        if (registry.version().equals("3.x")) {
            params.put("groupName", group);
            params.put("serviceName", service);
        } else {
            params.put("serviceName", group + "@@" + service);
        }
        return params;
    }

    private Map<String, String> serviceListQuery(int page, boolean v3) {
        Map<String, String> params = new HashMap<>();
        params.put("namespaceId", namespace);
        if (v3) {
            params.put("groupNameParam", group);
        } else {
            params.put("groupName", group);
        }
        params.put("pageNo", String.valueOf(page));
        params.put("pageSize", String.valueOf(SERVICE_PAGE_SIZE));
        return params;
    }

    private void login(NacosCredentials.Resolved creds) {
        synchronized (tokenLock) {
            NacosHttpResult result = http.postForm(
                    "/v1/auth/users/login", Map.of("username", creds.username(), "password", creds.password()));
            if (result.status() != 200) {
                throw new NacosRequestException("login failed with HTTP " + result.status());
            }
            String accessToken = parseToken(result.body());
            if (accessToken.isEmpty()) {
                throw new NacosRequestException("login response has no accessToken");
            }
            token = accessToken;
        }
    }

    private static String parseToken(String body) {
        return tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .readTree(body)
                .path("accessToken")
                .asText("");
    }
}
