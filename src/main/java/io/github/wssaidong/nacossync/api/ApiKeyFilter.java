package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.secrets.SecretLookup;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 管理 API 与指标接口统一鉴权:请求头 X-API-Key。
 * 值来自 NKS_API_KEY;没配置时除健康检查外一律 401(设计第 12 节)。
 */
@Component
public class ApiKeyFilter extends OncePerRequestFilter {

    static final String API_KEY_HEADER = "X-API-Key";
    private static final String HEALTH_PREFIX = "/actuator/health";
    private static final Set<String> PUBLIC_CONSOLE_PATHS = Set.of(
            "/",
            "/index.html",
            "/favicon.svg",
            "/assets/styles.css",
            "/assets/api.js",
            "/assets/ui.js",
            "/assets/app.js",
            "/assets/topology.js");
    private static final byte[] UNAUTHORIZED_BODY = String.format(
                    "{\"success\":false,\"code\":%d,\"message\":\"missing or invalid API key\",\"data\":null}",
                    HttpStatus.UNAUTHORIZED.value())
            .getBytes();

    private final String configuredKey;

    ApiKeyFilter(String configuredKey) {
        this(configuredKey, "");
    }

    @Autowired
    ApiKeyFilter(@Value("${nks.api-key:}") String configuredKey, @Value("${nks.secret-dir:}") String secretDir) {
        String key = configuredKey == null ? "" : configuredKey.trim();
        if (key.isEmpty() && secretDir != null && !secretDir.isBlank()) {
            key = new SecretLookup(System::getenv, () -> secretDir)
                    .lookup("NKS_API_KEY")
                    .orElse("");
        }
        this.configuredKey = key.trim();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return path.equals(HEALTH_PREFIX)
                || path.startsWith(HEALTH_PREFIX + "/")
                || PUBLIC_CONSOLE_PATHS.contains(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!isAuthorized(request)) {
            reject(response);
            return;
        }
        chain.doFilter(request, response);
    }

    private boolean isAuthorized(HttpServletRequest request) {
        if (configuredKey.isEmpty()) {
            return false;
        }
        String provided = request.getHeader(API_KEY_HEADER);
        if (provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                configuredKey.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    /** 主应用内的 loopback 调用方(如 /mcp 的 MCP 工具)要过本过滤器,必须用同一把生效 key。 */
    public String effectiveKey() {
        return configuredKey;
    }

    private void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getOutputStream().write(UNAUTHORIZED_BODY);
    }
}
