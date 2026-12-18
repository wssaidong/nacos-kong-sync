package io.github.wssaidong.nacossync.e2e;

import io.github.wssaidong.nacossync.json.JsonCodec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import tools.jackson.databind.JsonNode;

/**
 * 通过真实 HTTP 端口调用被测应用的管理 API。
 */
final class AppApi {

    private final HttpClient client =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final String baseUrl;
    private final String apiKey;

    AppApi(int port, String apiKey) {
        this.baseUrl = "http://127.0.0.1:" + port;
        this.apiKey = apiKey;
    }

    ApiResult get(String path) throws Exception {
        return request("GET", path, null);
    }

    ApiResult post(String path, Object body) throws Exception {
        return request("POST", path, body == null ? "" : JsonCodec.write(body));
    }

    ApiResult put(String path, Object body) throws Exception {
        return request("PUT", path, JsonCodec.write(body));
    }

    ApiResult delete(String path) throws Exception {
        return request("DELETE", path, null);
    }

    private ApiResult request(String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(30))
                .header("X-API-Key", apiKey)
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        JsonNode json = response.body() == null || response.body().isBlank()
                ? JsonCodec.MAPPER.createObjectNode()
                : JsonCodec.MAPPER.readTree(response.body());
        return new ApiResult(response.statusCode(), json, response.body());
    }

    record ApiResult(int status, JsonNode json, String raw) {
        boolean ok() {
            return status >= 200 && status < 300 && json.path("success").asBoolean(false);
        }

        JsonNode data() {
            return json.path("data");
        }

        String message() {
            return json.path("message").asText("");
        }
    }
}
