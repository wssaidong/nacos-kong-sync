package io.github.wssaidong.nacossync.source;

import io.github.wssaidong.nacossync.domain.Instance;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 通用 JSON 实例格式解析(issue 13):{"instances":[…]} 或裸数组,元素字段与 Nacos 一致
 * (ip/port/weight/healthy/enabled/metadata/clusterName)。服务列表同理({"services":[…]} 或裸数组)。
 */
final class InstanceJson {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private InstanceJson() {}

    static List<Instance> parseInstances(String body) {
        JsonNode root = MAPPER.readTree(body);
        JsonNode items = root.path("instances").isArray() ? root.path("instances") : root;
        List<Instance> instances = new ArrayList<>();
        if (items.isArray()) {
            for (JsonNode node : items) {
                Instance instance = toInstance(node);
                if (instance != null) {
                    instances.add(instance);
                }
            }
        }
        return instances;
    }

    static List<String> parseServices(String body) {
        JsonNode root = MAPPER.readTree(body);
        JsonNode items = root.path("services").isArray() ? root.path("services") : root;
        List<String> services = new ArrayList<>();
        if (items.isArray()) {
            for (JsonNode node : items) {
                if (node.isTextual() && !node.asText().isBlank()) {
                    services.add(node.asText());
                }
            }
        }
        return services;
    }

    private static Instance toInstance(JsonNode node) {
        String ip = node.path("ip").asText(null);
        if (ip == null || ip.isEmpty() || !node.hasNonNull("port")) {
            return null;
        }
        double weight = node.path("weight").isNumber() ? node.path("weight").doubleValue() : 1.0;
        Map<String, String> metadata = new LinkedHashMap<>();
        JsonNode meta = node.path("metadata");
        if (meta.isObject()) {
            for (Map.Entry<String, JsonNode> entry : meta.properties()) {
                if (entry.getValue().isValueNode()) {
                    metadata.put(entry.getKey(), entry.getValue().asText());
                }
            }
        }
        return new Instance(
                ip,
                node.path("port").asInt(),
                weight,
                node.path("healthy").asBoolean(true),
                node.path("enabled").asBoolean(true),
                node.path("clusterName").asText(null),
                metadata);
    }
}
