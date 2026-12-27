package io.github.wssaidong.nacossync.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class NksApiClientTest {

    private MockWebServer server;
    private NksApiClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        client = new NksApiClient(server.url("/").toString().replaceAll("/$", ""), "test-key");
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    private void enqueue(String body) {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(body));
    }

    @Test
    void listSubscriptionsSendsFiltersAndUnwrapsData() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[{\"name\":\"demo\"}],\"total\":1}}");

        JsonNode data = client.listSubscriptions("k1", "r1");

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("GET");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions?kong=k1&registry=r1");
        assertThat(request.getHeader("X-API-Key")).isEqualTo("test-key");
        assertThat(data.get("items").size()).isEqualTo(1);
        assertThat(data.get("items").get(0).get("name").asText()).isEqualTo("demo");
    }

    @Test
    void listSubscriptionsWithoutFiltersOmitsQuery() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        client.listSubscriptions(null, null);

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions");
    }

    @Test
    void getSubscriptionHitsNamePath() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");

        JsonNode data = client.getSubscription("demo");

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo");
        assertThat(data.get("name").asText()).isEqualTo("demo");
    }

    @Test
    void createSubscriptionPostsSnakeCaseBody() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");
        JsonNode body = RequestBodies.subscription()
                .name("demo")
                .kongCluster("k1")
                .registry("r1")
                .services("a,b")
                .adoptExisting(true)
                .build();

        JsonNode data = client.createSubscription(body);

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions");
        assertThat(request.getBody().readUtf8())
                .isEqualTo("{\"name\":\"demo\",\"kong_cluster\":\"k1\",\"registry\":\"r1\",\"services\":[\"a\",\"b\"],"
                        + "\"adopt_existing\":true}");
        assertThat(data.get("name").asText()).isEqualTo("demo");
    }

    @Test
    void updateSubscriptionPutsPartialBody() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");
        JsonNode body = RequestBodies.subscription().services("{\"a\":\"u1\"}").build();

        client.updateSubscription("demo", body);

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("PUT");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo");
        assertThat(request.getBody().readUtf8()).isEqualTo("{\"services\":{\"a\":\"u1\"}}");
    }

    @Test
    void deleteWithCleanupSendsQueryAndReturnsReport() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"subscription\":\"demo\",\"dry_run\":true,\"deleted\":[]}}");

        JsonNode report = client.deleteSubscription("demo", true, true);

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("DELETE");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo?cleanup=true&dryRun=true");
        assertThat(report.get("dry_run").asBoolean()).isTrue();
    }

    @Test
    void deleteWithoutCleanupReturnsNullData() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":null}");

        assertThat(client.deleteSubscription("demo", false, false)).isNull();

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo");
    }

    @Test
    void statusAndEventsHitSubPaths() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        client.subscriptionStatus("demo");
        RecordedRequest statusRequest = server.takeRequest();
        assertThat(statusRequest.getPath()).isEqualTo("/api/v1/subscriptions/demo/status");

        client.subscriptionEvents("demo", "svc-a", "kong-b", 5);
        RecordedRequest eventsRequest = server.takeRequest();
        assertThat(eventsRequest.getPath())
                .isEqualTo("/api/v1/subscriptions/demo/events?service=svc-a&cluster=kong-b&limit=5");
    }

    @Test
    void replicationTargetPathsAndBodies() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");
        client.listReplicationTargets("sub-a");
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        client.addReplicationTarget(
                "sub-a", RequestBodies.replicationTargetBody("kong-b", "{\"drain_sec\":30}", Boolean.TRUE));
        RecordedRequest add = server.takeRequest();
        assertThat(add.getMethod()).isEqualTo("POST");
        assertThat(add.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets");
        assertThat(add.getBody().readUtf8())
                .isEqualTo(
                        "{\"kong_cluster\":\"kong-b\",\"config_override\":{\"sync_policy\":{\"drain_sec\":30}},\"enabled\":true}");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        client.updateReplicationTarget("sub-a", "kong-b", RequestBodies.replicationTargetBody(null, null, false));
        RecordedRequest update = server.takeRequest();
        assertThat(update.getMethod()).isEqualTo("PUT");
        assertThat(update.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets/kong-b");
        assertThat(update.getBody().readUtf8()).isEqualTo("{\"enabled\":false}");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        client.deleteReplicationTarget("sub-a", "kong-b");
        RecordedRequest delete = server.takeRequest();
        assertThat(delete.getMethod()).isEqualTo("DELETE");
        assertThat(delete.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets/kong-b");
    }

    @Test
    void syncWithoutBodyPostsEmpty() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"triggered\":[\"demo\"]}}");

        client.syncSubscription("demo", null);

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo/sync");
        assertThat(request.getBody().readUtf8()).isEmpty();
    }

    @Test
    void syncWithServicesPostsBody() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"triggered\":[\"a\"]}}");

        client.syncSubscription("demo", RequestBodies.servicesBody(List.of("a", "b")));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getBody().readUtf8()).isEqualTo("{\"services\":[\"a\",\"b\"]}");
    }

    @Test
    void registryAndClusterPaths() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"triggered\":[]}}");
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        client.listRegistries();
        client.notifyRegistry("prod", RequestBodies.servicesBody(List.of("a")));
        client.listKongClusters();

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/registries");
        RecordedRequest notify = server.takeRequest();
        assertThat(notify.getMethod()).isEqualTo("POST");
        assertThat(notify.getPath()).isEqualTo("/api/v1/registries/prod/notify");
        assertThat(notify.getBody().readUtf8()).isEqualTo("{\"services\":[\"a\"]}");
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/kong-clusters");
    }

    @Test
    void errorEnvelopeBecomesExceptionWithStatus() {
        server.enqueue(new MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"success\":false,\"code\":404,\"message\":\"subscription not found\"}"));

        assertThatThrownBy(() -> client.getSubscription("missing"))
                .isInstanceOfSatisfying(ApiClientException.class, e -> {
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.getMessage()).contains("404").contains("subscription not found");
                });
    }

    @Test
    void httpErrorWithoutJsonBodyIsReadable() {
        server.enqueue(new MockResponse().setResponseCode(502).setBody("bad gateway"));

        assertThatThrownBy(() -> client.getSubscription("demo"))
                .isInstanceOf(ApiClientException.class)
                .hasMessageContaining("502");
    }

    @Test
    void successFalseAtHttp200IsAnError() {
        enqueue("{\"success\":false,\"code\":500,\"message\":\"internal error\"}");

        assertThatThrownBy(() -> client.getSubscription("demo"))
                .isInstanceOf(ApiClientException.class)
                .hasMessageContaining("internal error");
    }

    @Test
    void connectionFailureIsReadable() throws IOException {
        String unreachable = server.url("/").toString().replaceAll("/$", "");
        server.shutdown();
        NksApiClient dead = new NksApiClient(unreachable, "test-key");

        assertThatThrownBy(() -> dead.getSubscription("demo"))
                .isInstanceOf(ApiClientException.class)
                .hasMessageContaining("cannot connect to")
                .hasMessageContaining(unreachable);
    }
}
