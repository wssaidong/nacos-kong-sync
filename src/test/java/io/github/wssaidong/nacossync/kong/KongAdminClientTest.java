package io.github.wssaidong.nacossync.kong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.KongServiceInfo;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.UpstreamInfo;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class KongAdminClientTest {

    private MockWebServer server;
    private final SecretLookup secrets =
            new SecretLookup(name -> "KONG_TOKEN".equals(name) ? "top-secret" : null, () -> null);

    @BeforeEach
    void start() throws IOException {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void stop() throws IOException {
        server.shutdown();
    }

    private KongCluster cluster(String authHeader, String secretEnv, boolean readonly) {
        return new KongCluster(
                "kong-a", server.url("/").toString(), authHeader, secretEnv, 5, false, readonly, "3.9.2");
    }

    private KongCluster workspaceCluster(String workspace) {
        return new KongCluster("kong-ws", server.url("/").toString(), null, null, 5, false, false, "3.9.2", workspace);
    }

    private KongAdminClient client() {
        return new KongAdminClient(cluster(null, null, false), secrets);
    }

    @Test
    void detectVersionReadsRootAndSendsAuthHeader() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"version\":\"3.9.2\"}"));
        String version = KongAdminClient.detectVersion(cluster("Kong-Admin-Token", "KONG_TOKEN", false), secrets);
        assertThat(version).isEqualTo("3.9.2");
        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("GET");
        assertThat(request.getPath()).isEqualTo("/");
        assertThat(request.getHeader("Kong-Admin-Token")).isEqualTo("top-secret");
        assertThat(request.getHeader("Content-Type")).isNull();
    }

    @Test
    void detectVersionRejectsBadResponsesAndConnectionErrors() {
        server.enqueue(new MockResponse().setResponseCode(500));
        server.enqueue(new MockResponse().setResponseCode(500));
        assertThatThrownBy(() -> KongAdminClient.detectVersion(cluster(null, null, false), secrets))
                .isInstanceOf(KongRequestException.class);
        server.enqueue(new MockResponse().setBody("{}"));
        assertThatThrownBy(() -> KongAdminClient.detectVersion(cluster(null, null, false), secrets))
                .isInstanceOf(KongRequestException.class)
                .hasMessageContaining("version");
    }

    @Test
    void ensureUpstreamCreatesWithTagsAndConfig() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setResponseCode(201).setBody("{}"));
        UpstreamConfig config = new UpstreamConfig(
                "round-robin", "header", null, "X-Key", null, Map.of("active", Map.of("healthy", true)));
        assertThat(client().ensureUpstream("nacos.reg.public.demo", config, "sub-a", false))
                .isFalse();

        assertThat(server.getRequestCount()).isEqualTo(2);
        RecordedRequest get = server.takeRequest();
        assertThat(get.getMethod()).isEqualTo("GET");
        RecordedRequest post = server.takeRequest();
        assertThat(post.getMethod()).isEqualTo("POST");
        assertThat(post.getPath()).isEqualTo("/upstreams");
        assertThat(post.getHeader("Content-Type")).contains("application/json");
        String body = post.getBody().readUtf8();
        assertThat(body)
                .contains("\"name\":\"nacos.reg.public.demo\"")
                .contains("\"nacos-sync:sub-a\"")
                .contains("\"algorithm\":\"round-robin\"")
                .contains("\"hash_on_header\":\"X-Key\"")
                .contains("\"healthchecks\"");
    }

    @Test
    void ensureUpstreamDoesNothingWhenItExists() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"id\":\"1\",\"name\":\"u\",\"tags\":[\"nacos-sync\",\"nacos-sync:sub-a\"]}"));
        assertThat(client().ensureUpstream("u", UpstreamConfig.EMPTY, "sub-a", false))
                .isFalse();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void reconcilePatchesOnlyDriftedFieldsWhenEnabled() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"id\":\"u1\",\"name\":\"u\",\"tags\":[\"nacos-sync:sub-a\"],"
                        + "\"algorithm\":\"round-robin\",\"hash_on\":\"header\",\"slots\":12345}"));
        server.enqueue(new MockResponse().setBody("{}"));
        UpstreamConfig config = new UpstreamConfig(
                "least-connections", "header", "cookie", null, null, 20000, Map.of("active", Map.of()));
        boolean drifted = client().ensureUpstream("u", config, "sub-a", true);
        assertThat(drifted).isTrue();
        assertThat(server.takeRequest().getMethod()).isEqualTo("GET");
        RecordedRequest patch = server.takeRequest();
        assertThat(patch.getMethod()).isEqualTo("PATCH");
        assertThat(patch.getPath()).isEqualTo("/upstreams/u");
        String body = patch.getBody().readUtf8();
        assertThat(body).contains("\"algorithm\":\"least-connections\"");
        assertThat(body).contains("\"slots\":20000");
        assertThat(body).contains("healthchecks");
    }

    @Test
    void reconcileSkipsWhenConfigMatchesOrSwitchOff() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"id\":\"u1\",\"name\":\"u\",\"tags\":[\"nacos-sync:sub-a\"],\"algorithm\":\"round-robin\","
                        + "\"hash_fallback_header\":\"x\",\"healthchecks\":{\"active\":{\"type\":\"http\"}}}"));
        UpstreamConfig config = new UpstreamConfig(
                "round-robin", null, null, null, "x", null, Map.of("active", Map.of("type", "http")));
        assertThat(client().ensureUpstream("u", config, "sub-a", true)).isFalse();
        server.enqueue(
                new MockResponse()
                        .setBody(
                                "{\"id\":\"u1\",\"name\":\"u\",\"tags\":[\"nacos-sync:sub-a\"],\"algorithm\":\"sticky-round-robin\"}"));
        assertThat(client().ensureUpstream("u", config, "sub-a", false)).isFalse();
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void createUpstreamSendsSlotsInWhitelist() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setBody("{}"));
        UpstreamConfig config = new UpstreamConfig("round-robin", null, null, null, null, 50000, null);
        assertThat(client().ensureUpstream("u", config, "sub-a", true)).isFalse();
        assertThat(server.takeRequest().getMethod()).isEqualTo("GET");
        RecordedRequest post = server.takeRequest();
        assertThat(post.getMethod()).isEqualTo("POST");
        assertThat(post.getBody().readUtf8()).contains("\"slots\":50000");
    }

    @Test
    void ensureUpstreamRejectsForeignUpstream() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"id\":\"1\",\"name\":\"u\",\"tags\":[\"manual\"]}"));
        assertThatThrownBy(() -> client().ensureUpstream("u", UpstreamConfig.EMPTY, "sub-a", false))
                .isInstanceOf(KongConflictException.class)
                .hasMessageContaining("not managed");
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void ensureUpstreamCreateFailureIsReported() {
        server.enqueue(new MockResponse().setResponseCode(404));
        server.enqueue(new MockResponse().setResponseCode(400).setBody("{}"));
        assertThatThrownBy(() -> client().ensureUpstream("u", UpstreamConfig.EMPTY, "sub-a", false))
                .isInstanceOf(KongRequestException.class)
                .hasMessageContaining("400");
    }

    @Test
    void listTargetsFollowsNextPagination() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"data\":[{\"id\":\"t1\",\"target\":\"10.0.0.1:8001\",\"weight\":100}],"
                        + "\"next\":\"/upstreams/u/targets?size=1000&offset=abc\"}"));
        server.enqueue(
                new MockResponse().setBody("{\"data\":[{\"id\":\"t2\",\"target\":\"[::1]:8001\",\"weight\":0}]}"));

        Map<String, Target> targets = client().listTargets("u");

        assertThat(targets).containsOnlyKeys("10.0.0.1:8001", "[0000:0000:0000:0000:0000:0000:0000:0001]:8001");
        assertThat(targets.get("10.0.0.1:8001")).isEqualTo(new Target("t1", "10.0.0.1:8001", 100));
        assertThat(server.takeRequest().getPath()).isEqualTo("/upstreams/u/targets?size=1000");
        assertThat(server.takeRequest().getPath()).isEqualTo("/upstreams/u/targets?size=1000&offset=abc");
    }

    @Test
    void listTargetsFollowsOffsetAndAbsoluteNext() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"data\":[{\"id\":\"t1\",\"target\":\"10.0.0.1:8001\",\"weight\":100}],"
                        + "\"offset\":\"next-offset\"}"));
        server.enqueue(new MockResponse()
                .setBody("{\"data\":[{\"id\":\"t2\",\"target\":\"10.0.0.2:8001\",\"weight\":100}]," + "\"next\":\""
                        + server.url("/upstreams/u/targets?size=1000&offset=final") + "\"}"));
        server.enqueue(new MockResponse().setBody("{\"data\":[]}"));

        Map<String, Target> targets = client().listTargets("u");

        assertThat(targets).containsOnlyKeys("10.0.0.1:8001", "10.0.0.2:8001");
        assertThat(server.getRequestCount()).isEqualTo(3);
        assertThat(server.takeRequest().getPath()).isEqualTo("/upstreams/u/targets?size=1000");
    }

    @Test
    void listTargetsHandlesMissingUpstreamAndUnexpectedStatus() {
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThat(client().listTargets("missing")).isEmpty();

        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().listTargets("bad")).isInstanceOf(KongRequestException.class);
    }

    @Test
    void targetWriteOperationsMapStatuses() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(201).setBody("{}"));
        client().addTarget("u", "10.0.0.1:8001", 100, List.of());
        RecordedRequest post = server.takeRequest();
        assertThat(post.getMethod()).isEqualTo("POST");
        assertThat(post.getPath()).isEqualTo("/upstreams/u/targets");
        assertThat(post.getBody().readUtf8())
                .contains("\"target\":\"10.0.0.1:8001\"")
                .contains("\"weight\":100");

        server.enqueue(new MockResponse().setResponseCode(409));
        assertThatThrownBy(() -> client().addTarget("u", "10.0.0.2:8001", 100, List.of()))
                .isInstanceOf(KongConflictException.class);
        server.takeRequest();
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThatThrownBy(() -> client().addTarget("u", "10.0.0.2:8001", 100, List.of()))
                .isInstanceOf(KongNotFoundException.class);
        server.takeRequest();
        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().addTarget("u", "10.0.0.2:8001", 100, List.of()))
                .isInstanceOf(KongRequestException.class);
        server.takeRequest();

        server.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));
        client().setTargetWeight("u", "t1", 50, List.of());
        RecordedRequest patch = server.takeRequest();
        assertThat(patch.getMethod()).isEqualTo("PATCH");
        assertThat(patch.getPath()).isEqualTo("/upstreams/u/targets/t1");
        assertThat(patch.getBody().readUtf8()).contains("\"weight\":50");
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThatThrownBy(() -> client().setTargetWeight("u", "gone", 50, List.of()))
                .isInstanceOf(KongNotFoundException.class);
        server.takeRequest();
        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().setTargetWeight("u", "bad", 50, List.of()))
                .isInstanceOf(KongRequestException.class);
        server.takeRequest();

        server.enqueue(new MockResponse().setResponseCode(204));
        client().removeTarget("u", "t1");
        RecordedRequest delete = server.takeRequest();
        assertThat(delete.getMethod()).isEqualTo("DELETE");
        assertThat(delete.getPath()).isEqualTo("/upstreams/u/targets/t1");
        assertThat(delete.getHeader("Content-Type")).isNull();
        server.enqueue(new MockResponse().setResponseCode(404));
        client().removeTarget("u", "gone");
        server.takeRequest();
        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().removeTarget("u", "bad")).isInstanceOf(KongRequestException.class);
    }

    @Test
    void serverErrorIsRetriedOnce() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500));
        server.enqueue(new MockResponse().setResponseCode(201).setBody("{}"));
        client().addTarget("u", "10.0.0.1:8001", 100, List.of());
        assertThat(server.getRequestCount()).isEqualTo(2);
    }

    @Test
    void clientErrorIsNotRetried() {
        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().addTarget("u", "10.0.0.1:8001", 100, List.of()))
                .isInstanceOf(KongRequestException.class);
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void findUpstreamAndAddTagsMergeExisting() throws Exception {
        server.enqueue(
                new MockResponse().setBody("{\"id\":\"u1\",\"name\":\"u\",\"tags\":[\"other\",\"nacos-sync\"]}"));
        assertThat(client().findUpstream("u")).contains(new UpstreamInfo("u1", "u", List.of("other", "nacos-sync")));
        server.takeRequest();
        server.enqueue(
                new MockResponse().setBody("{\"id\":\"u1\",\"name\":\"u\",\"tags\":[\"other\",\"nacos-sync\"]}"));
        server.enqueue(new MockResponse().setBody("{}"));
        client().addUpstreamTags("u", List.of("nacos-sync", "nacos-sync:sub-a"));
        server.takeRequest();
        RecordedRequest patch = server.takeRequest();
        assertThat(patch.getMethod()).isEqualTo("PATCH");
        assertThat(patch.getBody().readUtf8()).contains("other").contains("nacos-sync:sub-a");

        server.enqueue(new MockResponse().setResponseCode(404));
        assertThat(client().findUpstream("none")).isEmpty();
        server.takeRequest();
        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().findUpstream("bad")).isInstanceOf(KongRequestException.class);
        server.takeRequest();
        server.enqueue(new MockResponse().setResponseCode(404));
        assertThatThrownBy(() -> client().addUpstreamTags("none", List.of("t")))
                .isInstanceOf(KongNotFoundException.class);
        server.takeRequest();
        server.enqueue(new MockResponse().setBody("{\"id\":\"1\",\"name\":\"u\",\"tags\":[]}"));
        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().addUpstreamTags("u", List.of("t"))).isInstanceOf(KongRequestException.class);
    }

    @Test
    void authFailureTriggersCooldownForWrites() {
        KongAdminClient client = client();
        server.enqueue(new MockResponse().setResponseCode(401));
        assertThatThrownBy(() -> client.addTarget("u", "10.0.0.1:8001", 100, List.of()))
                .isInstanceOf(KongAuthException.class);
        int requests = server.getRequestCount();
        assertThatThrownBy(() -> client.addTarget("u", "10.0.0.2:8001", 100, List.of()))
                .isInstanceOf(KongAuthException.class)
                .hasMessageContaining("cooldown");
        assertThat(server.getRequestCount()).isEqualTo(requests);
    }

    @Test
    void missingKongSecretFailsBeforeAnyRequest() {
        KongCluster cluster = cluster("Kong-Admin-Token", "MISSING", false);
        assertThatThrownBy(() -> KongAdminClient.detectVersion(cluster, secrets))
                .isInstanceOf(KongCredentialsMissingException.class);
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void networkFailureIsWrapped() throws IOException {
        KongCluster cluster = cluster(null, null, false);
        server.shutdown();
        assertThatThrownBy(() -> new KongAdminClient(cluster, secrets).findUpstream("u"))
                .isInstanceOf(KongRequestException.class);
    }

    @Test
    void deleteUpstreamMapsStatuses() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(204));
        client().deleteUpstream("nacos.a.b.demo");
        RecordedRequest delete = server.takeRequest();
        assertThat(delete.getMethod()).isEqualTo("DELETE");
        assertThat(delete.getPath()).isEqualTo("/upstreams/nacos.a.b.demo");
        assertThat(delete.getHeader("Content-Type")).isNull();

        server.enqueue(new MockResponse().setResponseCode(404));
        client().deleteUpstream("gone");
        server.takeRequest();

        server.enqueue(new MockResponse().setResponseCode(400));
        assertThatThrownBy(() -> client().deleteUpstream("bad"))
                .isInstanceOf(KongRequestException.class)
                .hasMessageContaining("400");
    }

    @Test
    void listUpstreamsByTagFiltersAndFollowsPagination() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"data\":[{\"id\":\"u1\",\"name\":\"nacos.a.b.c\",\"tags\":[\"nacos-sync:sub-a\"]}],"
                        + "\"offset\":\"next-page\"}"));
        server.enqueue(new MockResponse()
                .setBody("{\"data\":[{\"id\":\"u2\",\"name\":\"nacos.a.b.d\",\"tags\":[\"nacos-sync:sub-a\"]}]}"));

        List<UpstreamInfo> result = client().listUpstreamsByTag("nacos-sync:sub-a");

        assertThat(result).hasSize(2);
        assertThat(result.get(0).name()).isEqualTo("nacos.a.b.c");
        assertThat(result.get(1).name()).isEqualTo("nacos.a.b.d");
        RecordedRequest first = server.takeRequest();
        assertThat(first.getMethod()).isEqualTo("GET");
        assertThat(first.getPath()).isEqualTo("/upstreams?tags=nacos-sync%3Asub-a&size=1000");
        RecordedRequest second = server.takeRequest();
        assertThat(second.getPath()).isEqualTo("/upstreams?tags=nacos-sync%3Asub-a&size=1000&offset=next-page");
    }

    @Test
    void listUpstreamsByTagHandlesEmptyMissingAndError() {
        server.enqueue(new MockResponse().setBody("{\"data\":[]}"));
        assertThat(client().listUpstreamsByTag("nacos-sync:none")).isEmpty();

        server.enqueue(new MockResponse().setResponseCode(404));
        assertThat(client().listUpstreamsByTag("nacos-sync:none")).isEmpty();

        server.enqueue(new MockResponse().setResponseCode(500));
        assertThatThrownBy(() -> client().listUpstreamsByTag("bad"))
                .isInstanceOf(KongRequestException.class);
    }

    @Test
    void listServiceHostsReadsPaginatedServiceList() throws Exception {
        server.enqueue(new MockResponse()
                .setBody("{\"data\":[{\"id\":\"s1\",\"host\":\"nacos.a.b.c\"},{\"id\":\"s2\",\"host\":\"10.0.0.5\"}],"
                        + "\"offset\":\"next-page\"}"));
        server.enqueue(new MockResponse().setBody("{\"data\":[]}"));

        List<KongServiceInfo> services = client().listServices();

        assertThat(services).hasSize(2);
        assertThat(services.get(0).host()).isEqualTo("nacos.a.b.c");
        assertThat(server.takeRequest().getPath()).isEqualTo("/services?size=1000");
        assertThat(server.takeRequest().getPath()).isEqualTo("/services?size=1000&offset=next-page");
    }

    @Test
    void workspaceIsPrefixedOnEveryRequestPath() throws Exception {
        KongCluster cluster = workspaceCluster("team-a");
        server.enqueue(new MockResponse().setBody("{\"version\":\"3.9.2\"}"));
        assertThat(KongAdminClient.detectVersion(cluster, secrets)).isEqualTo("3.9.2");
        assertThat(server.takeRequest().getPath()).isEqualTo("/team-a/");

        server.enqueue(new MockResponse().setBody("{\"id\":\"u1\",\"name\":\"u\",\"tags\":[]}"));
        assertThat(new KongAdminClient(cluster, secrets).findUpstream("u")).isPresent();
        assertThat(server.takeRequest().getPath()).isEqualTo("/team-a/upstreams/u");

        server.enqueue(new MockResponse().setResponseCode(201).setBody("{}"));
        new KongAdminClient(cluster, secrets).addTarget("u", "10.0.0.1:8001", 100, List.of());
        RecordedRequest post = server.takeRequest();
        assertThat(post.getMethod()).isEqualTo("POST");
        assertThat(post.getPath()).isEqualTo("/team-a/upstreams/u/targets");
    }

    @Test
    void workspacePaginationNextPathIsNotPrefixedTwice() throws Exception {
        KongCluster cluster = workspaceCluster("team-a");
        server.enqueue(new MockResponse()
                .setBody("{\"data\":[],\"next\":\""
                        + server.url("/team-a/upstreams/u/targets?size=1000&offset=abc")
                        + "\"}"));
        server.enqueue(new MockResponse().setBody("{\"data\":[]}"));

        assertThat(new KongAdminClient(cluster, secrets).listTargets("u")).isEmpty();

        assertThat(server.takeRequest().getPath()).isEqualTo("/team-a/upstreams/u/targets?size=1000");
        assertThat(server.takeRequest().getPath()).isEqualTo("/team-a/upstreams/u/targets?size=1000&offset=abc");
    }

    @Test
    void blankWorkspaceKeepsDefaultPaths() throws Exception {
        KongCluster cluster = workspaceCluster("  ");
        server.enqueue(new MockResponse().setBody("{\"version\":\"3.9.2\"}"));
        KongAdminClient.detectVersion(cluster, secrets);
        assertThat(server.takeRequest().getPath()).isEqualTo("/");
    }
}
