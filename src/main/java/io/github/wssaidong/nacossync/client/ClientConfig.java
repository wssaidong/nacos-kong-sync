package io.github.wssaidong.nacossync.client;

/**
 * CLI/MCP 共用的客户端连接参数解析。
 */
public final class ClientConfig {

    public static final String DEFAULT_SERVER = "http://localhost:8080";

    private ClientConfig() {}

    public static String normalizeServer(String server) {
        if (server == null || server.isBlank()) {
            return DEFAULT_SERVER;
        }
        String trimmed = server.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    /** --api-key 显式指定优先,否则回落 NKS_API_KEY 环境变量。 */
    public static String resolveApiKey(String flagValue, String envValue) {
        if (flagValue != null && !flagValue.isBlank()) {
            return flagValue.trim();
        }
        return envValue == null ? "" : envValue;
    }
}
