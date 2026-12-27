package io.github.wssaidong.nacossync.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.e2e.AppApi.ApiResult;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * 一个 E2E 测试会话:管理 API 客户端、真实后端客户端与资源清理追踪。
 */
final class E2ESession {

    private final AppApi api;
    private final E2EStack stack;
    private final List<String> subscriptions = new ArrayList<>();
    private final List<String> registries = new ArrayList<>();
    private final List<String> kongClusters = new ArrayList<>();

    private final NacosE2EClient nacos255;
    private final NacosE2EClient nacos331;
    private final KongE2EClient kong392;
    private final KongE2EClient kong301;

    E2ESession(int port, String apiKey, E2EStack stack) {
        this.api = new AppApi(port, apiKey);
        this.stack = stack;
        this.nacos255 = NacosE2EClient.nacos255(stack);
        this.nacos331 = NacosE2EClient.nacos331(stack);
        this.kong392 = new KongE2EClient(stack.kong392AdminUrl(), stack.kong392ProxyUrl());
        this.kong301 = new KongE2EClient(stack.kong301AdminUrl(), "");
    }

    AppApi api() {
        return api;
    }

    E2EStack stack() {
        return stack;
    }

    NacosE2EClient nacos255() {
        return nacos255;
    }

    NacosE2EClient nacos331() {
        return nacos331;
    }

    KongE2EClient kong392() {
        return kong392;
    }

    KongE2EClient kong301() {
        return kong301;
    }

    ApiResult createKong(String name, String adminUrl) throws Exception {
        return createKong(name, adminUrl, false);
    }

    ApiResult createKong(String name, String adminUrl, boolean readonly) throws Exception {
        kongClusters.add(name);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("admin_url", adminUrl);
        body.put("readonly", readonly);
        return expectCreated("create Kong cluster " + name, api.post("/api/v1/kong-clusters", body));
    }

    ApiResult createKong(String name, String adminUrl, boolean readonly, int timeoutSec) throws Exception {
        kongClusters.add(name);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("admin_url", adminUrl);
        body.put("readonly", readonly);
        body.put("timeout_sec", timeoutSec);
        return expectCreated("create Kong cluster " + name, api.post("/api/v1/kong-clusters", body));
    }

    ApiResult createRegistry(
            String name,
            String address,
            String version,
            String transport,
            int pollIntervalSec,
            String username,
            String secretEnv)
            throws Exception {
        return createRegistry(name, address, version, transport, pollIntervalSec, username, secretEnv, null);
    }

    ApiResult createRegistry(
            String name,
            String address,
            String version,
            String transport,
            int pollIntervalSec,
            String username,
            String secretEnv,
            Map<String, Object> vport)
            throws Exception {
        registries.add(name);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("addresses", List.of(address));
        body.put("transport", transport);
        body.put("poll_interval_sec", pollIntervalSec);
        if (version != null) {
            body.put("version", version);
        }
        if (username != null) {
            body.put("username", username);
            body.put("secret_env", secretEnv);
        }
        if (vport != null) {
            body.put("vport", vport);
        }
        return expectCreated("create registry " + name, api.post("/api/v1/registries", body));
    }

    ApiResult createSubscription(
            String name, String kong, String registry, Object services, boolean adoptExisting, int emptyGraceSec)
            throws Exception {
        subscriptions.add(name);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        body.put("kong_cluster", kong);
        body.put("registry", registry);
        body.put("services", services);
        body.put("adopt_existing", adoptExisting);
        body.put("empty_grace_sec", emptyGraceSec);
        return expectCreated("create subscription " + name, api.post("/api/v1/subscriptions", body));
    }

    ApiResult createSubscription(String name, String kong, String registry, Object services) throws Exception {
        return createSubscription(name, kong, registry, services, false, 300);
    }

    ApiResult addReplicationTarget(String subscription, String kongCluster) throws Exception {
        ApiResult result =
                api.post("/api/v1/subscriptions/" + subscription + "/targets", Map.of("kong_cluster", kongCluster));
        assertThat(result.status())
                .as("add replication target " + kongCluster + " to " + subscription + " body=" + result.raw())
                .isEqualTo(201);
        return result;
    }

    ApiResult updateSubscription(String name, Map<String, Object> body) throws Exception {
        ApiResult result = api.put("/api/v1/subscriptions/" + name, body);
        assertThat(result.status())
                .as("update subscription " + name + " body=" + result.raw())
                .isEqualTo(200);
        return result;
    }

    JsonNode status(String subscription) throws Exception {
        ApiResult result = api.get("/api/v1/subscriptions/" + subscription + "/status");
        assertThat(result.status())
                .as("status " + subscription + " body=" + result.raw())
                .isEqualTo(200);
        return result.data();
    }

    JsonNode awaitServiceState(String subscription, String service, String expected, Duration timeout)
            throws Exception {
        JsonNode[] holder = new JsonNode[1];
        E2EAssert.until("subscription " + subscription + " service " + service + " state=" + expected, timeout, () -> {
            JsonNode data = status(subscription);
            for (JsonNode node : data.path("services")) {
                if (service.equals(node.path("service").asText())) {
                    if (expected.equals(node.path("state").asText())) {
                        holder[0] = node;
                        return true;
                    }
                    return false;
                }
            }
            return false;
        });
        return holder[0];
    }

    void awaitKongTargets(KongE2EClient kong, String upstream, Map<String, Integer> expectedWeights, Duration timeout)
            throws Exception {
        E2EAssert.until("Kong upstream " + upstream + " targets " + expectedWeights, timeout, () -> {
            Map<String, KongE2EClient.TargetView> actual = kong.targets(upstream);
            Map<String, Integer> weights = new LinkedHashMap<>();
            actual.forEach((key, value) -> weights.put(key, value.weight()));
            return expectedWeights.equals(weights);
        });
    }

    void awaitUpstreamExists(KongE2EClient kong, String upstream, Duration timeout) throws Exception {
        E2EAssert.until(
                "Kong upstream " + upstream + " exists",
                timeout,
                () -> kong.findUpstream(upstream).isPresent());
    }

    @SuppressWarnings("IllegalCatch")
    void cleanup() {
        for (String name : new ArrayList<>(subscriptions)) {
            try {
                api.delete("/api/v1/subscriptions/" + name);
            } catch (Exception ignored) {
                // 清理尽力而为
            }
        }
        subscriptions.clear();
        for (String name : new ArrayList<>(registries)) {
            try {
                api.delete("/api/v1/registries/" + name);
            } catch (Exception ignored) {
                // 清理尽力而为
            }
        }
        registries.clear();
        for (String name : new ArrayList<>(kongClusters)) {
            try {
                api.delete("/api/v1/kong-clusters/" + name);
            } catch (Exception ignored) {
                // 清理尽力而为
            }
        }
        kongClusters.clear();
    }

    private static ApiResult expectCreated(String action, ApiResult result) {
        assertThat(result.status()).as(action + " body=" + result.raw()).isEqualTo(201);
        return result;
    }
}
