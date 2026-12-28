package io.github.wssaidong.nacossync.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.client.RequestBodies.SubscriptionBodyBuilder;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class RequestBodiesTest {

    @Test
    void commaListBecomesArray() {
        JsonNode body = RequestBodies.subscription().services("a, b ,,c").build();

        assertThat(body.get("services").toString()).isEqualTo("[\"a\",\"b\",\"c\"]");
    }

    @Test
    void jsonArrayPassesThroughAsJson() {
        JsonNode body = RequestBodies.subscription().services("[\"a\"]").build();

        assertThat(body.get("services").isArray()).isTrue();
        assertThat(body.get("services").size()).isEqualTo(1);
    }

    @Test
    void objectMapPassesThroughAsJson() {
        JsonNode body = RequestBodies.subscription().services("{\"a\":\"u1\"}").build();

        assertThat(body.get("services").get("a").asText()).isEqualTo("u1");
    }

    @Test
    void nullFieldsAreOmitted() {
        JsonNode body = RequestBodies.subscription().name("demo").build();

        assertThat(body.size()).isEqualTo(1);
        assertThat(body.has("kong_cluster")).isFalse();
    }

    @Test
    void nestedJsonFieldsAreParsed() {
        JsonNode body = RequestBodies.subscription()
                .upstreamConfig("{\"slots\":100}")
                .syncPolicy("{\"drain_sec\":30}")
                .notifications(
                        "[{\"url\":\"http://hook.example\",\"format\":\"dingtalk\",\"events\":[\"sync_failed\"]}]")
                .build();

        assertThat(body.get("upstream_config").get("slots").asInt()).isEqualTo(100);
        assertThat(body.get("sync_policy").get("drain_sec").asInt()).isEqualTo(30);
        assertThat(body.get("notifications").get(0).get("url").asText()).isEqualTo("http://hook.example");
        assertThat(body.get("notifications").get(0).get("events").get(0).asText())
                .isEqualTo("sync_failed");
    }

    /** CLI --sync-policy 与 MCP sync_policy 均以 JSON 字符串透传(issue 28):canary 块原样进请求体。 */
    @Test
    void canaryPolicyJsonPassesThroughForCliAndMcpEntries() {
        String policy = "{\"canary\":{\"match\":{\"metadata\":{\"version\":\"gray\"}},\"weight_percent\":10}}";

        JsonNode body = RequestBodies.subscription().syncPolicy(policy).build();
        assertThat(body.get("sync_policy").get("canary").get("weight_percent").asInt())
                .isEqualTo(10);
        assertThat(body.get("sync_policy")
                        .get("canary")
                        .get("match")
                        .get("metadata")
                        .get("version")
                        .asText())
                .isEqualTo("gray");

        JsonNode override = RequestBodies.replicationTargetBody("kong-b", policy, Boolean.TRUE);
        assertThat(override.get("config_override")
                        .get("sync_policy")
                        .get("canary")
                        .get("weight_percent")
                        .asInt())
                .isEqualTo(10);
    }

    @Test
    void notificationsFieldIsOmittedWhenAbsent() {
        JsonNode body = RequestBodies.subscription().name("demo").build();
        assertThat(body.has("notifications")).isFalse();
    }

    @Test
    void replicationTargetBodyWrapsOverrideAndEnabled() {
        JsonNode body = RequestBodies.replicationTargetBody("kong-b", "{\"drain_sec\":30}", Boolean.TRUE);

        assertThat(body.get("kong_cluster").asText()).isEqualTo("kong-b");
        assertThat(body.get("config_override")
                        .get("sync_policy")
                        .get("drain_sec")
                        .asInt())
                .isEqualTo(30);
        assertThat(body.get("enabled").isBoolean()).isTrue();
    }

    @Test
    void replicationTargetBodyOmitsMissingFields() {
        JsonNode body = RequestBodies.replicationTargetBody("kong-b", null, null);

        assertThat(body.size()).isEqualTo(1);
        assertThat(body.has("config_override")).isFalse();
        assertThat(body.has("enabled")).isFalse();
    }

    @Test
    void replicationTargetInvalidPolicyJsonIsReadableError() {
        assertThatThrownBy(() -> RequestBodies.replicationTargetBody("kong-b", "{bad", null))
                .isInstanceOf(ApiClientException.class)
                .hasMessageContaining("sync-policy")
                .hasMessageContaining("JSON");
    }

    @Test
    void invalidJsonIsReadableError() {
        SubscriptionBodyBuilder builder = new SubscriptionBodyBuilder().services("{\"a\":");

        assertThatThrownBy(builder::build)
                .isInstanceOf(ApiClientException.class)
                .hasMessageContaining("services")
                .hasMessageContaining("JSON");
    }
}
