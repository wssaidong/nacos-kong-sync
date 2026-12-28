package io.github.wssaidong.nacossync.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.github.wssaidong.nacossync.domain.CanaryPolicy;
import io.github.wssaidong.nacossync.domain.InstanceFilter;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.ReplicationRule;
import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.TargetOverride;
import io.github.wssaidong.nacossync.domain.TargetTagRule;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.Vport;
import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.store.TargetEvent;
import io.github.wssaidong.nacossync.sync.SubscriptionStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * 管理 API 的请求/响应模型(字段名由全局 SNAKE_CASE 转成 snake_case)。
 */
public final class ApiModels {

    private ApiModels() {}

    public record Options(Integer timeoutSec, Boolean tlsInsecureSkipVerify, String contextPath) {}

    public record KongClusterRequest(
            String name,
            String adminUrl,
            String workspace,
            String authHeader,
            String secretEnv,
            Boolean readonly,
            Integer timeoutSec,
            Boolean tlsInsecureSkipVerify,
            Options options) {

        Integer effectiveTimeoutSec() {
            return timeoutSec != null ? timeoutSec : (options == null ? null : options.timeoutSec());
        }

        Boolean effectiveTlsInsecureSkipVerify() {
            return tlsInsecureSkipVerify != null
                    ? tlsInsecureSkipVerify
                    : (options == null ? null : options.tlsInsecureSkipVerify());
        }
    }

    public record RegistryRequest(
            String name,
            String type,
            List<String> addresses,
            String version,
            String transport,
            Integer pollIntervalSec,
            String username,
            String secretEnv,
            String contextPath,
            Integer timeoutSec,
            Boolean tlsInsecureSkipVerify,
            Options options,
            VportView vport) {

        String effectiveContextPath() {
            return contextPath != null ? contextPath : (options == null ? null : options.contextPath());
        }

        Integer effectiveTimeoutSec() {
            return timeoutSec != null ? timeoutSec : (options == null ? null : options.timeoutSec());
        }

        Boolean effectiveTlsInsecureSkipVerify() {
            return tlsInsecureSkipVerify != null
                    ? tlsInsecureSkipVerify
                    : (options == null ? null : options.tlsInsecureSkipVerify());
        }
    }

    public record UpstreamConfigView(
            String algorithm,
            String hashOn,
            String hashFallback,
            String hashOnHeader,
            String hashFallbackHeader,
            Integer slots,
            Map<String, Object> healthchecks) {

        public UpstreamConfig toDomain() {
            UpstreamConfig config = new UpstreamConfig(
                    algorithm, hashOn, hashFallback, hashOnHeader, hashFallbackHeader, slots, healthchecks);
            if (slots != null && (slots < 1 || slots > 1000000)) {
                throw ApiException.badRequest("upstream_config.slots must be between 1 and 1000000");
            }
            return config;
        }
    }

    public record InstanceFilterView(
            Map<String, String> metadataInclude,
            Map<String, String> metadataExclude,
            List<String> clustersInclude,
            List<String> clustersExclude) {

        public InstanceFilter toDomain() {
            validateMetadata(metadataInclude, "filters.metadata_include");
            validateMetadata(metadataExclude, "filters.metadata_exclude");
            return new InstanceFilter(metadataInclude, metadataExclude, clustersInclude, clustersExclude);
        }

        private static void validateMetadata(Map<String, String> metadata, String field) {
            if (metadata == null) {
                return;
            }
            for (Map.Entry<String, String> entry : metadata.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    throw ApiException.badRequest(field + " must not contain blank metadata keys");
                }
            }
        }
    }

    public record TargetTagRuleView(Map<String, String> fromMetadata, List<String> fixed) {

        public TargetTagRule toDomain() {
            if (fromMetadata != null) {
                for (Map.Entry<String, String> entry : fromMetadata.entrySet()) {
                    if (entry.getKey() == null || entry.getKey().isBlank()) {
                        throw ApiException.badRequest("target_tags.from_metadata must not contain blank keys");
                    }
                }
            }
            if (fixed != null) {
                for (String tag : fixed) {
                    if (tag == null || tag.isBlank()) {
                        throw ApiException.badRequest("target_tags.fixed must not contain blank tags");
                    }
                }
            }
            return new TargetTagRule(fromMetadata, fixed);
        }
    }

    /** 金丝雀发布分组(issue 28):match.metadata 单条件 key=value + weight_percent(0-100)。 */
    public record CanaryView(MatchView match, Integer weightPercent) {

        public CanaryPolicy toDomain() {
            try {
                return new CanaryPolicy(match == null ? null : match.toDomain(), weightPercent).validated();
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest(e.getMessage());
            }
        }

        public static CanaryView from(CanaryPolicy canary) {
            if (canary == null) {
                return null;
            }
            return new CanaryView(
                    canary.match() == null ? null : new MatchView(canary.match().metadata()), canary.weightPercent());
        }

        public record MatchView(Map<String, String> metadata) {

            public CanaryPolicy.MatchRule toDomain() {
                return new CanaryPolicy.MatchRule(metadata);
            }
        }
    }

    public record SyncPolicyView(
            String weightStrategy,
            Double fixedWeight,
            InstanceFilterView filters,
            TargetTagRuleView targetTags,
            Integer drainSec,
            Boolean reconcileUpstreamConfig,
            CanaryView canary) {

        public SyncPolicy toDomain() {
            try {
                return new SyncPolicy(
                                weightStrategy,
                                fixedWeight,
                                filters == null ? null : filters.toDomain(),
                                targetTags == null ? null : targetTags.toDomain(),
                                drainSec,
                                reconcileUpstreamConfig,
                                canary == null ? null : canary.toDomain())
                        .validated();
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest(e.getMessage());
            }
        }
    }

    /** 订阅级告警 webhook 条目(issue 29):url 必须为 http(s),format 缺省 generic,events 缺省订阅全部。 */
    public record WebhookEndpointView(String url, String format, List<String> events) {

        public WebhookEndpoint toDomain() {
            try {
                return new WebhookEndpoint(url, format, events).validated();
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest(e.getMessage());
            }
        }

        public static WebhookEndpointView from(WebhookEndpoint endpoint) {
            return new WebhookEndpointView(
                    endpoint.url(),
                    endpoint.format(),
                    endpoint.events() == null || endpoint.events().isEmpty() ? null : endpoint.events());
        }
    }

    public record SubscriptionRequest(
            String name,
            String kongCluster,
            String registry,
            String namespace,
            String group,
            JsonNode services,
            Boolean adoptExisting,
            UpstreamConfigView upstreamConfig,
            Integer emptyGraceSec,
            Boolean enabled,
            SyncPolicyView syncPolicy,
            List<WebhookEndpointView> notifications) {

        public boolean isWildcard() {
            if (services == null || services.isNull()) {
                return false;
            }
            if (services.isString()) {
                return "*".equals(services.asText("").trim());
            }
            return services.isArray()
                    && services.size() == 1
                    && services.get(0).isString()
                    && "*".equals(services.get(0).asText("").trim());
        }

        public List<ServiceRef> parseServices() {
            if (services == null || services.isNull()) {
                throw ApiException.badRequest("services is required");
            }
            List<ServiceRef> refs = new java.util.ArrayList<>();
            if (services.isArray()) {
                for (JsonNode node : services) {
                    if (!node.isString() || node.asText().isBlank()) {
                        throw ApiException.badRequest("services array must contain non-empty strings");
                    }
                    refs.add(ServiceRef.of(node.asText()));
                }
            } else if (services.isObject()) {
                for (Map.Entry<String, JsonNode> entry : services.properties()) {
                    if (entry.getKey().isBlank()) {
                        throw ApiException.badRequest("service name in services map must not be blank");
                    }
                    JsonNode value = entry.getValue();
                    if (value.isNull() || (value.isString() && value.asText().isBlank())) {
                        refs.add(ServiceRef.of(entry.getKey()));
                    } else if (value.isString()) {
                        refs.add(new ServiceRef(entry.getKey(), value.asText()));
                    } else {
                        throw ApiException.badRequest("services map values must be upstream name strings");
                    }
                }
            } else {
                throw ApiException.badRequest("services must be an array or an object");
            }
            if (refs.isEmpty()) {
                throw ApiException.badRequest("services must not be empty");
            }
            return refs;
        }
    }

    public record SyncRequest(List<String> services) {}

    /** 复制规则配置覆盖(issue 27):当前仅支持 sync_policy,为空即沿用订阅自身策略。 */
    public record RuleOverrideView(SyncPolicyView syncPolicy) {

        public TargetOverride toDomain() {
            try {
                return new TargetOverride(syncPolicy == null ? null : syncPolicy.toDomain()).validated();
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest(e.getMessage());
            }
        }

        public static RuleOverrideView from(TargetOverride override) {
            if (override == null || override.syncPolicy() == null) {
                return null;
            }
            return new RuleOverrideView(new SyncPolicyView(
                    override.syncPolicy().weightStrategy(),
                    override.syncPolicy().fixedWeight(),
                    override.syncPolicy().filters() == null
                            ? null
                            : new InstanceFilterView(
                                    override.syncPolicy().filters().metadataInclude(),
                                    override.syncPolicy().filters().metadataExclude(),
                                    override.syncPolicy().filters().clustersInclude(),
                                    override.syncPolicy().filters().clustersExclude()),
                    override.syncPolicy().targetTags() == null
                            ? null
                            : new TargetTagRuleView(
                                    override.syncPolicy().targetTags().fromMetadata(),
                                    override.syncPolicy().targetTags().fixed()),
                    override.syncPolicy().drainSec(),
                    override.syncPolicy().reconcileUpstreamConfig(),
                    CanaryView.from(override.syncPolicy().canary())));
        }
    }

    /** 复制规则请求(issue 27):kong_cluster 为目标集群,同一订阅内唯一且不能等于主集群。 */
    public record ReplicationTargetRequest(String kongCluster, RuleOverrideView configOverride, Boolean enabled) {}

    public record ReplicationTargetView(String kongCluster, TargetOverride configOverride, boolean enabled) {

        public static ReplicationTargetView from(ReplicationRule rule) {
            return new ReplicationTargetView(
                    rule.kongCluster(),
                    rule.configOverride() == null ? TargetOverride.EMPTY : rule.configOverride(),
                    rule.enabled());
        }
    }

    /** webhook 实例变更通知(issue 13):services 为空表示全部服务都对账。 */
    public record RegistryNotifyRequest(List<String> services) {}

    public record KongClusterView(
            String name,
            String adminUrl,
            String workspace,
            String authHeader,
            String secretEnv,
            int timeoutSec,
            boolean tlsInsecureSkipVerify,
            boolean readonly,
            String version) {

        public static KongClusterView from(KongCluster cluster) {
            return new KongClusterView(
                    cluster.name(),
                    cluster.adminUrl(),
                    cluster.workspace(),
                    cluster.authHeader(),
                    cluster.secretEnv(),
                    cluster.timeoutSec(),
                    cluster.tlsInsecureSkipVerify(),
                    cluster.readonly(),
                    cluster.version());
        }
    }

    public record RegistryView(
            String name,
            String type,
            List<String> addresses,
            String version,
            String transport,
            String effectiveTransport,
            int pollIntervalSec,
            String username,
            String secretEnv,
            String contextPath,
            int timeoutSec,
            boolean tlsInsecureSkipVerify,
            VportView vport) {

        public static RegistryView from(Registry registry) {
            return new RegistryView(
                    registry.name(),
                    registry.type(),
                    registry.addresses(),
                    registry.version(),
                    registry.transport().name().toLowerCase(java.util.Locale.ROOT),
                    registry.effectiveTransport(),
                    registry.pollIntervalSec(),
                    registry.username(),
                    registry.secretEnv(),
                    registry.contextPath(),
                    registry.timeoutSec(),
                    registry.tlsInsecureSkipVerify(),
                    VportView.from(registry.vport()));
        }
    }

    public record ServiceRefView(String service, String upstream) {}

    public record SubscriptionView(
            String name,
            String kongCluster,
            String registry,
            String namespace,
            String group,
            List<ServiceRefView> services,
            boolean adoptExisting,
            UpstreamConfig upstreamConfig,
            int emptyGraceSec,
            boolean enabled,
            boolean discoverAll,
            SyncPolicy syncPolicy,
            List<WebhookEndpointView> notifications,
            List<ReplicationTargetView> targets) {

        /** targets 仅在订阅配置了复制规则时非空;notifications(issue 29)同理,未配置即省略保持既有响应结构。 */
        public static SubscriptionView from(
                Subscription subscription, Map<String, String> resolved, List<ReplicationTargetView> targets) {
            List<ServiceRefView> services = new java.util.ArrayList<>();
            for (ServiceRef ref : subscription.services()) {
                services.add(new ServiceRefView(ref.service(), resolved.get(ref.service())));
            }
            List<WebhookEndpointView> notifications = subscription.notifications() == null
                            || subscription.notifications().isEmpty()
                    ? null
                    : subscription.notifications().stream()
                            .map(WebhookEndpointView::from)
                            .toList();
            return new SubscriptionView(
                    subscription.name(),
                    subscription.kongCluster(),
                    subscription.registry(),
                    subscription.namespace(),
                    subscription.group(),
                    services,
                    subscription.adoptExisting(),
                    subscription.upstreamConfig(),
                    subscription.emptyGraceSec(),
                    subscription.enabled(),
                    subscription.discoverAll(),
                    subscription.syncPolicy(),
                    notifications,
                    targets == null || targets.isEmpty() ? null : targets);
        }
    }

    public record VportServiceView(String name, Integer value) {}

    public record VportView(
            @com.fasterxml.jackson.annotation.JsonProperty("default")
            @com.fasterxml.jackson.annotation.JsonAlias("default_port")
            Integer defaultPort,

            List<VportServiceView> services) {

        public Vport toDomain() {
            int defaultPortValue = defaultPort == null ? 0 : defaultPort;
            if (defaultPortValue != 0 && !Vport.isValidPort(defaultPortValue)) {
                throw ApiException.badRequest("vport.default must be between 1 and 65535");
            }
            Map<String, Integer> servicePorts = new LinkedHashMap<>();
            if (services != null) {
                for (VportServiceView service : services) {
                    if (service.name() == null || service.name().isBlank()) {
                        throw ApiException.badRequest("vport.services[].name must not be blank");
                    }
                    if (service.value() == null || !Vport.isValidPort(service.value())) {
                        throw ApiException.badRequest("vport.services[].value must be between 1 and 65535");
                    }
                    String name = service.name().trim();
                    if (servicePorts.keySet().stream().anyMatch(existing -> existing.equalsIgnoreCase(name))) {
                        throw ApiException.badRequest("vport.services contains duplicate name [" + name + "]");
                    }
                    servicePorts.put(name, service.value());
                }
            }
            if (defaultPortValue == 0 && servicePorts.isEmpty()) {
                return Vport.NONE;
            }
            return new Vport(defaultPortValue, servicePorts);
        }

        public static VportView from(Vport vport) {
            if (vport == null || !vport.isConfigured()) {
                return null;
            }
            List<VportServiceView> services = vport.services().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .map(entry -> new VportServiceView(entry.getKey(), entry.getValue()))
                    .toList();
            return new VportView(vport.defaultPort() > 0 ? vport.defaultPort() : null, services);
        }
    }

    public record KongClusterStatusView(
            String name,
            boolean connected,
            String version,
            boolean readonly,
            boolean tlsInsecureSkipVerify,
            String error,
            List<SubscriptionStatus> subscriptions) {}

    public record RegistryStatusView(
            String name,
            String type,
            boolean connected,
            String version,
            String transport,
            String effectiveTransport,
            boolean tlsInsecureSkipVerify,
            String error,
            List<SubscriptionStatus> subscriptions) {}

    public record TargetEventView(
            long id,
            String subscription,
            String service,
            String upstream,
            String cluster,
            String action,
            String target,
            String targetId,
            Integer weightBefore,
            Integer weightAfter,
            String createdAt) {

        public static TargetEventView from(TargetEvent event) {
            return new TargetEventView(
                    event.id(),
                    event.subscription(),
                    event.service(),
                    event.upstream(),
                    event.cluster(),
                    event.action(),
                    event.target(),
                    event.targetId(),
                    event.weightBefore(),
                    event.weightAfter(),
                    event.createdAt());
        }
    }

    public record TriggeredView(List<String> triggered) {}

    /** 清理失败恢复请求(issue 34 方案 A):action 二选一,resume_sync 恢复同步保留绑定,continue_cleanup 继续清理直到完成。 */
    public record ResumeRequest(String action) {}

    /** 清理失败恢复结果:resume_sync 返回恢复后的状态,continue_cleanup 返回清理报告,二者必有一空。 */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ResumeView(String action, SubscriptionStatus status, SubscriptionCleanupView cleanup) {}

    /** 解绑清理报告(issue 22):deleted 为已删/将删清单,skipped 为被 Kong Service 引用跳过,warnings 为非本工具命名规范;targets 为按集群明细(issue 27),单目标订阅为 null 保持既有结构。 */
    public record SubscriptionCleanupView(
            String subscription,
            boolean dryRun,
            List<CleanupUpstreamView> deleted,
            List<CleanupSkippedView> skipped,
            List<CleanupWarningView> warnings,
            List<CleanupTargetView> targets) {}

    public record CleanupTargetView(
            String cluster,
            List<CleanupUpstreamView> deleted,
            List<CleanupSkippedView> skipped,
            List<CleanupWarningView> warnings) {}

    public record CleanupUpstreamView(String upstream, List<String> targets) {}

    public record CleanupSkippedView(String upstream, String reason, List<String> referencedBy) {}

    public record CleanupWarningView(String upstream, String reason) {}
}
