package io.github.wssaidong.nacossync.api;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * API Key 过滤器行为:健康检查放行;没配 key 一律 401;配了 key 比对请求头。
 */
class ApiKeyFilterTest {

    private final MockHttpServletResponse response = new MockHttpServletResponse();

    @Test
    void healthEndpointIsAlwaysAllowed() throws ServletException, IOException {
        ApiKeyFilter filter = new ApiKeyFilter("");
        MockHttpServletRequest request = request("/actuator/health", null);
        AtomicBoolean passed = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> passed.set(true));

        assertThat(passed).isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    void withoutConfiguredKeyEverythingElseIsUnauthorized() throws ServletException, IOException {
        ApiKeyFilter filter = new ApiKeyFilter("   ");
        MockHttpServletRequest request = request("/api/v1/subscriptions", null);
        AtomicBoolean passed = new AtomicBoolean(false);

        filter.doFilter(request, response, (req, res) -> passed.set(true));

        assertThat(passed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(response.getContentAsString()).contains("\"code\":401");
    }

    @Test
    void withConfiguredKeyTheHeaderMustMatch() throws ServletException, IOException {
        ApiKeyFilter filter = new ApiKeyFilter("secret-key");
        AtomicBoolean passed = new AtomicBoolean(false);

        filter.doFilter(request("/api/v1/subscriptions", "secret-key"), response, (req, res) -> passed.set(true));
        assertThat(passed).isTrue();

        passed.set(false);
        filter.doFilter(request("/api/v1/subscriptions", "wrong"), response, (req, res) -> passed.set(true));
        assertThat(passed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);

        filter.doFilter(request("/api/v1/subscriptions", null), response, (req, res) -> passed.set(true));
        assertThat(passed).isFalse();
    }

    @Test
    void consoleShellAndAssetsArePublicButApisStayProtected() throws ServletException, IOException {
        ApiKeyFilter filter = new ApiKeyFilter("");
        for (String path : new String[] {"/", "/index.html", "/favicon.svg", "/assets/app.js", "/assets/styles.css"}) {
            MockHttpServletRequest request = request(path, null);
            AtomicBoolean passed = new AtomicBoolean(false);
            filter.doFilter(request, response, (req, res) -> passed.set(true));
            assertThat(passed).as(path).isTrue();
        }
        for (String path :
                new String[] {"/api/v1/kong-clusters", "/actuator/prometheus", "/assets", "/assets/missing.js"}) {
            MockHttpServletRequest request = request(path, null);
            AtomicBoolean passed = new AtomicBoolean(false);
            filter.doFilter(request, response, (req, res) -> passed.set(true));
            assertThat(passed).as(path).isFalse();
            assertThat(response.getStatus()).isEqualTo(401);
        }
    }

    @Test
    void mcpEndpointIsNeverWhitelisted() throws ServletException, IOException {
        ApiKeyFilter filter = new ApiKeyFilter("secret-key");

        assertThat(filter.shouldNotFilter(request("/mcp", null))).isFalse();

        AtomicBoolean passed = new AtomicBoolean(false);
        filter.doFilter(request("/mcp", null), response, (req, res) -> passed.set(true));
        assertThat(passed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);

        filter.doFilter(request("/mcp", "wrong"), response, (req, res) -> passed.set(true));
        assertThat(passed).isFalse();
        assertThat(response.getStatus()).isEqualTo(401);

        filter.doFilter(request("/mcp", "secret-key"), response, (req, res) -> passed.set(true));
        assertThat(passed).isTrue();
    }

    private MockHttpServletRequest request(String path, String key) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        if (key != null) {
            request.addHeader(ApiKeyFilter.API_KEY_HEADER, key);
        }
        return request;
    }
}
