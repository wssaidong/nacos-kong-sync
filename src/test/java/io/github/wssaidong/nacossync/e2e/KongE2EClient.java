package io.github.wssaidong.nacossync.e2e;

import io.github.wssaidong.nacossync.json.JsonCodec;
import io.github.wssaidong.nacossync.sync.TargetAddresses;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;

/**
 * 直接调用 Kong Admin API / Proxy 做独立断言与数据面验证(不依赖被测组件自己的客户端)。
 */
final class KongE2EClient {

    private final String adminUrl;
    private final String proxyUrl;

    KongE2EClient(String adminUrl, String proxyUrl) {
        this.adminUrl = stripTrailingSlash(adminUrl);
        this.proxyUrl = stripTrailingSlash(proxyUrl);
    }

    Optional<UpstreamView> findUpstream(String name) throws Exception {
        Response response = admin("GET", "/upstreams/" + E2EHttp.enc(name), null);
        if (response.status() == 404) {
            return Optional.empty();
        }
        requireStatus("get upstream " + name, response, 200);
        JsonNode json = response.json();
        List<String> tags = new ArrayList<>();
        for (JsonNode tag : json.path("tags")) {
            tags.add(tag.asText());
        }
        return Optional.of(
                new UpstreamView(json.path("id").asText(""), json.path("name").asText(name), tags));
    }

    Map<String, TargetView> targets(String upstream) throws Exception {
        Response response = admin("GET", "/upstreams/" + E2EHttp.enc(upstream) + "/targets?size=1000", null);
        if (response.status() == 404) {
            return Map.of();
        }
        requireStatus("list targets " + upstream, response, 200);
        Map<String, TargetView> targets = new LinkedHashMap<>();
        for (JsonNode node : response.json().path("data")) {
            String target = node.path("target").asText("");
            String id = node.path("id").asText("");
            int weight = node.path("weight").asInt();
            if (!target.isEmpty()) {
                targets.put(
                        TargetAddresses.normalize(target),
                        new TargetView(id, TargetAddresses.normalize(target), weight));
            }
        }
        return targets;
    }

    Map<String, Integer> targetWeights(String upstream) throws Exception {
        Map<String, Integer> weights = new LinkedHashMap<>();
        targets(upstream).forEach((key, value) -> weights.put(key, value.weight()));
        return weights;
    }

    void createUpstreamDirect(String name, List<String> tags) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("name", name);
        if (tags != null && !tags.isEmpty()) {
            body.put("tags", tags);
        }
        Response response = admin("POST", "/upstreams", JsonCodec.write(body));
        requireStatus("create upstream " + name, response, 201);
    }

    void addTargetDirect(String upstream, String target, int weight) throws Exception {
        Map<String, Object> body = Map.of("target", target, "weight", weight);
        Response response = admin("POST", "/upstreams/" + E2EHttp.enc(upstream) + "/targets", JsonCodec.write(body));
        requireStatus("add target " + target, response, 201);
    }

    void deleteTargetDirect(String upstream, String targetId) throws Exception {
        Response response =
                admin("DELETE", "/upstreams/" + E2EHttp.enc(upstream) + "/targets/" + E2EHttp.enc(targetId), null);
        requireAnyStatus("delete target " + targetId, response, 204, 200);
    }

    void createRouteForUpstream(String routeName, String path, String upstreamName) throws Exception {
        String serviceName = routeName + "-svc";
        Response service = admin(
                "POST", "/services", JsonCodec.write(Map.of("name", serviceName, "host", upstreamName, "port", 80)));
        requireAnyStatus("create service " + serviceName, service, 201, 409);
        Response route = admin(
                "POST",
                "/routes",
                JsonCodec.write(Map.of(
                        "name", routeName,
                        "paths", List.of(path),
                        "service", Map.of("name", serviceName))));
        requireAnyStatus("create route " + routeName, route, 201, 409);
    }

    void deleteRouteAndService(String routeName) throws Exception {
        admin("DELETE", "/routes/" + E2EHttp.enc(routeName), null);
        admin("DELETE", "/services/" + E2EHttp.enc(routeName + "-svc"), null);
    }

    void deleteUpstream(String name) throws Exception {
        admin("DELETE", "/upstreams/" + E2EHttp.enc(name), null);
    }

    String proxyGet(String path) throws Exception {
        HttpResponse<String> response = E2EHttp.get(proxyUrl + path);
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "Kong proxy GET " + path + " returned " + response.statusCode() + ": " + response.body());
        }
        return response.body();
    }

    private Response admin(String method, String path, String body) throws Exception {
        HttpResponse<String> response =
                E2EHttp.send(method, adminUrl + path, body, body == null ? null : "application/json", Map.of());
        return new Response(response.statusCode(), response.body());
    }

    private static void requireStatus(String action, Response response, int expected) {
        if (response.status() != expected) {
            throw new IllegalStateException(
                    action + " expected HTTP " + expected + " but got " + response.status() + " " + response.body());
        }
    }

    private static void requireAnyStatus(String action, Response response, int... expected) {
        for (int status : expected) {
            if (response.status() == status) {
                return;
            }
        }
        throw new IllegalStateException(action + " expected one of " + java.util.Arrays.toString(expected) + " but got "
                + response.status() + " " + response.body());
    }

    private static String stripTrailingSlash(String value) {
        String result = value;
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    record UpstreamView(String id, String name, List<String> tags) {}

    record TargetView(String id, String target, int weight) {}

    private record Response(int status, String body) {
        JsonNode json() {
            return E2EHttp.json(body);
        }
    }
}
