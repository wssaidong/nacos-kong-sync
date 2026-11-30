package io.github.wssaidong.nacossync.registry;

import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.net.HttpClients;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * Nacos 主端口的低层 HTTP:多地址依次切换(一个连不上换下一个),
 * 不带请求体的 GET 不加 Content-Type。状态码原样返回,不在这里判断。
 */
public final class NacosHttp {

    private static final Logger LOGGER = LoggerFactory.getLogger(NacosHttp.class);

    private final Registry registry;
    private final List<RestClient> clients;

    public NacosHttp(Registry registry) {
        this.registry = registry;
        this.clients = buildClients(registry);
    }

    private static List<RestClient> buildClients(Registry registry) {
        var jdkClient = HttpClients.create(registry.timeoutSec(), registry.tlsInsecureSkipVerify());
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(jdkClient);
        List<RestClient> built = new ArrayList<>();
        for (String address : registry.addresses()) {
            built.add(RestClient.builder()
                    .baseUrl(schemePlus(address) + registry.contextPath())
                    .requestFactory(factory)
                    .build());
        }
        return built;
    }

    private static String schemePlus(String address) {
        if (address.startsWith("http://") || address.startsWith("https://")) {
            return address;
        }
        return "http://" + address;
    }

    /** GET:失败换下一个地址,全部失败抛 NacosRequestException。token 放请求头 accessToken。 */
    public NacosHttpResult get(String path, Map<String, String> query, String token) {
        RuntimeException last = null;
        for (int i = 0; i < clients.size(); i++) {
            try {
                return clients.get(i)
                        .get()
                        .uri(builder -> {
                            builder.path(path);
                            query.forEach(builder::queryParam);
                            return builder.build();
                        })
                        .headers(headers -> applyToken(headers, token))
                        .exchange((request, response) -> {
                            try (var stream = response.getBody()) {
                                return new NacosHttpResult(
                                        response.getStatusCode().value(),
                                        stream == null
                                                ? ""
                                                : new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                            }
                        });
            } catch (ResourceAccessException e) {
                LOGGER.warn("registry [{}] address #{} unreachable, trying next", registry.name(), i + 1);
                last = e;
            }
        }
        throw new NacosRequestException(
                "registry [" + registry.name() + "] all " + clients.size() + " addresses failed", last);
    }

    /** 登录用:表单参数 POST。 */
    public NacosHttpResult postForm(String path, Map<String, String> form) {
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        form.forEach(body::add);
        RuntimeException last = null;
        for (int i = 0; i < clients.size(); i++) {
            try {
                return clients.get(i)
                        .post()
                        .uri(path)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .body(body)
                        .exchange((request, response) -> {
                            try (var stream = response.getBody()) {
                                return new NacosHttpResult(
                                        response.getStatusCode().value(),
                                        stream == null
                                                ? ""
                                                : new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                            }
                        });
            } catch (ResourceAccessException e) {
                LOGGER.warn("registry [{}] address #{} unreachable, trying next", registry.name(), i + 1);
                last = e;
            }
        }
        throw new NacosRequestException(
                "registry [" + registry.name() + "] all " + clients.size() + " addresses failed", last);
    }

    private static void applyToken(HttpHeaders headers, String token) {
        if (token != null && !token.isEmpty()) {
            headers.set("accessToken", token);
        }
    }
}
