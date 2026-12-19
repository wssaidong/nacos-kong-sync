package io.github.wssaidong.nacossync.registry;

import io.github.wssaidong.nacossync.json.JsonCodec;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * Nacos 服务列表响应解析(Higress 风格自动发现):
 * 1.x/2.x 返回 {"count":N,"doms":[…]}；3.x admin 接口返回 {"code":0,"data":{"pageItems":[{…}],"totalCount":N}}。
 */
final class NacosServiceListParser {

    private NacosServiceListParser() {}

    static Page parseV1(String body) {
        JsonNode root = JsonCodec.MAPPER.readTree(body);
        JsonNode doms = root.path("doms");
        if (!doms.isArray() && root.path("data").isObject()) {
            doms = root.path("data").path("doms");
        }
        List<String> services = new ArrayList<>();
        if (doms.isArray()) {
            for (JsonNode node : doms) {
                String name = serviceName(node);
                if (!name.isEmpty()) {
                    services.add(name);
                }
            }
        }
        int total = root.path("count").asInt(services.size());
        return new Page(services, total);
    }

    static Page parseV3(String body) {
        JsonNode root = JsonCodec.MAPPER.readTree(body);
        int code = root.path("code").asInt(0);
        if (code != 0) {
            throw new NacosRequestException("service list failed with code " + code + ": "
                    + root.path("message").asText());
        }
        JsonNode data = root.path("data");
        JsonNode items = data.isArray() ? data : data.path("pageItems");
        if (!items.isArray()) {
            items = data.path("services");
        }
        if (!items.isArray()) {
            items = data.path("list");
        }
        List<String> services = new ArrayList<>();
        if (items.isArray()) {
            for (JsonNode node : items) {
                String name = serviceName(node);
                if (!name.isEmpty()) {
                    services.add(name);
                }
            }
        }
        int total = data.path("totalCount").asInt(services.size());
        if (total <= 0) {
            total = services.size();
        }
        return new Page(services, total);
    }

    private static String serviceName(JsonNode node) {
        if (node.isTextual()) {
            return node.asText("").trim();
        }
        if (node.isObject()) {
            for (String field : new String[] {"name", "serviceName", "dom"}) {
                String value = node.path(field).asText("").trim();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return "";
    }

    record Page(List<String> services, int totalCount) {}
}
