package io.github.wssaidong.nacossync.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.json.JsonCodec;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 两套实例列表接口的请求参数与解析、登录与 403 重登录、地址切换、凭据缺失不发请求。
 */
class NacosInstanceSourceTest {

    private MockWebServer server;
    private NacosCredentials credentials;

    @BeforeEach
    void startServer() throws IOException {
        server = new MockWebServer();
        server.start();
        credentials =
                new NacosCredentials(new SecretLookup(name -> "password-value".equals(name) ? "pw" : null, () -> null));
    }

    @AfterEach
    void stopServer() throws IOException {
        server.shutdown();
    }

    private Registry registry(String version, List<String> addresses, String username) {
        return new Registry(
                "reg-a",
                addresses,
                version,
                RegistryTransport.AUTO,
                10,
                username,
                username == null ? null : "password-value",
                "/nacos",
                5,
                false);
    }

    private NacosInstanceSource source(Registry registry) {
        return new NacosInstanceSource(registry, "public", "DEFAULT_GROUP", credentials, null);
    }

    @Test
    void v1ListSendsGroupedServiceNameAndNoOptionalParams() throws Exception {
        server.enqueue(
                new MockResponse()
                        .setBody(
                                "{\"hosts\":[{\"ip\":\"10.0.0.1\",\"port\":8001,\"weight\":2.0,\"healthy\":true,\"enabled\":true},"
                                        + "{\"ip\":\"10.0.0.2\",\"port\":8002,\"weight\":1.0,\"healthy\":false,\"enabled\":true}]}"));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), null))) {
            List<Instance> instances = ignore.listInstances("demo-svc");
            assertThat(instances).hasSize(2);
            assertThat(instances.get(0)).isEqualTo(new Instance("10.0.0.1", 8001, 2.0, true, true));
            assertThat(instances.get(1)).isEqualTo(new Instance("10.0.0.2", 8002, 1.0, false, true));
        }
        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("GET");
        // @ 在 query 里是合法字符,Spring 不转码;Nacos 官方 SDK 同样发原始 @@
        assertThat(request.getPath())
                .isEqualTo("/nacos/v1/ns/instance/list?namespaceId=public&serviceName=DEFAULT_GROUP@@demo-svc");
        assertThat(request.getHeader("Content-Type")).isNull();
        assertThat(request.getHeader("accessToken")).isNull();
    }

    @Test
    void v3ListUsesPureServiceNameWithGroupParam() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"code\":0,\"message\":\"success\",\"data\":["
                        + "{\"ip\":\"fe80::1\",\"port\":9000,\"weight\":1.5,\"healthy\":true,\"enabled\":true}]}"));
        try (NacosInstanceSource ignore = source(registry("3.x", List.of(address()), null))) {
            List<Instance> instances = ignore.listInstances("demo-svc");
            assertThat(instances).containsExactly(new Instance("fe80::1", 9000, 1.5, true, true));
        }
        RecordedRequest request = server.takeRequest();
        assertThat(request.getPath()).startsWith("/nacos/v3/client/ns/instance/list?");
        assertThat(request.getPath()).contains("groupName=DEFAULT_GROUP");
        assertThat(request.getPath()).contains("serviceName=demo-svc");
        assertThat(request.getPath()).doesNotContain("%40%40");
        assertThat(request.getPath()).doesNotContain("udpPort");
        assertThat(request.getPath()).doesNotContain("healthyOnly");
    }

    @Test
    void v3NonZeroCodeIsAnError() {
        server.enqueue(new MockResponse().setBody("{\"code\":30000,\"message\":\"server error\",\"data\":null}"));
        try (NacosInstanceSource ignore = source(registry("3.x", List.of(address()), null))) {
            assertThatThrownBy(() -> ignore.listInstances("demo-svc"))
                    .isInstanceOf(NacosRequestException.class)
                    .hasMessageContaining("30000");
        }
    }

    @Test
    void loginHappensOnceAndTokenReused() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"accessToken\":\"tok-first\",\"tokenTtl\":18000}"));
        server.enqueue(new MockResponse().setBody("{\"hosts\":[]}"));
        server.enqueue(new MockResponse().setBody("{\"hosts\":[]}"));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), "probe-user"))) {
            ignore.listInstances("demo-svc");
            ignore.listInstances("demo-svc");
        }
        RecordedRequest login = server.takeRequest();
        assertThat(login.getMethod()).isEqualTo("POST");
        assertThat(login.getPath()).isEqualTo("/nacos/v1/auth/users/login");
        assertThat(login.getHeader("Content-Type")).contains("application/x-www-form-urlencoded");
        assertThat(login.getBody().readUtf8()).contains("username=probe-user").contains("password=pw");
        RecordedRequest first = server.takeRequest();
        assertThat(first.getHeader("accessToken")).isEqualTo("tok-first");
        RecordedRequest second = server.takeRequest();
        assertThat(second.getHeader("accessToken")).isEqualTo("tok-first");
        assertThat(server.getRequestCount()).isEqualTo(3);
    }

    @Test
    void reloginsOnceOn403ThenSucceeds() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"accessToken\":\"tok-stale\"}"));
        server.enqueue(new MockResponse().setResponseCode(403).setBody("{\"message\":\"token invalid\"}"));
        server.enqueue(new MockResponse().setBody("{\"accessToken\":\"tok-fresh\"}"));
        server.enqueue(new MockResponse().setBody("{\"hosts\":[]}"));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), "probe-user"))) {
            assertThat(ignore.listInstances("demo-svc")).isEmpty();
        }
        assertThat(server.getRequestCount()).isEqualTo(4);
        RecordedRequest relogin = server.takeRequest();
        server.takeRequest();
        server.takeRequest();
        RecordedRequest retry = server.takeRequest();
        assertThat(relogin.getHeader("accessToken")).isNull();
        assertThat(retry.getHeader("accessToken")).isEqualTo("tok-fresh");
    }

    @Test
    void double403FailsWithoutLeakingToken() {
        server.enqueue(new MockResponse().setBody("{\"accessToken\":\"tok-secret\"}"));
        server.enqueue(new MockResponse().setResponseCode(403).setBody("{\"message\":\"token invalid\"}"));
        server.enqueue(new MockResponse().setResponseCode(403).setBody("{\"message\":\"token invalid\"}"));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), "probe-user"))) {
            assertThatThrownBy(() -> ignore.listInstances("demo-svc"))
                    .isInstanceOf(NacosRequestException.class)
                    .hasMessageNotContaining("tok-secret");
        }
    }

    @Test
    void unknownVersionFailsBeforeAnyRequest() {
        try (NacosInstanceSource ignore = source(registry(null, List.of(address()), null))) {
            assertThatThrownBy(() -> ignore.listInstances("demo-svc"))
                    .isInstanceOf(NacosRequestException.class)
                    .hasMessageContaining("version");
        }
        assertThat(server.getRequestCount()).isEqualTo(0);
    }

    @Test
    void missingCredentialsFailBeforeAnyRequest() {
        NacosCredentials missing = new NacosCredentials(new SecretLookup(name -> null, () -> null));
        Registry registry = registry("2.x", List.of(address()), "probe-user");
        try (NacosInstanceSource ignore = new NacosInstanceSource(registry, "public", "DEFAULT_GROUP", missing, null)) {
            assertThatThrownBy(() -> ignore.listInstances("demo-svc"))
                    .isInstanceOf(NacosRequestException.class)
                    .hasMessageContaining("credentials");
        }
        assertThat(server.getRequestCount()).isEqualTo(0);
    }

    @Test
    void unreachableFirstAddressFallsOverToNext() throws Exception {
        MockWebServer dead = new MockWebServer();
        dead.start();
        int deadPort = dead.getPort();
        dead.shutdown();
        server.enqueue(new MockResponse().setBody("{\"hosts\":[]}"));
        Registry registry = registry("2.x", List.of("127.0.0.1:" + deadPort, address()), null);
        try (NacosInstanceSource ignore = source(registry)) {
            assertThat(ignore.listInstances("demo-svc")).isEmpty();
        }
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void v1ServiceListPaginatesByFifty() throws Exception {
        List<String> page1 = new ArrayList<>();
        for (int i = 1; i <= 50; i++) {
            page1.add("svc-" + i);
        }
        server.enqueue(new MockResponse().setBody(JsonCodec.write(Map.of("count", 51, "doms", page1))));
        server.enqueue(new MockResponse().setBody(JsonCodec.write(Map.of("count", 51, "doms", List.of("svc-51")))));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), null))) {
            List<String> services = ignore.listServices();
            assertThat(services).hasSize(51).contains("svc-1", "svc-50", "svc-51");
        }
        RecordedRequest first = server.takeRequest();
        assertThat(first.getPath()).startsWith("/nacos/v1/ns/service/list?");
        assertThat(first.getPath())
                .contains("namespaceId=public")
                .contains("groupName=DEFAULT_GROUP")
                .contains("pageNo=1")
                .contains("pageSize=50");
        RecordedRequest second = server.takeRequest();
        assertThat(second.getPath()).contains("pageNo=2");
    }

    @Test
    void v3ServiceListUsesAdminEndpointWithToken() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"accessToken\":\"tok-v3\"}"));
        server.enqueue(new MockResponse()
                .setBody("{\"code\":0,\"message\":\"success\",\"data\":{"
                        + "\"pageItems\":[{\"name\":\"svc-a\"},{\"serviceName\":\"svc-b\"}],\"totalCount\":2}}"));
        try (NacosInstanceSource ignore = source(registry("3.x", List.of(address()), "probe-user"))) {
            assertThat(ignore.listServices()).containsExactly("svc-a", "svc-b");
        }
        assertThat(server.takeRequest().getPath()).isEqualTo("/nacos/v1/auth/users/login");
        RecordedRequest list = server.takeRequest();
        assertThat(list.getPath()).startsWith("/nacos/v3/admin/ns/service/list?");
        assertThat(list.getPath())
                .contains("namespaceId=public")
                .contains("groupNameParam=DEFAULT_GROUP")
                .contains("pageNo=1")
                .contains("pageSize=50");
        assertThat(list.getHeader("accessToken")).isEqualTo("tok-v3");
    }

    @Test
    void serviceListReloginsOn403AndRejectsBadStatusOrCode() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"accessToken\":\"old\"}"));
        server.enqueue(new MockResponse().setResponseCode(403));
        server.enqueue(new MockResponse().setBody("{\"accessToken\":\"fresh\"}"));
        server.enqueue(new MockResponse().setBody("{\"count\":1,\"doms\":[\"svc-a\"]}"));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), "probe-user"))) {
            assertThat(ignore.listServices()).containsExactly("svc-a");
        }
        server.enqueue(new MockResponse().setResponseCode(500));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), null))) {
            assertThatThrownBy(ignore::listServices)
                    .isInstanceOf(NacosRequestException.class)
                    .hasMessageContaining("500");
        }
        server.enqueue(new MockResponse().setBody("{\"code\":30000,\"message\":\"bad\"}"));
        try (NacosInstanceSource ignore = source(registry("3.x", List.of(address()), null))) {
            assertThatThrownBy(ignore::listServices)
                    .isInstanceOf(NacosRequestException.class)
                    .hasMessageContaining("30000");
        }
    }

    @Test
    void instanceMetadataIsParsedAndUnwatchIsSafe() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"hosts\":[{\"ip\":\"10.0.0.1\",\"port\":8001,\"weight\":1,"
                        + "\"healthy\":true,\"enabled\":true,"
                        + "\"metadata\":{\"register-resource\":\"mcp-bridge\",\"protocol\":\"http\"}}]}"));
        try (NacosInstanceSource ignore = source(registry("2.x", List.of(address()), null))) {
            List<Instance> instances = ignore.listInstances("demo-svc");
            assertThat(instances).hasSize(1);
            assertThat(instances.get(0).metadata())
                    .containsEntry("register-resource", "mcp-bridge")
                    .containsEntry("protocol", "http");
            ignore.unwatch("demo-svc");
        }
    }

    private String address() {
        return server.getHostName() + ":" + server.getPort();
    }
}
