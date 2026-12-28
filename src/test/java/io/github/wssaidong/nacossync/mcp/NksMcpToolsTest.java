package io.github.wssaidong.nacossync.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.client.NksApiClient;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class NksMcpToolsTest {

    private MockWebServer server;
    private NksApiClient client;
    private Map<String, SyncToolSpecification> tools;

    @BeforeEach
    void setUp() throws IOException {
        server = new MockWebServer();
        server.start();
        client = new NksApiClient(server.url("/").toString().replaceAll("/$", ""), "test-key");
        tools = NksMcpTools.build(client).stream()
                .collect(Collectors.toMap(spec -> spec.tool().name(), spec -> spec));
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

    private CallToolResult call(String tool, Map<String, Object> args) {
        return tools.get(tool).callHandler().apply(null, new CallToolRequest(tool, args, null));
    }

    @Test
    void coversAllTools() {
        assertThat(tools.keySet())
                .containsExactlyInAnyOrder(
                        "subscription_list",
                        "subscription_get",
                        "subscription_create",
                        "subscription_update",
                        "subscription_delete",
                        "subscription_resume",
                        "subscription_status",
                        "subscription_events",
                        "subscription_sync",
                        "subscription_targets_list",
                        "subscription_targets_add",
                        "subscription_targets_update",
                        "subscription_targets_remove",
                        "registry_list",
                        "registry_notify",
                        "kong_cluster_list");
    }

    @Test
    void toolSchemasDeclareObjectType() {
        assertThat(tools.get("subscription_get").tool().inputSchema().get("type"))
                .isEqualTo("object");
        assertThat(tools.get("subscription_create").tool().inputSchema().get("required"))
                .isEqualTo(List.of("name", "kong_cluster", "registry", "services"));
    }

    @Test
    void getToolHitsSubscriptionPath() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");

        CallToolResult result = call("subscription_get", Map.of("name", "demo"));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo");
        assertThat(request.getHeader("X-API-Key")).isEqualTo("test-key");
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(result.content().get(0)).isInstanceOf(io.modelcontextprotocol.spec.McpSchema.TextContent.class);
        assertThat(((io.modelcontextprotocol.spec.McpSchema.TextContent)
                                result.content().get(0))
                        .text())
                .contains("\"name\":\"demo\"");
    }

    @Test
    void createToolBuildsSnakeCaseBody() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");

        CallToolResult result = call(
                "subscription_create",
                Map.of(
                        "name", "demo",
                        "kong_cluster", "k1",
                        "registry", "r1",
                        "services", "a,b",
                        "adopt_existing", true));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        String body = request.getBody().readUtf8();
        assertThat(body)
                .contains("\"kong_cluster\":\"k1\"")
                .contains("\"services\":[\"a\",\"b\"]")
                .contains("\"adopt_existing\":true");
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void deleteToolPassesCleanupFlags() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"deleted\":[]}}");

        CallToolResult result = call("subscription_delete", Map.of("name", "demo", "cleanup", true, "dryRun", true));

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo?cleanup=true&dryRun=true");
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void resumeToolSendsAction() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"action\":\"resume_sync\",\"status\":{}}}");

        CallToolResult result = call("subscription_resume", Map.of("name", "demo", "action", "resume_sync"));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo/resume");
        assertThat(request.getBody().readUtf8()).contains("\"action\":\"resume_sync\"");
        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void syncToolSendsServicesBody() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"triggered\":[]}}");

        call("subscription_sync", Map.of("name", "demo", "services", List.of("a", "b")));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo/sync");
        assertThat(request.getBody().readUtf8()).isEqualTo("{\"services\":[\"a\",\"b\"]}");
    }

    @Test
    void notifyToolHitsRegistryPath() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"triggered\":[]}}");

        call("registry_notify", Map.of("name", "prod", "services", "a,b"));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/api/v1/registries/prod/notify");
        assertThat(request.getBody().readUtf8()).isEqualTo("{\"services\":[\"a\",\"b\"]}");
    }

    @Test
    void missingRequiredArgumentReturnsReadableError() {
        CallToolResult result = call("subscription_get", Map.of());

        assertThat(result.isError()).isTrue();
        assertThat(((io.modelcontextprotocol.spec.McpSchema.TextContent)
                                result.content().get(0))
                        .text())
                .contains("name");
    }

    @Test
    void upstreamErrorBecomesReadableErrorResult() {
        server.enqueue(new MockResponse()
                .setResponseCode(401)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"success\":false,\"code\":401,\"message\":\"unauthorized\"}"));

        CallToolResult result = call("subscription_get", Map.of("name", "demo"));

        assertThat(result.isError()).isTrue();
        assertThat(((io.modelcontextprotocol.spec.McpSchema.TextContent)
                                result.content().get(0))
                        .text())
                .contains("401")
                .contains("unauthorized");
    }

    @Test
    void processSurvivesUpstreamFailureAndServesNextCall() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(503).setBody("unavailable"));
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        CallToolResult failed = call("registry_list", Map.of());
        assertThat(failed.isError()).isTrue();

        CallToolResult recovered = call("registry_list", Map.of());
        assertThat(recovered.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/registries");
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/registries");
    }

    @Test
    void connectionRefusedIsReadableError() throws IOException {
        String unreachable = server.url("/").toString().replaceAll("/$", "");
        server.shutdown();
        NksApiClient dead = new NksApiClient(unreachable, "k");
        Map<String, SyncToolSpecification> deadTools = NksMcpTools.build(dead).stream()
                .collect(Collectors.toMap(spec -> spec.tool().name(), spec -> spec));

        CallToolResult result = deadTools
                .get("subscription_get")
                .callHandler()
                .apply(null, new CallToolRequest("subscription_get", Map.of("name", "demo"), null));

        assertThat(result.isError()).isTrue();
        assertThat(((io.modelcontextprotocol.spec.McpSchema.TextContent)
                                result.content().get(0))
                        .text())
                .contains("cannot connect to");
    }

    @Test
    void replicationTargetToolsHitPathsAndBodies() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");
        CallToolResult list = call("subscription_targets_list", Map.of("name", "sub-a"));
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets");
        assertThat(list.isError()).isNotEqualTo(Boolean.TRUE);

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        call("subscription_targets_add", Map.of("name", "sub-a", "kong_cluster", "kong-b"));
        RecordedRequest add = server.takeRequest();
        assertThat(add.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets");
        assertThat(add.getBody().readUtf8()).isEqualTo("{\"kong_cluster\":\"kong-b\"}");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        call(
                "subscription_targets_add",
                Map.of(
                        "name",
                        "sub-a",
                        "kong_cluster",
                        "kong-b",
                        "sync_policy",
                        "{\"drain_sec\":20}",
                        "enabled",
                        true));
        RecordedRequest addWithPolicy = server.takeRequest();
        String addBody = addWithPolicy.getBody().readUtf8();
        assertThat(addBody).contains("\"sync_policy\":{\"drain_sec\":20}");
        assertThat(addBody).contains("\"enabled\":true");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        call("subscription_targets_update", Map.of("name", "sub-a", "kong_cluster", "kong-b", "enabled", false));
        RecordedRequest update = server.takeRequest();
        assertThat(update.getMethod()).isEqualTo("PUT");
        assertThat(update.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets/kong-b");
        assertThat(update.getBody().readUtf8()).isEqualTo("{\"enabled\":false}");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        call("subscription_targets_remove", Map.of("name", "sub-a", "kong_cluster", "kong-b"));
        RecordedRequest remove = server.takeRequest();
        assertThat(remove.getMethod()).isEqualTo("DELETE");
        assertThat(remove.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets/kong-b");
    }

    @Test
    void missingTargetArgumentReturnsReadableError() {
        CallToolResult result = call("subscription_targets_add", Map.of("name", "sub-a"));

        assertThat(result.isError()).isEqualTo(Boolean.TRUE);
        assertThat(((io.modelcontextprotocol.spec.McpSchema.TextContent)
                                result.content().get(0))
                        .text())
                .contains("missing required argument: kong_cluster");
    }

    @Test
    void eventsToolPassesClusterFilter() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        call("subscription_events", Map.of("name", "sub-a", "cluster", "kong-b"));

        RecordedRequest request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/events?cluster=kong-b");
    }
}
