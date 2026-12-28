package io.github.wssaidong.nacossync.api;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.json.JsonCodec;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import tools.jackson.databind.JsonNode;

/**
 * 管理 API / 同步链路测试用的 Kong 与 Nacos 假服务。
 */
final class TestBackends {

    private TestBackends() {}

    static final class FakeKong {
        private final MockWebServer server = new MockWebServer();
        private final Map<String, List<String>> upstreamTags = new ConcurrentHashMap<>();
        private final Map<String, Map<String, TargetEntry>> targets = new ConcurrentHashMap<>();
        private final Map<String, String> serviceHosts = new ConcurrentHashMap<>();
        private final List<String> operations = new CopyOnWriteArrayList<>();
        private final AtomicInteger sequence = new AtomicInteger();
        private volatile String version = "3.9.2";
        private volatile boolean failRoot;
        private volatile boolean failAllTargetDeletes;
        private volatile String workspace;

        void start() throws IOException {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return handle(request);
                }
            });
            server.start();
        }

        void stop() throws IOException {
            server.shutdown();
        }

        String url() {
            String value = server.url("/").toString();
            return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        }

        void setWorkspace(String workspace) {
            this.workspace = workspace;
        }

        void setVersion(String version) {
            this.version = version;
        }

        void setFailRoot(boolean failRoot) {
            this.failRoot = failRoot;
        }

        void setFailAllTargetDeletes(boolean failAllTargetDeletes) {
            this.failAllTargetDeletes = failAllTargetDeletes;
        }

        void addUpstream(String name, List<String> tags) {
            upstreamTags.put(name, new CopyOnWriteArrayList<>(tags));
        }

        void addService(String name, String host) {
            serviceHosts.put(name, host);
        }

        boolean hasUpstream(String name) {
            return upstreamTags.containsKey(name);
        }

        List<String> tagsOf(String name) {
            return upstreamTags.getOrDefault(name, List.of());
        }

        List<String> operations() {
            return List.copyOf(operations);
        }

        void addTargetDirect(String upstream, String target, int weight) {
            upstreamTags.putIfAbsent(upstream, new CopyOnWriteArrayList<>());
            targets.computeIfAbsent(upstream, k -> new LinkedHashMap<>())
                    .put(
                            "seed-" + sequence.incrementAndGet(),
                            new TargetEntry("seed-" + sequence.get(), target, weight));
        }

        Map<String, TargetEntry> targetsOf(String upstream) {
            return targets.getOrDefault(upstream, Map.of());
        }

        @SuppressWarnings("IllegalCatch")
        private MockResponse handle(RecordedRequest request) {
            String method = request.getMethod();
            String rawPath = request.getPath();
            int query = rawPath.indexOf('?');
            String path = query < 0 ? rawPath : rawPath.substring(0, query);
            String queryString = query < 0 ? "" : rawPath.substring(query + 1);
            path = stripWorkspace(path);
            try {
                if (path.equals("/") && method.equals("GET")) {
                    if (failRoot) {
                        return new MockResponse().setResponseCode(503);
                    }
                    return json(200, Map.of("version", version));
                }
                if (path.equals("/upstreams") && method.equals("POST")) {
                    JsonNode body = JsonCodec.MAPPER.readTree(request.getBody().readUtf8());
                    String name = body.path("name").asText();
                    List<String> tags = new ArrayList<>();
                    for (JsonNode tag : body.path("tags")) {
                        tags.add(tag.asText());
                    }
                    upstreamTags.put(name, new CopyOnWriteArrayList<>(tags));
                    return json(201, Map.of("id", "u-" + name, "name", name, "tags", tags));
                }
                if (path.equals("/upstreams") && method.equals("GET")) {
                    return listUpstreams(queryString);
                }
                if (path.equals("/services") && method.equals("GET")) {
                    List<Map<String, Object>> data = new ArrayList<>();
                    for (Map.Entry<String, String> entry : serviceHosts.entrySet()) {
                        data.add(Map.of("id", "s-" + entry.getKey(), "name", entry.getKey(), "host", entry.getValue()));
                    }
                    return json(200, Map.of("data", data));
                }
                if (path.startsWith("/upstreams/")) {
                    return handleUpstream(method, path, request);
                }
                return new MockResponse().setResponseCode(404);
            } catch (RuntimeException e) {
                return new MockResponse().setResponseCode(500).setBody(e.getMessage());
            }
        }

        private MockResponse listUpstreams(String queryString) {
            String tagsParam = null;
            for (String pair : queryString.split("&")) {
                if (pair.startsWith("tags=")) {
                    tagsParam = java.net.URLDecoder.decode(pair.substring(5), java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            List<Map<String, Object>> data = new ArrayList<>();
            for (Map.Entry<String, List<String>> entry : upstreamTags.entrySet()) {
                if (tagsParam == null || entry.getValue().contains(tagsParam)) {
                    data.add(Map.of("id", "u-" + entry.getKey(), "name", entry.getKey(), "tags", entry.getValue()));
                }
            }
            return json(200, Map.of("data", data));
        }

        private String stripWorkspace(String path) {
            String prefix = workspace == null || workspace.isBlank() ? "" : "/" + workspace;
            if (prefix.isEmpty() || !(path.equals(prefix) || path.startsWith(prefix + "/"))) {
                return path;
            }
            return path.length() == prefix.length() ? "/" : path.substring(prefix.length());
        }

        private MockResponse handleUpstream(String method, String path, RecordedRequest request) {
            String[] parts = path.split("/");
            String upstream = parts.length > 2 ? parts[2] : "";
            if (parts.length == 3) {
                return handleUpstreamRoot(method, upstream, request);
            }
            if (parts.length >= 4 && parts[3].equals("targets")) {
                String id = parts.length >= 5 ? parts[4] : null;
                return handleTargets(method, upstream, id, request);
            }
            return new MockResponse().setResponseCode(404);
        }

        private MockResponse handleUpstreamRoot(String method, String upstream, RecordedRequest request) {
            if (method.equals("GET")) {
                if (!upstreamTags.containsKey(upstream)) {
                    return new MockResponse().setResponseCode(404);
                }
                return json(200, upstreamMap(upstream));
            }
            if (method.equals("PATCH")) {
                if (!upstreamTags.containsKey(upstream)) {
                    return new MockResponse().setResponseCode(404);
                }
                JsonNode body = JsonCodec.MAPPER.readTree(request.getBody().readUtf8());
                List<String> tags = new ArrayList<>();
                for (JsonNode tag : body.path("tags")) {
                    tags.add(tag.asText());
                }
                upstreamTags.put(upstream, new CopyOnWriteArrayList<>(tags));
                return json(200, upstreamMap(upstream));
            }
            if (method.equals("DELETE")) {
                if (!upstreamTags.containsKey(upstream)) {
                    return new MockResponse().setResponseCode(404);
                }
                upstreamTags.remove(upstream);
                targets.remove(upstream);
                operations.add("delete-upstream:" + upstream);
                return new MockResponse().setResponseCode(204);
            }
            return new MockResponse().setResponseCode(405);
        }

        private MockResponse handleTargets(String method, String upstream, String id, RecordedRequest request) {
            if (!upstreamTags.containsKey(upstream)) {
                return new MockResponse().setResponseCode(404);
            }
            Map<String, TargetEntry> entries = targets.computeIfAbsent(upstream, k -> new LinkedHashMap<>());
            if (id == null && method.equals("GET")) {
                List<Map<String, Object>> data = new ArrayList<>();
                for (TargetEntry entry : entries.values()) {
                    data.add(Map.of("id", entry.id(), "target", entry.target(), "weight", entry.weight()));
                }
                return json(200, Map.of("data", data));
            }
            if (id == null && method.equals("POST")) {
                JsonNode body = JsonCodec.MAPPER.readTree(request.getBody().readUtf8());
                String target = body.path("target").asText();
                int weight = body.path("weight").asInt();
                boolean duplicate =
                        entries.values().stream().anyMatch(e -> e.target().equals(target));
                if (duplicate) {
                    return new MockResponse().setResponseCode(409);
                }
                String newId = "t" + sequence.incrementAndGet();
                TargetEntry entry = new TargetEntry(newId, target, weight);
                entries.put(newId, entry);
                return json(201, Map.of("id", newId, "target", target, "weight", weight));
            }
            if (id != null && method.equals("PATCH")) {
                TargetEntry entry = entries.get(id);
                if (entry == null) {
                    return new MockResponse().setResponseCode(404);
                }
                JsonNode body = JsonCodec.MAPPER.readTree(request.getBody().readUtf8());
                int weight = body.path("weight").asInt();
                entries.put(id, new TargetEntry(id, entry.target(), weight));
                return json(200, Map.of("id", id, "target", entry.target(), "weight", weight));
            }
            if (id != null && method.equals("DELETE")) {
                if (failAllTargetDeletes) {
                    return new MockResponse().setResponseCode(500);
                }
                TargetEntry removed = entries.remove(id);
                if (removed == null) {
                    return new MockResponse().setResponseCode(404);
                }
                operations.add("delete-target:" + upstream + "/" + removed.target());
                return new MockResponse().setResponseCode(204);
            }
            return new MockResponse().setResponseCode(405);
        }

        private Map<String, Object> upstreamMap(String upstream) {
            return Map.of("id", "u-" + upstream, "name", upstream, "tags", upstreamTags.get(upstream));
        }

        private static MockResponse json(int status, Object value) {
            return new MockResponse().setResponseCode(status).setBody(JsonCodec.write(value));
        }

        record TargetEntry(String id, String target, int weight) {}
    }

    static final class FakeNacos {
        private final MockWebServer server = new MockWebServer();
        private final List<io.github.wssaidong.nacossync.domain.Instance> instances = new CopyOnWriteArrayList<>();
        private volatile String version = "2.x";
        private volatile int listStatus = 200;
        private volatile int loginStatus = 200;

        void start() throws IOException {
            server.setDispatcher(new Dispatcher() {
                @Override
                public MockResponse dispatch(RecordedRequest request) {
                    return handle(request);
                }
            });
            server.start();
        }

        void stop() throws IOException {
            server.shutdown();
        }

        String address() {
            return server.getHostName() + ":" + server.getPort();
        }

        void setVersion(String version) {
            this.version = version;
        }

        void setListStatus(int listStatus) {
            this.listStatus = listStatus;
        }

        void setLoginStatus(int loginStatus) {
            this.loginStatus = loginStatus;
        }

        void setInstances(io.github.wssaidong.nacossync.domain.Instance... values) {
            instances.clear();
            instances.addAll(List.of(values));
        }

        private MockResponse handle(RecordedRequest request) {
            String method = request.getMethod();
            String path = request.getPath();
            int query = path.indexOf('?');
            String pathOnly = query < 0 ? path : path.substring(0, query);
            if (pathOnly.equals("/nacos/v3/client/ns/instance/list")) {
                if (!version.equals("3.x")) {
                    return new MockResponse().setResponseCode(404);
                }
                if (listStatus != 200) {
                    return new MockResponse().setResponseCode(listStatus);
                }
                return json(200, Map.of("code", 0, "message", "success", "data", instanceList()));
            }
            if (pathOnly.equals("/nacos/v2/ns/instance/list")) {
                if (!version.equals("2.x")) {
                    return new MockResponse().setResponseCode(404);
                }
                return json(200, Map.of("code", 0, "message", "success", "data", Map.of()));
            }
            if (pathOnly.equals("/nacos/v1/ns/instance/list")) {
                if (listStatus != 200) {
                    return new MockResponse().setResponseCode(listStatus);
                }
                return json(200, Map.of("hosts", instanceList()));
            }
            if (pathOnly.equals("/nacos/v1/ns/service/list")) {
                return json(200, Map.of("count", 0, "doms", List.of()));
            }
            if (pathOnly.equals("/nacos/v1/auth/users/login") && method.equals("POST")) {
                if (loginStatus != 200) {
                    return new MockResponse().setResponseCode(loginStatus);
                }
                return json(200, Map.of("accessToken", "test-token"));
            }
            return new MockResponse().setResponseCode(404);
        }

        private List<Map<String, Object>> instanceList() {
            List<Map<String, Object>> list = new ArrayList<>();
            for (var instance : instances) {
                Map<String, Object> item = new java.util.HashMap<>();
                item.put("ip", instance.ip());
                item.put("port", instance.port());
                item.put("weight", instance.weight());
                item.put("healthy", instance.healthy());
                item.put("enabled", instance.enabled());
                if (instance.clusterName() != null) {
                    item.put("clusterName", instance.clusterName());
                }
                if (!instance.metadata().isEmpty()) {
                    item.put("metadata", instance.metadata());
                }
                list.add(item);
            }
            return list;
        }

        private static MockResponse json(int status, Object value) {
            return new MockResponse().setResponseCode(status).setBody(JsonCodec.write(value));
        }
    }

    static void await(Checker checker) throws Exception {
        long deadline = System.currentTimeMillis() + 5_000;
        while (System.currentTimeMillis() < deadline) {
            if (checker.ok()) {
                return;
            }
            Thread.sleep(25);
        }
        assertThat(checker.ok()).as("condition did not become true in time").isTrue();
    }

    @FunctionalInterface
    interface Checker {
        boolean ok() throws Exception;
    }
}
