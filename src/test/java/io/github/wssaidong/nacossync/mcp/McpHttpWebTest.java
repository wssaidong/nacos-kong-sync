package io.github.wssaidong.nacossync.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.client.NksApiClient;
import io.github.wssaidong.nacossync.json.JsonCodec;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * issue 31:主应用 /mcp streamable HTTP 端点——X-API-Key 覆盖、与 stdio 工具面完全一致、工具调用走本地 REST 同层。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class McpHttpWebTest {

    private static final String KEY = "test-key-123";
    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final String SSE_CONTENT_TYPE = "text/event-stream";

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> "jdbc:sqlite:target/test-data/mcp-" + System.nanoTime() + ".db");
        registry.add("nks.data-dir", () -> "target/test-data");
        registry.add("nks.api-key", () -> KEY);
    }

    @LocalServerPort
    private int port;

    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private String sessionId;

    @Test
    void mcpEndpointRequiresApiKey() throws Exception {
        Rpc unauthorized = post("/mcp", null, initializeBody());
        assertThat(unauthorized.status()).isEqualTo(401);
        assertThat(unauthorized.body()).contains("\"code\":401");

        assertThat(post("/mcp", "wrong-key", initializeBody()).status()).isEqualTo(401);
        assertThat(getWithoutKey().statusCode()).isEqualTo(401);

        assertThat(post("/mcp", KEY, initializeBody()).status()).isEqualTo(200);
    }

    @Test
    void toolsListMatchesStdioToolFace() throws Exception {
        List<SyncToolSpecification> expected = NksMcpTools.build(new NksApiClient("http://localhost:1", KEY));

        JsonNode tools = listedTools();

        assertThat(tools.size()).isEqualTo(16);
        for (SyncToolSpecification spec : expected) {
            JsonNode actualTool = byName(tools, spec.tool().name());
            assertThat(actualTool.path("description").asText())
                    .isEqualTo(spec.tool().description());
            assertThat(actualTool.path("inputSchema"))
                    .isEqualTo(MAPPER.valueToTree(spec.tool().inputSchema()));
        }
        assertThat(namesOf(expected)).containsExactlyInAnyOrderElementsOf(namesOf(tools));
    }

    @Test
    void toolCallGoesThroughLocalRestLayer() throws Exception {
        JsonNode listed = listedTools();
        assertThat(listed.size()).isEqualTo(16);

        JsonNode result = rpc("tools/call", Map.of("name", "kong_cluster_list", "arguments", Map.of()), 3)
                .payload()
                .path("result");
        assertThat(result.path("isError").asBoolean(false)).isFalse();
        assertThat(result.path("content").get(0).path("text").asText())
                .contains("\"items\":[]")
                .contains("\"total\":0");
    }

    private JsonNode listedTools() throws Exception {
        JsonNode serverInfo = rpc("initialize", initializeParams(), 1)
                .payload()
                .path("result")
                .path("serverInfo");
        assertThat(serverInfo.path("name").asText()).isEqualTo("nacos-kong-sync");

        HttpResponse<String> initialized =
                send(KEY, JsonCodec.write(Map.of("jsonrpc", "2.0", "method", "notifications/initialized")));
        assertThat(initialized.statusCode()).isEqualTo(202);

        return rpc("tools/list", Map.of(), 2).payload().path("result").path("tools");
    }

    private Rpc rpc(String method, Map<String, Object> params, int id) throws Exception {
        return post(
                "/mcp", KEY, JsonCodec.write(Map.of("jsonrpc", "2.0", "id", id, "method", method, "params", params)));
    }

    private Rpc post(String path, String key, String body) throws Exception {
        HttpResponse<String> response = send(key, body);
        if (sessionId == null && response.headers().firstValue("Mcp-Session-Id").isPresent()) {
            sessionId = response.headers().firstValue("Mcp-Session-Id").get();
        }
        return new Rpc(response.statusCode(), response.body(), contentType(response));
    }

    private HttpResponse<String> send(String key, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            builder.header("X-API-Key", key);
        }
        if (sessionId != null) {
            builder.header("Mcp-Session-Id", sessionId);
        }
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> getWithoutKey() throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:" + port + "/mcp"))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String initializeBody() {
        return JsonCodec.write(Map.of("jsonrpc", "2.0", "id", 1, "method", "initialize", "params", initializeParams()));
    }

    private static Map<String, Object> initializeParams() {
        return Map.of(
                "protocolVersion",
                "2025-06-18",
                "capabilities",
                Map.of(),
                "clientInfo",
                Map.of("name", "nks-web-test", "version", "0.0.1"));
    }

    private static List<String> namesOf(List<SyncToolSpecification> specs) {
        List<String> names = new ArrayList<>();
        for (SyncToolSpecification spec : specs) {
            names.add(spec.tool().name());
        }
        return names;
    }

    private static List<String> namesOf(JsonNode tools) {
        List<String> names = new ArrayList<>();
        for (JsonNode tool : tools) {
            names.add(tool.path("name").asText());
        }
        return names;
    }

    private static JsonNode byName(JsonNode tools, String name) {
        for (JsonNode tool : tools) {
            if (tool.path("name").asText().equals(name)) {
                return tool;
            }
        }
        throw new IllegalStateException("tool not listed: " + name);
    }

    private static String contentType(HttpResponse<String> response) {
        return response.headers().firstValue("Content-Type").orElse("");
    }

    private record Rpc(int status, String body, String contentType) {

        JsonNode payload() {
            if (contentType.contains(SSE_CONTENT_TYPE)) {
                for (String line : body.split("\n")) {
                    if (line.startsWith("data:")) {
                        return MAPPER.readTree(line.substring(5).trim());
                    }
                }
                throw new IllegalStateException("no data line in SSE response: " + body);
            }
            return MAPPER.readTree(body);
        }
    }
}
