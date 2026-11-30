package io.github.wssaidong.nacossync.net;

import java.net.http.HttpClient;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.time.Duration;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * 出站 HTTP 客户端构造:超时默认 10 秒;tls_insecure_skip_verify 只给自签证书环境用(设计第 12 节)。
 * 关闭主机名校验的方式是传入不带 endpoint identification algorithm 的 SSLParameters。
 */
public final class HttpClients {

    private static final int DEFAULT_TIMEOUT_SEC = 10;

    private HttpClients() {}

    public static HttpClient create(int timeoutSec, boolean tlsInsecureSkipVerify) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(timeoutSec <= 0 ? DEFAULT_TIMEOUT_SEC : timeoutSec));
        if (tlsInsecureSkipVerify) {
            builder.sslContext(trustAll()).sslParameters(new SSLParameters());
        }
        return builder.build();
    }

    private static SSLContext trustAll() {
        TrustManager trustAll = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {}

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {trustAll}, new SecureRandom());
            return context;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TLS context unavailable", e);
        }
    }
}
