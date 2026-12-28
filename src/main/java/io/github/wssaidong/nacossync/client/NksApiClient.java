package io.github.wssaidong.nacossync.client;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 管理 API 的薄客户端(issue 24):MCP 与 CLI 共用,语义与 REST 完全一致。
 */
public class NksApiClient {

    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    private static final String API_KEY_HEADER = "X-API-Key";

    private final String baseUrl;
    private final String apiKey;
    private final Duration timeout;
    private final HttpClient http;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public NksApiClient(String baseUrl, String apiKey) {
        this(baseUrl, apiKey, DEFAULT_TIMEOUT);
    }

    public NksApiClient(String baseUrl, String apiKey, Duration timeout) {
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? "http://localhost:8080" : trimTrailingSlash(baseUrl);
        this.apiKey = apiKey == null ? "" : apiKey;
        this.timeout = timeout;
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    public JsonNode listSubscriptions(String kong, String registry) {
        return get("/api/v1/subscriptions", "kong", kong, "registry", registry);
    }

    public JsonNode getSubscription(String name) {
        return get("/api/v1/subscriptions/" + encode(name));
    }

    public JsonNode createSubscription(JsonNode body) {
        return send("POST", "/api/v1/subscriptions", body);
    }

    public JsonNode updateSubscription(String name, JsonNode body) {
        return send("PUT", "/api/v1/subscriptions/" + encode(name), body);
    }

    public JsonNode deleteSubscription(String name, boolean cleanup, boolean dryRun) {
        return send(
                "DELETE",
                "/api/v1/subscriptions/" + encode(name),
                null,
                "cleanup",
                cleanup ? "true" : null,
                "dryRun",
                dryRun ? "true" : null);
    }

    public JsonNode subscriptionStatus(String name) {
        return get("/api/v1/subscriptions/" + encode(name) + "/status");
    }

    public JsonNode subscriptionEvents(String name, String service, String cluster, Integer limit) {
        return get(
                "/api/v1/subscriptions/" + encode(name) + "/events",
                "service",
                service,
                "cluster",
                cluster,
                "limit",
                limit == null ? null : String.valueOf(limit));
    }

    public JsonNode listReplicationTargets(String subscription) {
        return get("/api/v1/subscriptions/" + encode(subscription) + "/targets");
    }

    public JsonNode addReplicationTarget(String subscription, JsonNode body) {
        return send("POST", "/api/v1/subscriptions/" + encode(subscription) + "/targets", body);
    }

    public JsonNode updateReplicationTarget(String subscription, String cluster, JsonNode body) {
        return send("PUT", "/api/v1/subscriptions/" + encode(subscription) + "/targets/" + encode(cluster), body);
    }

    public JsonNode deleteReplicationTarget(String subscription, String cluster) {
        return send("DELETE", "/api/v1/subscriptions/" + encode(subscription) + "/targets/" + encode(cluster), null);
    }

    public JsonNode syncSubscription(String name, JsonNode body) {
        return send("POST", "/api/v1/subscriptions/" + encode(name) + "/sync", body);
    }

    public JsonNode resumeSubscription(String name, String action) {
        return send("POST", "/api/v1/subscriptions/" + encode(name) + "/resume", RequestBodies.resumeBody(action));
    }

    public JsonNode listRegistries() {
        return get("/api/v1/registries");
    }

    public JsonNode notifyRegistry(String name, JsonNode body) {
        return send("POST", "/api/v1/registries/" + encode(name) + "/notify", body);
    }

    public JsonNode listKongClusters() {
        return get("/api/v1/kong-clusters");
    }

    private JsonNode get(String path, String... queryParams) {
        return send("GET", path, null, queryParams);
    }

    private JsonNode send(String method, String path, JsonNode body, String... queryParams) {
        String url = baseUrl + path + queryString(queryParams);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(timeout)
                .header(API_KEY_HEADER, apiKey)
                .header("Accept", "application/json");
        if (body == null && !"POST".equals(method)) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            String payload = body == null ? "" : mapper.writeValueAsString(body);
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        }
        HttpResponse<String> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (ConnectException e) {
            throw new ApiClientException("cannot connect to " + baseUrl + ": " + e.getMessage());
        } catch (IOException e) {
            throw new ApiClientException("request to " + url + " failed: " + e.getMessage(), null, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiClientException("request to " + url + " was interrupted", null, e);
        }
        return parse(method, path, response);
    }

    private JsonNode parse(String method, String path, HttpResponse<String> response) {
        int status = response.statusCode();
        String bodyText = response.body() == null ? "" : response.body().trim();
        Envelope envelope = null;
        if (!bodyText.isEmpty() && bodyText.startsWith("{")) {
            try {
                envelope = mapper.readValue(bodyText, Envelope.class);
            } catch (JacksonException ignored) {
                // 非 JSON 响应按裸错误处理
            }
        }
        if (status < 200 || status >= 300) {
            String detail = envelope != null && envelope.message() != null ? envelope.message() : abbreviate(bodyText);
            throw new ApiClientException(
                    method + " " + path + " failed: HTTP " + status + (detail.isEmpty() ? "" : " - " + detail), status);
        }
        if (envelope == null) {
            throw new ApiClientException(method + " " + path + " returned a non-JSON response (HTTP " + status + ")");
        }
        if (!envelope.success()) {
            throw new ApiClientException(
                    method + " " + path + " failed: code " + envelope.code() + " - " + envelope.message(), status);
        }
        JsonNode data = envelope.data();
        return data == null || data.isNull() || data.isMissingNode() ? null : data;
    }

    private String queryString(String... queryParams) {
        StringBuilder query = new StringBuilder();
        for (int i = 0; i + 1 < queryParams.length; i += 2) {
            String key = queryParams[i];
            String value = queryParams[i + 1];
            if (value == null || value.isEmpty()) {
                continue;
            }
            query.append(query.isEmpty() ? '?' : '&')
                    .append(encode(key))
                    .append('=')
                    .append(encode(value));
        }
        return query.toString();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String trimTrailingSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String abbreviate(String text) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        String single = text.replaceAll("\\s+", " ");
        return single.length() > 120 ? single.substring(0, 120) + "…" : single;
    }

    record Envelope(boolean success, int code, String message, JsonNode data) {}
}
