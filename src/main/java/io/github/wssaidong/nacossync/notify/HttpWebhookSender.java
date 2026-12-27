package io.github.wssaidong.nacossync.notify;

import io.github.wssaidong.nacossync.net.HttpClients;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * JDK HttpClient 出站(issue 29):POST application/json,非 2xx 视为失败交由通知器重试。
 */
public final class HttpWebhookSender implements QueuedAlertNotifier.Sender {

    private final HttpClient client;
    private final Duration timeout;

    public HttpWebhookSender(int timeoutSec) {
        this.client = HttpClients.create(timeoutSec, false);
        this.timeout = Duration.ofSeconds(timeoutSec <= 0 ? 5 : timeoutSec);
    }

    @Override
    public void send(String url, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("webhook endpoint responded " + response.statusCode());
        }
    }
}
