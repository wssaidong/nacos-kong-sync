package io.github.wssaidong.nacossync.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 骨架验收:第 7 节的接口路径都在,统一 501;API Key 过滤器按第 12 节生效。
 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:sqlite:target/test-data/nks-web-test.db",
            "nks.data-dir=target/test-data",
            "nks.api-key=test-key-123"
        })
@AutoConfigureMockMvc
class AdminApiWebTest {

    private static final String KEY_HEADER = "X-API-Key";

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthIsOpenToTheWorld() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void prometheusRequiresApiKey() throws Exception {
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/actuator/prometheus").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isOk());
    }

    @Test
    void apiWithoutKeyIsUnauthorizedWithEnvelope() throws Exception {
        mockMvc.perform(get("/api/v1/kong-clusters"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void apiWithWrongKeyIsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/registries").header(KEY_HEADER, "nope")).andExpect(status().isUnauthorized());
    }

    @Test
    void kongClusterEndpointsExistAndAreNotImplemented() throws Exception {
        mockMvc.perform(get("/api/v1/kong-clusters").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented())
                .andExpect(jsonPath("$.code").value(501));
        mockMvc.perform(post("/api/v1/kong-clusters").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(put("/api/v1/kong-clusters/kong-a").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(delete("/api/v1/kong-clusters/kong-a").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(get("/api/v1/kong-clusters/kong-a/status").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
    }

    @Test
    void registryEndpointsExistAndAreNotImplemented() throws Exception {
        mockMvc.perform(get("/api/v1/registries").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(post("/api/v1/registries").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(get("/api/v1/registries/nacos-a").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(put("/api/v1/registries/nacos-a").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(delete("/api/v1/registries/nacos-a").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(get("/api/v1/registries/nacos-a/status").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
    }

    @Test
    void subscriptionEndpointsExistAndAreNotImplemented() throws Exception {
        mockMvc.perform(get("/api/v1/subscriptions").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(post("/api/v1/subscriptions").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(get("/api/v1/subscriptions/demo").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(put("/api/v1/subscriptions/demo").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(delete("/api/v1/subscriptions/demo").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(post("/api/v1/subscriptions/demo/sync").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
        mockMvc.perform(get("/api/v1/subscriptions/demo/status").header(KEY_HEADER, "test-key-123"))
                .andExpect(status().isNotImplemented());
    }
}
