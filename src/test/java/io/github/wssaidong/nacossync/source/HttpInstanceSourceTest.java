package io.github.wssaidong.nacossync.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.registry.NacosRequestException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class HttpInstanceSourceTest {

    private MockWebServer server;

    @BeforeEach
    void start() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    private HttpInstanceSource source() {
        Registry registry = new Registry(
                "reg-http",
                "http",
                List.of(server.url("/").toString()),
                null,
                RegistryTransport.AUTO,
                10,
                null,
                null,
                "/",
                5,
                false,
                null);
        return new HttpInstanceSource(registry);
    }

    @Test
    void parsesWrappedAndBareInstanceLists() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"instances\":[{\"ip\":\"10.0.0.1\",\"port\":8001,\"weight\":2.5,\"healthy\":false,"
                        + "\"enabled\":true,\"clusterName\":\"c1\",\"metadata\":{\"ver\":\"1\"}}]}"));
        try (HttpInstanceSource source = source()) {
            List<Instance> wrapped = source.listInstances("demo-svc");
            assertThat(wrapped)
                    .containsExactly(new Instance("10.0.0.1", 8001, 2.5, false, true, "c1", Map.of("ver", "1")));

            server.enqueue(new MockResponse().setBody("[{\"ip\":\"10.0.0.2\",\"port\":8002}]"));
            List<Instance> bare = source.listInstances("demo-svc");
            assertThat(bare).containsExactly(new Instance("10.0.0.2", 8002, 1.0, true, true));
        }
        RecordedRequests requests = new RecordedRequests(server);
        assertThat(requests.paths().get(0)).isEqualTo("/instances?service=demo-svc");
    }

    @Test
    void parsesWrappedAndBareServiceLists() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"services\":[\"svc-a\",\"svc-b\"]}"));
        server.enqueue(new MockResponse().setBody("[\"svc-c\"]"));
        try (HttpInstanceSource source = source()) {
            assertThat(source.listServices()).containsExactly("svc-a", "svc-b");
            assertThat(source.listServices()).containsExactly("svc-c");
        }
    }

    @Test
    void skipsIncompleteEntriesAndHttpErrorsSurface() throws Exception {
        server.enqueue(
                new MockResponse()
                        .setBody(
                                "[{\"port\":8001},{\"ip\":\"10.0.0.9\",\"port\":8009,\"weight\":0,\"healthy\":true,\"enabled\":true}]"));
        try (HttpInstanceSource source = source()) {
            assertThat(source.listInstances("s")).hasSize(1);

            server.enqueue(new MockResponse().setResponseCode(503));
            assertThatThrownBy(() -> source.listInstances("s")).isInstanceOf(NacosRequestException.class);
        }
    }

    private static final class RecordedRequests {
        private final List<String> paths = new java.util.ArrayList<>();

        RecordedRequests(MockWebServer server) throws Exception {
            while (true) {
                okhttp3.mockwebserver.RecordedRequest request =
                        server.takeRequest(50, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (request == null) {
                    return;
                }
                paths.add(request.getPath());
            }
        }

        List<String> paths() {
            return paths;
        }
    }
}
