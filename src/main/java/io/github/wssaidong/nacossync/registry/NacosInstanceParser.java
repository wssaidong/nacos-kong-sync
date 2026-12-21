package io.github.wssaidong.nacossync.registry;

import io.github.wssaidong.nacossync.domain.Instance;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 两套实例列表接口的响应解析(设计第 9 节):
 * 1.x、2.x 返回 {"hosts":[…]},3.x 返回 {"code":…,"data":[…]}。
 * 只挑出 ip、port、weight、healthy、enabled;ip 或 port 缺的条目跳过。
 */
final class NacosInstanceParser {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private NacosInstanceParser() {}

    static List<Instance> parseV1(String body) {
        JsonNode root = MAPPER.readTree(body);
        JsonNode hosts = root.path("hosts");
        List<Instance> instances = new ArrayList<>();
        if (hosts.isArray()) {
            for (JsonNode node : hosts) {
                Instance instance = toInstance(node);
                if (instance != null) {
                    instances.add(instance);
                }
            }
        }
        return instances;
    }

    static List<Instance> parseV3(String body) {
        JsonNode root = MAPPER.readTree(body);
        int code = root.path("code").asInt(0);
        if (code != 0) {
            throw new NacosRequestException("instance list failed with code " + code + ": "
                    + root.path("message").asText());
        }
        JsonNode data = root.path("data");
        List<Instance> instances = new ArrayList<>();
        if (data.isArray()) {
            for (JsonNode node : data) {
                Instance instance = toInstance(node);
                if (instance != null) {
                    instances.add(instance);
                }
            }
        }
        return instances;
    }

    private static Instance toInstance(JsonNode node) {
        String ip = node.path("ip").asText(null);
        if (ip == null || ip.isEmpty() || !node.hasNonNull("port")) {
            return null;
        }
        double weight = node.path("weight").isNumber() ? node.path("weight").doubleValue() : 1.0;
        return new Instance(
                ip,
                node.path("port").asInt(),
                weight,
                node.path("healthy").asBoolean(true),
                node.path("enabled").asBoolean(true),
                node.path("clusterName").asText(null),
                metadata(node));
    }

    private static Map<String, String> metadata(JsonNode node) {
        JsonNode metadata = node.path("metadata");
        if (!metadata.isObject()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : metadata.properties()) {
            if (entry.getValue().isValueNode()) {
                result.put(entry.getKey(), entry.getValue().asText());
            }
        }
        return result;
    }
}
