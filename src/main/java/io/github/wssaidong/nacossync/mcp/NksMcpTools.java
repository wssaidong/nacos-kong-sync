package io.github.wssaidong.nacossync.mcp;

import io.github.wssaidong.nacossync.client.ApiClientException;
import io.github.wssaidong.nacossync.client.NksApiClient;
import io.github.wssaidong.nacossync.client.RequestBodies;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * MCP 工具面(issue 24,规则工具见 issue 27):语义与 REST 一致;上游失败返回可读 error,进程不退出。
 */
public final class NksMcpTools {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private NksMcpTools() {}

    public static List<SyncToolSpecification> build(NksApiClient client) {
        List<SyncToolSpecification> tools = new ArrayList<>();
        tools.addAll(subscriptionTools(client));
        tools.add(tool(client, "registry_list", "列出注册中心", props(), List.of(), args -> client.listRegistries()));
        tools.add(tool(
                client,
                "registry_notify",
                "通知注册中心实例变更,按服务触发对账",
                props(entry("name", str("注册中心名")), entry("services", arrayOfStr("受影响服务,缺省为全部"))),
                List.of("name"),
                args -> client.notifyRegistry(required(args, "name"), servicesBody(args))));
        tools.add(tool(
                client,
                "kong_cluster_list",
                "列出已登记的 Kong 集群(只读)",
                props(),
                List.of(),
                args -> client.listKongClusters()));
        return tools;
    }

    private static List<SyncToolSpecification> subscriptionTools(NksApiClient client) {
        List<SyncToolSpecification> tools = new ArrayList<>();
        tools.addAll(subscriptionReadTools(client));
        tools.addAll(subscriptionWriteTools(client));
        return tools;
    }

    private static List<SyncToolSpecification> subscriptionReadTools(NksApiClient client) {
        List<SyncToolSpecification> tools = new ArrayList<>();
        tools.add(tool(
                client,
                "subscription_list",
                "列出订阅(kong/registry 可选过滤)",
                props(entry("kong", str("Kong 集群名过滤")), entry("registry", str("注册中心名过滤"))),
                List.of(),
                args -> client.listSubscriptions(arg(args, "kong"), arg(args, "registry"))));
        tools.add(tool(
                client,
                "subscription_get",
                "查看订阅详情",
                props(entry("name", str("订阅名"))),
                List.of("name"),
                args -> client.getSubscription(required(args, "name"))));
        tools.add(tool(
                client,
                "subscription_status",
                "查看订阅同步状态",
                props(entry("name", str("订阅名"))),
                List.of("name"),
                args -> client.subscriptionStatus(required(args, "name"))));
        tools.add(tool(
                client,
                "subscription_events",
                "查看订阅的 target 变更事件",
                props(
                        entry("name", str("订阅名")),
                        entry("service", str("按服务名过滤")),
                        entry("cluster", str("按目标 Kong 集群名过滤")),
                        entry("limit", intg("最多返回条数"))),
                List.of("name"),
                args -> client.subscriptionEvents(
                        required(args, "name"), arg(args, "service"), arg(args, "cluster"), intArg(args, "limit"))));
        tools.add(tool(
                client,
                "subscription_sync",
                "立即触发一次全量对账",
                props(entry("name", str("订阅名")), entry("services", arrayOfStr("仅对账的服务列表,缺省为全部"))),
                List.of("name"),
                args -> client.syncSubscription(required(args, "name"), servicesBody(args))));
        return tools;
    }

    private static List<SyncToolSpecification> subscriptionWriteTools(NksApiClient client) {
        List<SyncToolSpecification> tools = new ArrayList<>();
        tools.add(tool(
                client,
                "subscription_create",
                "新增订阅",
                subscriptionWriteSchema(),
                List.of("name", "kong_cluster", "registry", "services"),
                args -> client.createSubscription(writeBody(args))));
        tools.add(tool(
                client,
                "subscription_update",
                "更新订阅(仅提交给定字段)",
                subscriptionWriteSchema(),
                List.of("name"),
                args -> client.updateSubscription(required(args, "name"), writeBody(args))));
        tools.add(tool(
                client,
                "subscription_delete",
                "删除订阅(cleanup 连带清理,dryRun 预演)",
                props(
                        entry("name", str("订阅名")),
                        entry("cleanup", bool("同时清理本工具创建的 upstream")),
                        entry("dryRun", bool("仅预演清理,不实际删除"))),
                List.of("name"),
                args -> client.deleteSubscription(
                        required(args, "name"), boolArg(args, "cleanup"), boolArg(args, "dryRun"))));
        tools.add(tool(
                client,
                "subscription_resume",
                "恢复 cleaning_failed 状态的订阅(action=resume_sync 重启引擎保留绑定;continue_cleanup 继续清理直到完成并删除)",
                props(entry("name", str("订阅名")), entry("action", str("resume_sync 或 continue_cleanup"))),
                List.of("name", "action"),
                args -> client.resumeSubscription(required(args, "name"), required(args, "action"))));
        tools.addAll(replicationTargetTools(client));
        return tools;
    }

    private static List<SyncToolSpecification> replicationTargetTools(NksApiClient client) {
        List<SyncToolSpecification> tools = new ArrayList<>();
        tools.add(tool(
                client,
                "subscription_targets_list",
                "列出订阅的复制目标 Kong 集群",
                props(entry("name", str("订阅名"))),
                List.of("name"),
                args -> client.listReplicationTargets(required(args, "name"))));
        tools.add(tool(
                client,
                "subscription_targets_add",
                "为订阅增加一个复制目标 Kong 集群(多集群容灾复制)",
                props(
                        entry("name", str("订阅名")),
                        entry("kong_cluster", str("目标 Kong 集群名")),
                        entry("sync_policy", str("该目标的 sync_policy JSON 字符串,覆盖订阅策略")),
                        entry("enabled", bool("是否启用(默认 true)"))),
                List.of("name", "kong_cluster"),
                args -> client.addReplicationTarget(
                        required(args, "name"),
                        RequestBodies.replicationTargetBody(
                                required(args, "kong_cluster"),
                                arg(args, "sync_policy"),
                                boolOrNull(args, "enabled")))));
        tools.add(tool(
                client,
                "subscription_targets_update",
                "更新订阅的复制目标(仅提交给定字段)",
                props(
                        entry("name", str("订阅名")),
                        entry("kong_cluster", str("目标 Kong 集群名")),
                        entry("sync_policy", str("该目标的 sync_policy JSON 字符串")),
                        entry("enabled", bool("是否启用"))),
                List.of("name", "kong_cluster"),
                args -> client.updateReplicationTarget(
                        required(args, "name"),
                        required(args, "kong_cluster"),
                        RequestBodies.replicationTargetBody(
                                null, arg(args, "sync_policy"), boolOrNull(args, "enabled")))));
        tools.add(tool(
                client,
                "subscription_targets_remove",
                "移除订阅的复制目标",
                props(entry("name", str("订阅名")), entry("kong_cluster", str("目标 Kong 集群名"))),
                List.of("name", "kong_cluster"),
                args -> client.deleteReplicationTarget(required(args, "name"), required(args, "kong_cluster"))));
        return tools;
    }

    private interface ClientCall {

        JsonNode invoke(Map<String, Object> args);
    }

    private static SyncToolSpecification tool(
            NksApiClient client,
            String name,
            String description,
            Map<String, Object> schema,
            List<String> required,
            ClientCall call) {
        if (!required.isEmpty()) {
            schema.put("required", required);
        }
        Tool toolSpec = Tool.builder()
                .name(name)
                .description(description)
                .inputSchema(schema)
                .build();
        return SyncToolSpecification.builder()
                .tool(toolSpec)
                .callHandler((exchange, request) -> invokeSafely(call, request))
                .build();
    }

    @SuppressWarnings("IllegalCatch")
    private static CallToolResult invokeSafely(ClientCall call, CallToolRequest request) {
        try {
            JsonNode data = call.invoke(request.arguments() == null ? Map.of() : request.arguments());
            String text = data == null ? "ok" : MAPPER.writeValueAsString(data);
            return CallToolResult.builder().addTextContent(text).build();
        } catch (Exception e) {
            return CallToolResult.builder()
                    .addTextContent("error: " + e.getMessage())
                    .isError(true)
                    .build();
        }
    }

    private static Map<String, Object> subscriptionWriteSchema() {
        return props(
                entry("name", str("订阅名")),
                entry("kong_cluster", str("Kong 集群名")),
                entry("registry", str("注册中心名")),
                entry("services", str("服务清单:逗号分隔字符串,或 JSON 数组/对象")),
                entry("namespace", str("命名空间(默认 public)")),
                entry("group", str("分组")),
                entry("adopt_existing", bool("接管既有 upstream")),
                entry("empty_grace_sec", intg("空列表宽限期(秒)")),
                entry("enabled", bool("是否启用(默认 true)")),
                entry("upstream_config", str("upstream 配置 JSON 字符串")),
                entry("sync_policy", str("同步策略 JSON 字符串")),
                entry("notifications", str("订阅级告警 webhook 配置 JSON 字符串,空数组即清除")));
    }

    private static JsonNode writeBody(Map<String, Object> args) {
        return RequestBodies.subscription()
                .name(arg(args, "name"))
                .kongCluster(arg(args, "kong_cluster"))
                .registry(arg(args, "registry"))
                .namespace(arg(args, "namespace"))
                .group(arg(args, "group"))
                .services(arg(args, "services"))
                .adoptExisting(boolOrNull(args, "adopt_existing"))
                .emptyGraceSec(intArg(args, "empty_grace_sec"))
                .enabled(boolOrNull(args, "enabled"))
                .upstreamConfig(arg(args, "upstream_config"))
                .syncPolicy(arg(args, "sync_policy"))
                .notifications(arg(args, "notifications"))
                .build();
    }

    private static JsonNode servicesBody(Map<String, Object> args) {
        Object raw = args.get("services");
        if (raw == null) {
            return null;
        }
        List<String> services = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                services.add(String.valueOf(item));
            }
        } else {
            for (String item : String.valueOf(raw).split(",")) {
                if (!item.isBlank()) {
                    services.add(item.trim());
                }
            }
        }
        return RequestBodies.servicesBody(services);
    }

    private static String required(Map<String, Object> args, String key) {
        String value = arg(args, key);
        if (value == null || value.isBlank()) {
            throw new ApiClientException("missing required argument: " + key);
        }
        return value;
    }

    private static String arg(Map<String, Object> args, String key) {
        Object raw = args.get(key);
        return raw == null ? null : String.valueOf(raw);
    }

    private static Boolean boolOrNull(Map<String, Object> args, String key) {
        Object raw = args.get(key);
        return raw == null ? null : Boolean.parseBoolean(String.valueOf(raw));
    }

    private static boolean boolArg(Map<String, Object> args, String key) {
        return Boolean.TRUE.equals(boolOrNull(args, key));
    }

    private static Integer intArg(Map<String, Object> args, String key) {
        Object raw = args.get(key);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Number number) {
            return number.intValue();
        }
        return Integer.valueOf(String.valueOf(raw));
    }

    @SafeVarargs
    private static Map<String, Object> props(Map.Entry<String, Map<String, Object>>... entries) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        Map<String, Object> properties = new LinkedHashMap<>();
        for (var entry : entries) {
            properties.put(entry.getKey(), entry.getValue());
        }
        schema.put("properties", properties);
        return schema;
    }

    private static Map.Entry<String, Map<String, Object>> entry(String key, Map<String, Object> value) {
        return Map.entry(key, value);
    }

    private static Map<String, Object> str(String description) {
        return typed("string", description);
    }

    private static Map<String, Object> bool(String description) {
        return typed("boolean", description);
    }

    private static Map<String, Object> intg(String description) {
        return typed("integer", description);
    }

    private static Map<String, Object> arrayOfStr(String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "array");
        schema.put("description", description);
        schema.put("items", Map.of("type", "string"));
        return schema;
    }

    private static Map<String, Object> typed(String type, String description) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", type);
        schema.put("description", description);
        return schema;
    }
}
