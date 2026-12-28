package io.github.wssaidong.nacossync.client;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * CLI/MCP 入参到 REST 请求体的组装(字段名与 REST snake_case 一致,空字段不发)。
 */
public final class RequestBodies {

    private static final JsonNodeFactory FACTORY = JsonNodeFactory.instance;

    private RequestBodies() {}

    public static SubscriptionBodyBuilder subscription() {
        return new SubscriptionBodyBuilder();
    }

    public static JsonNode stringArray(List<String> values) {
        var array = FACTORY.arrayNode();
        values.forEach(array::add);
        return array;
    }

    /** {"services": [...]} 形式的触发请求体(sync/notify 共用)。 */
    public static JsonNode servicesBody(List<String> services) {
        ObjectNode body = FACTORY.objectNode();
        body.set("services", stringArray(services));
        return body;
    }

    /** {"action": "..."} 形式的恢复请求体(issue 34):resume_sync 或 continue_cleanup。 */
    public static JsonNode resumeBody(String action) {
        ObjectNode body = FACTORY.objectNode();
        body.put("action", action);
        return body;
    }

    public static JsonNode replicationTargetBody(String kongCluster, String syncPolicy, Boolean enabled) {
        return replicationTarget()
                .kongCluster(kongCluster)
                .syncPolicy(syncPolicy)
                .enabled(enabled)
                .build();
    }

    public static ReplicationTargetBodyBuilder replicationTarget() {
        return new ReplicationTargetBodyBuilder();
    }

    public static final class ReplicationTargetBodyBuilder {

        private String kongCluster;
        private String syncPolicy;
        private Boolean enabled;

        public ReplicationTargetBodyBuilder kongCluster(String value) {
            this.kongCluster = value;
            return this;
        }

        public ReplicationTargetBodyBuilder syncPolicy(String value) {
            this.syncPolicy = value;
            return this;
        }

        public ReplicationTargetBodyBuilder enabled(Boolean value) {
            this.enabled = value;
            return this;
        }

        public JsonNode build() {
            ObjectNode body = FACTORY.objectNode();
            putIfNotNull(body, "kong_cluster", kongCluster);
            if (syncPolicy != null && !syncPolicy.isBlank()) {
                ObjectNode override = FACTORY.objectNode();
                override.set("sync_policy", parseJson(syncPolicy, "sync-policy"));
                body.set("config_override", override);
            }
            putIfNotNull(body, "enabled", enabled);
            return body;
        }

        private JsonNode parseJson(String json, String field) {
            try {
                return JsonMapper.builder().build().readTree(json);
            } catch (JacksonException e) {
                throw new ApiClientException("--" + field + " is not valid JSON: " + e.getMessage(), null, e);
            }
        }
    }

    public static final class SubscriptionBodyBuilder {

        private String name;
        private String kongCluster;
        private String registry;
        private String namespace;
        private String group;
        private String services;
        private Boolean adoptExisting;
        private Integer emptyGraceSec;
        private Boolean enabled;
        private String upstreamConfig;
        private String syncPolicy;
        private String notifications;

        public SubscriptionBodyBuilder name(String value) {
            this.name = value;
            return this;
        }

        public SubscriptionBodyBuilder kongCluster(String value) {
            this.kongCluster = value;
            return this;
        }

        public SubscriptionBodyBuilder registry(String value) {
            this.registry = value;
            return this;
        }

        public SubscriptionBodyBuilder namespace(String value) {
            this.namespace = value;
            return this;
        }

        public SubscriptionBodyBuilder group(String value) {
            this.group = value;
            return this;
        }

        public SubscriptionBodyBuilder services(String value) {
            this.services = value;
            return this;
        }

        public SubscriptionBodyBuilder adoptExisting(Boolean value) {
            this.adoptExisting = value;
            return this;
        }

        public SubscriptionBodyBuilder emptyGraceSec(Integer value) {
            this.emptyGraceSec = value;
            return this;
        }

        public SubscriptionBodyBuilder enabled(Boolean value) {
            this.enabled = value;
            return this;
        }

        public SubscriptionBodyBuilder upstreamConfig(String value) {
            this.upstreamConfig = value;
            return this;
        }

        public SubscriptionBodyBuilder syncPolicy(String value) {
            this.syncPolicy = value;
            return this;
        }

        public SubscriptionBodyBuilder notifications(String value) {
            this.notifications = value;
            return this;
        }

        public JsonNode build() {
            ObjectNode body = FACTORY.objectNode();
            putIfNotNull(body, "name", name);
            putIfNotNull(body, "kong_cluster", kongCluster);
            putIfNotNull(body, "registry", registry);
            putIfNotNull(body, "namespace", namespace);
            putIfNotNull(body, "group", group);
            if (services != null && !services.isBlank()) {
                body.set("services", parseServices(services));
            }
            putIfNotNull(body, "adopt_existing", adoptExisting);
            putIfNotNull(body, "empty_grace_sec", emptyGraceSec);
            putIfNotNull(body, "enabled", enabled);
            putJsonIfPresent(body, "upstream_config", upstreamConfig);
            putJsonIfPresent(body, "sync_policy", syncPolicy);
            putJsonIfPresent(body, "notifications", notifications);
            return body;
        }

        private JsonNode parseServices(String spec) {
            String trimmed = spec.trim();
            if (trimmed.startsWith("[") || trimmed.startsWith("{")) {
                return parseJson(trimmed, "services");
            }
            List<String> items = new ArrayList<>();
            for (String item : trimmed.split(",")) {
                if (!item.isBlank()) {
                    items.add(item.trim());
                }
            }
            var array = FACTORY.arrayNode();
            items.forEach(array::add);
            return array;
        }

        private void putJsonIfPresent(ObjectNode body, String field, String json) {
            if (json != null && !json.isBlank()) {
                body.set(field, parseJson(json, field));
            }
        }

        private JsonNode parseJson(String json, String field) {
            try {
                return JsonMapper.builder().build().readTree(json);
            } catch (JacksonException e) {
                throw new ApiClientException("--" + field + " is not valid JSON: " + e.getMessage(), null, e);
            }
        }
    }

    private static void putIfNotNull(ObjectNode body, String field, Object value) {
        if (value == null) {
            return;
        }
        if (value instanceof String s) {
            body.put(field, s);
        } else if (value instanceof Boolean b) {
            body.put(field, b);
        } else if (value instanceof Integer i) {
            body.put(field, i);
        } else {
            throw new IllegalArgumentException("unsupported body field type: " + value.getClass());
        }
    }
}
