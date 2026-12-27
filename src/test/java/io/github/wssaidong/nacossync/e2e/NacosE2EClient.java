package io.github.wssaidong.nacossync.e2e;

import java.net.http.HttpResponse;
import java.util.LinkedHashMap;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * 直接调用真实 Nacos OpenAPI 注册/修改/注销实例与建服务。
 * 2.5.5 用 v1 表单接口;3.3.1 用 v3 client 表单接口(带 accessToken)。
 */
final class NacosE2EClient {

    private final String baseUrl;
    private final boolean v3;
    private final String username;
    private final String password;
    private volatile String token;

    private NacosE2EClient(String baseUrl, boolean v3, String username, String password) {
        this.baseUrl = baseUrl;
        this.v3 = v3;
        this.username = username;
        this.password = password;
    }

    static NacosE2EClient nacos255(E2EStack stack) {
        return new NacosE2EClient(stack.nacos255BaseUrl(), false, null, null);
    }

    static NacosE2EClient nacos331(E2EStack stack) {
        return new NacosE2EClient(stack.nacos331BaseUrl(), true, E2EStack.NACOS3_USER, E2EStack.NACOS3_PASSWORD);
    }

    void register(
            String service,
            String group,
            String namespace,
            String ip,
            int port,
            double weight,
            boolean healthy,
            boolean enabled,
            boolean ephemeral)
            throws Exception {
        register(service, group, namespace, ip, port, weight, healthy, enabled, ephemeral, Map.of());
    }

    void register(
            String service,
            String group,
            String namespace,
            String ip,
            int port,
            double weight,
            boolean healthy,
            boolean enabled,
            boolean ephemeral,
            Map<String, String> metadata)
            throws Exception {
        Map<String, String> form =
                instanceForm(service, group, namespace, ip, port, weight, healthy, enabled, ephemeral);
        if (!metadata.isEmpty()) {
            form.put("metadata", io.github.wssaidong.nacossync.json.JsonCodec.write(metadata));
        }
        HttpResponse<String> response = v3
                ? E2EHttp.postForm(baseUrl + "/nacos/v3/client/ns/instance", form, headers())
                : E2EHttp.postForm(baseUrl + "/nacos/v1/ns/instance", form, Map.of());
        assertOk("register " + service, response);
    }

    void update(
            String service,
            String group,
            String namespace,
            String ip,
            int port,
            double weight,
            boolean healthy,
            boolean enabled,
            boolean ephemeral)
            throws Exception {
        Map<String, String> form =
                instanceForm(service, group, namespace, ip, port, weight, healthy, enabled, ephemeral);
        HttpResponse<String> response;
        if (v3) {
            response = E2EHttp.putForm(baseUrl + "/nacos/v3/client/ns/instance", form, headers());
            if (response.statusCode() == 501 || response.statusCode() == 405) {
                // Nacos 3.3.1 的 v3 client 更新接口未实现;同地址重新注册会覆盖非临时实例字段
                response = E2EHttp.postForm(baseUrl + "/nacos/v3/client/ns/instance", form, headers());
            }
        } else {
            response = E2EHttp.putForm(baseUrl + "/nacos/v1/ns/instance", form, Map.of());
        }
        assertOk("update " + service, response);
    }

    void deregister(String service, String group, String namespace, String ip, int port, boolean ephemeral)
            throws Exception {
        Map<String, String> query = new LinkedHashMap<>();
        query.put("serviceName", service);
        query.put("groupName", group);
        query.put("namespaceId", namespace);
        query.put("ip", ip);
        query.put("port", String.valueOf(port));
        query.put("ephemeral", String.valueOf(ephemeral));
        String path = v3 ? "/nacos/v3/client/ns/instance" : "/nacos/v1/ns/instance";
        HttpResponse<String> response =
                E2EHttp.delete(baseUrl + path + "?" + E2EHttp.encodeForm(query), v3 ? headers() : Map.of());
        assertOk("deregister " + service, response);
    }

    /** 查询指定实例是否仍注册在服务上(仅 v1;用于注册前幂等等待)。 */
    boolean hasInstance(String service, String group, String namespace, String ip, int port) throws Exception {
        if (v3) {
            throw new UnsupportedOperationException("instance list is only used against Nacos 2.x in tests");
        }
        Map<String, String> query = new LinkedHashMap<>();
        query.put("serviceName", service);
        query.put("groupName", group);
        query.put("namespaceId", namespace);
        query.put("healthyOnly", "false");
        HttpResponse<String> response =
                E2EHttp.get(baseUrl + "/nacos/v1/ns/instance/list?" + E2EHttp.encodeForm(query), Map.of());
        assertOk("list instances of " + service, response);
        JsonNode hosts = E2EHttp.json(response.body()).path("hosts");
        for (JsonNode host : hosts) {
            if (ip.equals(host.path("ip").asText()) && host.path("port").asInt() == port) {
                return true;
            }
        }
        return false;
    }

    void createService(String service, String group, String namespace, double protectThreshold) throws Exception {
        if (v3) {
            throw new UnsupportedOperationException("v3 service creation is not used in this test");
        }
        Map<String, String> form = new LinkedHashMap<>();
        form.put("serviceName", service);
        form.put("groupName", group);
        form.put("namespaceId", namespace);
        form.put("protectThreshold", String.valueOf(protectThreshold));
        HttpResponse<String> response = E2EHttp.postForm(baseUrl + "/nacos/v1/ns/service", form, Map.of());
        assertOk("create service " + service, response);
    }

    String token() throws Exception {
        if (!v3) {
            return null;
        }
        String current = token;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (token != null) {
                return token;
            }
            Map<String, String> form = Map.of("username", username, "password", password);
            HttpResponse<String> response = E2EHttp.postForm(baseUrl + "/nacos/v3/auth/user/login", form, Map.of());
            if (response.statusCode() != 200) {
                response = E2EHttp.postForm(baseUrl + "/nacos/v1/auth/users/login", form, Map.of());
            }
            if (response.statusCode() != 200) {
                throw new IllegalStateException(
                        "Nacos 3 login failed: " + response.statusCode() + " " + response.body());
            }
            JsonNode body = E2EHttp.json(response.body());
            String accessToken = body.path("accessToken").asText("");
            if (accessToken.isBlank()) {
                throw new IllegalStateException("Nacos 3 login returned no accessToken");
            }
            token = accessToken;
            return token;
        }
    }

    private Map<String, String> headers() throws Exception {
        return Map.of("accessToken", token());
    }

    private static Map<String, String> instanceForm(
            String service,
            String group,
            String namespace,
            String ip,
            int port,
            double weight,
            boolean healthy,
            boolean enabled,
            boolean ephemeral) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("serviceName", service);
        form.put("groupName", group);
        form.put("namespaceId", namespace);
        form.put("ip", ip);
        form.put("port", String.valueOf(port));
        form.put("weight", String.valueOf(weight));
        form.put("healthy", String.valueOf(healthy));
        form.put("enabled", String.valueOf(enabled));
        form.put("ephemeral", String.valueOf(ephemeral));
        return form;
    }

    private static void assertOk(String action, HttpResponse<String> response) {
        if (response.statusCode() != 200) {
            throw new IllegalStateException(
                    "Nacos " + action + " failed: HTTP " + response.statusCode() + " " + response.body());
        }
        String body = response.body() == null ? "" : response.body().trim();
        if (body.startsWith("{")) {
            JsonNode json = E2EHttp.json(body);
            if (json.has("code") && json.path("code").asInt() != 0) {
                throw new IllegalStateException("Nacos " + action + " failed: " + body);
            }
        } else if (!body.equalsIgnoreCase("ok") && !body.isEmpty()) {
            throw new IllegalStateException("Nacos " + action + " returned unexpected body: " + body);
        }
    }
}
