package io.github.wssaidong.nacossync.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 框架异常保持本来状态码并套统一外壳:未知路径 404、方法不对 405;
 * 意外异常兜底 500 且消息不暴露异常类名。
 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:sqlite:target/test-data/nks-error-test.db",
            "nks.data-dir=target/test-data",
            "nks.api-key=test-key-123"
        })
@AutoConfigureMockMvc
class FrameworkErrorWebTest {

    private static final String KEY_HEADER = "X-API-Key";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void unknownPathIs404Envelope() throws Exception {
        mockMvc.perform(get("/api/v1/nonexistent").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("resource not found"))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void unsupportedMethodIs405Envelope() throws Exception {
        mockMvc.perform(patch("/api/v1/kong-clusters").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(405))
                .andExpect(jsonPath("$.message").value("method not allowed"));
    }

    @Test
    void unexpectedExceptionBecomes500WithoutClassName() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler();
        ResponseEntity<ApiResponse<Void>> entity = handler.handleUnexpected(new RuntimeException("boom"));

        assertThat(entity.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(entity.getBody().code()).isEqualTo(500);
        assertThat(entity.getBody().message()).isEqualTo("internal error");
        assertThat(entity.getBody().message()).doesNotContain("RuntimeException");
    }
}
