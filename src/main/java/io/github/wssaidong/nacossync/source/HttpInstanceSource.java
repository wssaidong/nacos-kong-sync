package io.github.wssaidong.nacossync.source;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.net.HttpClients;
import io.github.wssaidong.nacossync.registry.NacosRequestException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;

/**
 * 通用 HTTP 实例来源(issue 13,type=http):外部管控面暴露两个只读端点,
 * GET {base}/instances?service= 返回实例列表,GET {base}/services 返回服务列表。
 * 变化通知走 POST /api/v1/registries/{name}/notify(webhook 只触发对账,数据仍现拉),
 * 周期轮询由 Registry 的 poll_interval_sec 驱动。
 */
public final class HttpInstanceSource implements io.github.wssaidong.nacossync.sync.InstanceSource {

    private final String baseUrl;
    private final java.net.http.HttpClient client;
    private final int timeoutSec;

    public HttpInstanceSource(Registry registry) {
        this.baseUrl = (schemePlus(registry.addresses().get(0)) + registry.contextPath()).replaceAll("/+$", "");
        this.timeoutSec = registry.timeoutSec() <= 0 ? 10 : registry.timeoutSec();
        this.client = HttpClients.create(registry.timeoutSec(), registry.tlsInsecureSkipVerify());
    }

    private static String schemePlus(String address) {
        if (address.startsWith("http://") || address.startsWith("https://")) {
            return address;
        }
        return "http://" + address;
    }

    @Override
    public void watch(String service, Consumer<String> changed) {
        // 数据靠轮询与 webhook 触发对账,没有常驻订阅
    }

    @Override
    public List<Instance> listInstances(String service) {
        String body = get("/instances?service=" + URLEncoder.encode(service, StandardCharsets.UTF_8));
        return InstanceJson.parseInstances(body);
    }

    @Override
    public List<String> listServices() {
        return InstanceJson.parseServices(get("/services"));
    }

    private String get(String path) {
        java.net.http.HttpRequest request = java.net.http.HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(timeoutSec))
                .GET()
                .build();
        java.net.http.HttpResponse<String> response;
        try {
            response = client.send(request, java.net.http.HttpResponse.BodyHandlers.ofString());
        } catch (java.io.IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new NacosRequestException("instance source request failed: " + e.getMessage(), e);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new NacosRequestException("instance source returned HTTP " + response.statusCode());
        }
        return response.body();
    }

    @Override
    public void close() {}
}
