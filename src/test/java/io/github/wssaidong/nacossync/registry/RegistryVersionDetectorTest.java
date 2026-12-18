package io.github.wssaidong.nacossync.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import java.io.IOException;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 版本探测三步:200 或 403 都是 3.x;404 再试 v2,200 或 403 都是 2.x;再 404 按 1.x。
 */
class RegistryVersionDetectorTest {

    private MockWebServer server;
    private RegistryVersionDetector detector;

    @BeforeEach
    void start() throws IOException {
        server = new MockWebServer();
        server.start();
        detector = new RegistryVersionDetector();
    }

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    private Registry registry() {
        return new Registry(
                "reg-a",
                List.of(server.getHostName() + ":" + server.getPort()),
                null,
                RegistryTransport.AUTO,
                10,
                null,
                null,
                "/nacos",
                5,
                false);
    }

    @Test
    void v3AnswerMeans3x() throws Exception {
        server.enqueue(
                new MockResponse().setResponseCode(403).setBody("{\"code\":10001,\"message\":\"access denied\"}"));
        assertThat(detector.detect(registry())).isEqualTo("3.x");
        assertThat(server.getRequestCount()).isEqualTo(1);
        assertThat(server.takeRequest().getPath()).startsWith("/nacos/v3/client/ns/instance/list");
    }

    @Test
    void v3AvailableMeans3x() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"code\":0,\"data\":[]}"));
        assertThat(detector.detect(registry())).isEqualTo("3.x");
    }

    @Test
    void v2AnswerMeans2x() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setResponseCode(403).setBody("{\"code\":10001}"));
        assertThat(detector.detect(registry())).isEqualTo("2.x");
        assertThat(server.getRequestCount()).isEqualTo(2);
        assertThat(server.takeRequest().getPath()).startsWith("/nacos/v3/client/ns/instance/list");
        assertThat(server.takeRequest().getPath()).startsWith("/nacos/v2/ns/instance/list");
    }

    @Test
    void v2AvailableMeans2x() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setBody("{\"code\":0,\"data\":{}}"));
        assertThat(detector.detect(registry())).isEqualTo("2.x");
    }

    @Test
    void both404Means1x() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThat(detector.detect(registry())).isEqualTo("1.x");
    }

    @Test
    void unexpectedV3StatusIsAnErrorNot3x() {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("{\"message\":\"boom\"}"));
        assertThatThrownBy(() -> detector.detect(registry()))
                .isInstanceOf(NacosRequestException.class)
                .hasMessageContaining("500");
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void unexpectedV2StatusIsAnErrorNot2x() {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setResponseCode(500).setBody("{\"message\":\"boom\"}"));
        assertThatThrownBy(() -> detector.detect(registry()))
                .isInstanceOf(NacosRequestException.class)
                .hasMessageContaining("500");
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void unreachableAddressThrows() throws Exception {
        MockWebServer dead = new MockWebServer();
        dead.start();
        int deadPort = dead.getPort();
        dead.shutdown();
        Registry registry = new Registry(
                "reg-a",
                List.of("127.0.0.1:" + deadPort),
                null,
                RegistryTransport.AUTO,
                10,
                null,
                null,
                "/nacos",
                5,
                false);
        assertThatThrownBy(() -> detector.detect(registry)).isInstanceOf(NacosRequestException.class);
    }
}
