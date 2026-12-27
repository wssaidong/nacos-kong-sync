package io.github.wssaidong.nacossync.kong;

import cn.hutool.core.util.URLUtil;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.KongServiceInfo;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.UpstreamInfo;
import io.github.wssaidong.nacossync.json.JsonCodec;
import io.github.wssaidong.nacossync.net.HttpClients;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import io.github.wssaidong.nacossync.sync.KongGateway;
import io.github.wssaidong.nacossync.sync.TargetAddresses;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * Kong Admin API 封装(设计第 10 节):
 * 每集群最多 4 个并发请求、连接错误和 5xx 重试一次、401/403 停写 60 秒、
 * GET/DELETE 不带 Content-Type、target 列表分页读全。
 */
public class KongAdminClient implements KongGateway {

    static final int MAX_CONCURRENT_REQUESTS = 4;
    static final long AUTH_COOLDOWN_SECONDS = 60;
    private static final Logger LOGGER = LoggerFactory.getLogger(KongAdminClient.class);

    private final KongCluster cluster;
    private final SecretLookup secrets;
    private final RestClient restClient;
    private final Semaphore concurrency = new Semaphore(MAX_CONCURRENT_REQUESTS);
    private final String baseUrl;
    private final String workspacePrefix;
    private volatile long authBlockedUntilNanos;

    public KongAdminClient(KongCluster cluster, SecretLookup secrets) {
        this.cluster = cluster;
        this.secrets = secrets;
        this.baseUrl = stripTrailingSlash(cluster.adminUrl());
        this.workspacePrefix = workspacePrefix(cluster.workspace());
        var jdkClient = HttpClients.create(cluster.timeoutSec(), cluster.tlsInsecureSkipVerify());
        var factory = new JdkClientHttpRequestFactory(jdkClient);
        factory.setReadTimeout(Duration.ofSeconds(cluster.timeoutSec() <= 0 ? 10 : cluster.timeoutSec()));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public static String detectVersion(KongCluster cluster, SecretLookup secrets) {
        KongAdminClient client = new KongAdminClient(cluster, secrets);
        KongResponse response = client.send(HttpMethod.GET, "/", null, false);
        if (response.status() != 200) {
            throw new KongRequestException("Kong admin API root returned HTTP " + response.status());
        }
        JsonNode root = JsonCodec.MAPPER.readTree(response.body());
        String version = root.path("version").asText("");
        if (version.isBlank()) {
            throw new KongRequestException("Kong admin API root response has no version");
        }
        return version;
    }

    @Override
    public boolean ensureUpstream(
            String name, UpstreamConfig config, String subscriptionName, boolean reconcileConfig) {
        Optional<UpstreamInfo> existing = findUpstream(name);
        if (existing.isPresent()) {
            if (!existing.get().tags().contains("nacos-sync:" + subscriptionName)) {
                throw new KongConflictException(
                        "upstream [" + name + "] exists but is not managed by subscription [" + subscriptionName + "]");
            }
            if (reconcileConfig && config != null && config.hasAnyConfig()) {
                return reconcileUpstreamConfig(name, config, existing.get());
            }
            return false;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("tags", List.of("nacos-sync", "nacos-sync:" + subscriptionName));
        applyConfig(body, config);
        KongResponse response = send(HttpMethod.POST, "/upstreams", body, true);
        if (response.status() == 409 || isSuccess(response.status())) {
            return false;
        }
        throw error("create upstream [" + name + "]", response);
    }

    /** 白名单字段逐项与 Kong 实际值对比,漂移字段合并成一次 PATCH(issue 12)。返回是否发现漂移。 */
    private boolean reconcileUpstreamConfig(String name, UpstreamConfig config, UpstreamInfo info) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (config.algorithm() != null && !config.algorithm().equals(info.algorithm())) {
            body.put("algorithm", config.algorithm());
        }
        if (config.hashOn() != null && !config.hashOn().equals(info.hashOn())) {
            body.put("hash_on", config.hashOn());
        }
        if (config.hashFallback() != null && !config.hashFallback().equals(info.hashFallback())) {
            body.put("hash_fallback", config.hashFallback());
        }
        if (config.hashOnHeader() != null && !config.hashOnHeader().equals(info.hashOnHeader())) {
            body.put("hash_on_header", config.hashOnHeader());
        }
        if (config.hashFallbackHeader() != null && !config.hashFallbackHeader().equals(info.hashFallbackHeader())) {
            body.put("hash_fallback_header", config.hashFallbackHeader());
        }
        if (config.slots() != null && !config.slots().equals(info.slots())) {
            body.put("slots", config.slots());
        }
        if (config.healthchecks() != null && !jsonEquals(config.healthchecks(), info.healthchecks())) {
            body.put("healthchecks", config.healthchecks());
        }
        if (body.isEmpty()) {
            return false;
        }
        KongResponse response = send(HttpMethod.PATCH, "/upstreams/" + segment(name), body, true);
        if (!isSuccess(response.status())) {
            throw error("reconcile config of upstream [" + name + "]", response);
        }
        return true;
    }

    private static boolean jsonEquals(Object expected, Object actual) {
        return JsonCodec.write(expected).equals(JsonCodec.write(actual));
    }

    @Override
    public Map<String, Target> listTargets(String upstream) {
        Map<String, Target> targets = new LinkedHashMap<>();
        String path = "/upstreams/" + segment(upstream) + "/targets?size=1000";
        int pages = 0;
        while (path != null && pages++ < 10_000) {
            KongResponse response = send(HttpMethod.GET, path, null, false);
            if (response.status() == 404) {
                return targets;
            }
            if (response.status() != 200) {
                throw error("list targets of [" + upstream + "]", response);
            }
            JsonNode root = JsonCodec.MAPPER.readTree(response.body());
            for (JsonNode node : root.path("data")) {
                String target = node.path("target").asText("");
                String id = node.path("id").asText("");
                int weight = node.path("weight").asInt(0);
                List<String> tags = new ArrayList<>();
                for (JsonNode tag : node.path("tags")) {
                    tags.add(tag.asText());
                }
                if (!target.isEmpty() && !id.isEmpty()) {
                    targets.put(TargetAddresses.normalize(target), new Target(id, target, weight, tags));
                }
            }
            path = nextPath(root, upstream);
        }
        return targets;
    }

    @Override
    public void addTarget(String upstream, String target, int weight, List<String> tags) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("target", target);
        body.put("weight", weight);
        if (tags != null && !tags.isEmpty()) {
            body.put("tags", tags);
        }
        KongResponse response = send(HttpMethod.POST, "/upstreams/" + segment(upstream) + "/targets", body, true);
        if (isSuccess(response.status())) {
            return;
        }
        if (response.status() == 409) {
            throw new KongConflictException("target [" + target + "] already exists on [" + upstream + "]");
        }
        if (response.status() == 404) {
            throw new KongNotFoundException("upstream [" + upstream + "] not found");
        }
        throw error("add target [" + target + "] to [" + upstream + "]", response);
    }

    @Override
    public void setTargetWeight(String upstream, String targetId, int weight, List<String> tags) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("weight", weight);
        if (tags != null && !tags.isEmpty()) {
            body.put("tags", tags);
        }
        KongResponse response =
                send(HttpMethod.PATCH, "/upstreams/" + segment(upstream) + "/targets/" + segment(targetId), body, true);
        if (isSuccess(response.status())) {
            return;
        }
        if (response.status() == 404) {
            throw new KongNotFoundException("target [" + targetId + "] not found");
        }
        throw error("patch target [" + targetId + "] on [" + upstream + "]", response);
    }

    @Override
    public void removeTarget(String upstream, String targetId) {
        KongResponse response = send(
                HttpMethod.DELETE, "/upstreams/" + segment(upstream) + "/targets/" + segment(targetId), null, true);
        if (isSuccess(response.status()) || response.status() == 404) {
            return;
        }
        throw error("delete target [" + targetId + "] on [" + upstream + "]", response);
    }

    /** 删除 upstream(解绑清理用,issue 22):调用方需保证已清空 targets;404 视为已删除。 */
    public void deleteUpstream(String name) {
        KongResponse response = send(HttpMethod.DELETE, "/upstreams/" + segment(name), null, true);
        if (isSuccess(response.status()) || response.status() == 404) {
            return;
        }
        throw error("delete upstream [" + name + "]", response);
    }

    @Override
    public Optional<UpstreamInfo> findUpstream(String name) {
        KongResponse response = send(HttpMethod.GET, "/upstreams/" + segment(name), null, false);
        if (response.status() == 404) {
            return Optional.empty();
        }
        if (response.status() != 200) {
            throw error("get upstream [" + name + "]", response);
        }
        return Optional.of(parseUpstream(JsonCodec.MAPPER.readTree(response.body())));
    }

    /** 列出带指定 tag 的全部 upstream(分页读全,解绑清理的候选发现用,issue 22)。 */
    public List<UpstreamInfo> listUpstreamsByTag(String tag) {
        List<UpstreamInfo> result = new ArrayList<>();
        String firstPath = "/upstreams?tags=" + encodeQuery(tag) + "&size=1000";
        String path = firstPath;
        int pages = 0;
        while (path != null && pages++ < 10_000) {
            KongResponse response = send(HttpMethod.GET, path, null, false);
            if (response.status() == 404) {
                return result;
            }
            if (response.status() != 200) {
                throw error("list upstreams by tag [" + tag + "]", response);
            }
            JsonNode root = JsonCodec.MAPPER.readTree(response.body());
            for (JsonNode node : root.path("data")) {
                result.add(parseUpstream(node));
            }
            path = nextListPath(root, firstPath);
        }
        return result;
    }

    /** 列出全部 Kong service(引用检查用,issue 22):service.host 等于 upstream 名即被引用。 */
    public List<KongServiceInfo> listServices() {
        List<KongServiceInfo> result = new ArrayList<>();
        String firstPath = "/services?size=1000";
        String path = firstPath;
        int pages = 0;
        while (path != null && pages++ < 10_000) {
            KongResponse response = send(HttpMethod.GET, path, null, false);
            if (response.status() == 404) {
                return result;
            }
            if (response.status() != 200) {
                throw error("list services", response);
            }
            JsonNode root = JsonCodec.MAPPER.readTree(response.body());
            for (JsonNode node : root.path("data")) {
                String name = textOrNull(node, "name");
                result.add(new KongServiceInfo(
                        node.path("id").asText(""),
                        name == null ? "" : name,
                        node.path("host").asText("")));
            }
            path = nextListPath(root, firstPath);
        }
        return result;
    }

    @Override
    public void addUpstreamTags(String name, List<String> tags) {
        Optional<UpstreamInfo> existing = findUpstream(name);
        if (existing.isEmpty()) {
            throw new KongNotFoundException("upstream [" + name + "] not found");
        }
        List<String> merged = new ArrayList<>(existing.get().tags());
        for (String tag : tags) {
            if (!merged.contains(tag)) {
                merged.add(tag);
            }
        }
        KongResponse response = send(HttpMethod.PATCH, "/upstreams/" + segment(name), Map.of("tags", merged), true);
        if (!isSuccess(response.status())) {
            throw error("patch tags of upstream [" + name + "]", response);
        }
    }

    private static UpstreamInfo parseUpstream(JsonNode root) {
        List<String> tags = new ArrayList<>();
        for (JsonNode tag : root.path("tags")) {
            tags.add(tag.asText());
        }
        return new UpstreamInfo(
                root.path("id").asText(""),
                root.path("name").asText(""),
                tags,
                textOrNull(root, "algorithm"),
                textOrNull(root, "hash_on"),
                textOrNull(root, "hash_fallback"),
                textOrNull(root, "hash_on_header"),
                textOrNull(root, "hash_fallback_header"),
                root.path("slots").isNumber() ? root.path("slots").asInt() : null,
                root.path("healthchecks").isObject()
                        ? JsonCodec.MAPPER.convertValue(root.path("healthchecks"), Map.class)
                        : null);
    }

    private static void applyConfig(Map<String, Object> body, UpstreamConfig config) {
        if (config == null) {
            return;
        }
        putIfNotNull(body, "algorithm", config.algorithm());
        putIfNotNull(body, "hash_on", config.hashOn());
        putIfNotNull(body, "hash_fallback", config.hashFallback());
        putIfNotNull(body, "hash_on_header", config.hashOnHeader());
        putIfNotNull(body, "hash_fallback_header", config.hashFallbackHeader());
        putIfNotNull(body, "slots", config.slots());
        putIfNotNull(body, "healthchecks", config.healthchecks());
    }

    private static void putIfNotNull(Map<String, Object> body, String key, Object value) {
        if (value != null) {
            body.put(key, value);
        }
    }

    private static String textOrNull(JsonNode root, String field) {
        JsonNode node = root.path(field);
        return node.isTextual() && !node.asText().isEmpty() ? node.asText() : null;
    }

    /** 列表接口的下一页路径:优先 next(绝对 URL 去域),退化用首路径追加 offset。 */
    private static String nextListPath(JsonNode root, String firstPath) {
        JsonNode next = root.path("next");
        if (next.isString() && !next.asText().isBlank()) {
            String raw = next.asText();
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                URI uri = URI.create(raw);
                return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
            }
            return raw;
        }
        JsonNode offset = root.path("offset");
        if (offset.isString() && !offset.asText().isBlank()) {
            return firstPath + "&offset=" + encodeQuery(offset.asText());
        }
        return null;
    }

    private static String nextPath(JsonNode root, String upstream) {
        JsonNode next = root.path("next");
        if (next.isString() && !next.asText().isBlank()) {
            String raw = next.asText();
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                URI uri = URI.create(raw);
                return uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
            }
            return raw;
        }
        JsonNode offset = root.path("offset");
        if (offset.isString() && !offset.asText().isBlank()) {
            return "/upstreams/" + segment(upstream) + "/targets?size=1000&offset=" + encodeQuery(offset.asText());
        }
        return null;
    }

    private KongResponse send(HttpMethod method, String path, Object body, boolean write) {
        if (write) {
            checkCooldown();
        }
        String payload = body == null ? null : JsonCodec.write(body);
        boolean acquired;
        try {
            acquired = concurrency.tryAcquire(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KongRequestException("interrupted while waiting for Kong concurrency slot", e);
        }
        if (!acquired) {
            throw new KongRequestException("too many concurrent requests to Kong cluster [" + cluster.name() + "]");
        }
        try {
            return sendWithRetry(method, path, payload);
        } finally {
            concurrency.release();
        }
    }

    private KongResponse sendWithRetry(HttpMethod method, String path, String payload) {
        KongRequestException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                KongResponse response = execute(method, path, payload);
                if (response.status() >= 500 && attempt == 0) {
                    LOGGER.warn(
                            "Kong cluster [{}] {} {} returned {}, retrying",
                            cluster.name(),
                            method,
                            path,
                            response.status());
                    continue;
                }
                handleAuthStatus(response);
                return response;
            } catch (RestClientException e) {
                if (attempt == 0) {
                    LOGGER.warn(
                            "Kong cluster [{}] {} {} failed, retrying: {}",
                            cluster.name(),
                            method,
                            path,
                            e.getMessage());
                    last = new KongRequestException("Kong request failed: " + e.getMessage(), e);
                    continue;
                }
                throw new KongRequestException("Kong request failed: " + e.getMessage(), e);
            }
        }
        throw last == null ? new KongRequestException("Kong request failed") : last;
    }

    private KongResponse execute(HttpMethod method, String path, String payload) {
        URI uri = URI.create(baseUrl + withWorkspace(path));
        RestClient.RequestBodySpec spec = restClient.method(method).uri(uri);
        applyAuth(spec);
        if (payload != null) {
            spec.contentType(MediaType.APPLICATION_JSON).body(payload);
        }
        return spec.exchange((request, response) -> {
            String responseBody = "";
            try (var stream = response.getBody()) {
                if (stream != null) {
                    responseBody = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            return new KongResponse(response.getStatusCode().value(), responseBody);
        });
    }

    private void applyAuth(RestClient.RequestBodySpec spec) {
        String header = cluster.authHeader();
        if (header == null || header.isBlank()) {
            return;
        }
        String secret = secrets.lookup(cluster.secretEnv())
                .orElseThrow(() -> new KongCredentialsMissingException(
                        "Kong cluster [" + cluster.name() + "] secret is not configured"));
        if (secret.isEmpty()) {
            throw new KongCredentialsMissingException("Kong cluster [" + cluster.name() + "] secret is not configured");
        }
        spec.header(header, secret);
    }

    private void handleAuthStatus(KongResponse response) {
        if (response.status() == 401 || response.status() == 403) {
            authBlockedUntilNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(AUTH_COOLDOWN_SECONDS);
            LOGGER.warn(
                    "Kong cluster [{}] rejected credentials (HTTP {}), pausing writes for {}s",
                    cluster.name(),
                    response.status(),
                    AUTH_COOLDOWN_SECONDS);
            throw new KongAuthException(
                    "Kong cluster [" + cluster.name() + "] rejected credentials with HTTP " + response.status());
        }
    }

    private void checkCooldown() {
        if (System.nanoTime() < authBlockedUntilNanos) {
            throw new KongAuthException("Kong cluster [" + cluster.name() + "] is in auth cooldown after 401/403");
        }
    }

    private KongRequestException error(String action, KongResponse response) {
        return new KongRequestException(
                "failed to " + action + " on Kong cluster [" + cluster.name() + "]: HTTP " + response.status());
    }

    private static boolean isSuccess(int status) {
        return status >= 200 && status < 300;
    }

    private static String segment(String value) {
        return URLUtil.encodeAll(value);
    }

    private static String encodeQuery(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String stripTrailingSlash(String url) {
        String value = url == null ? "" : url.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private static String workspacePrefix(String workspace) {
        if (workspace == null || workspace.isBlank()) {
            return "";
        }
        return "/" + URLUtil.encodeAll(workspace.trim());
    }

    private String withWorkspace(String path) {
        if (workspacePrefix.isEmpty() || path.equals(workspacePrefix) || path.startsWith(workspacePrefix + "/")) {
            return path;
        }
        return workspacePrefix + path;
    }

    private record KongResponse(int status, String body) {}
}
