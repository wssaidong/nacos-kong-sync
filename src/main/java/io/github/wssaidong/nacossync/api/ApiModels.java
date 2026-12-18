package io.github.wssaidong.nacossync.api;

import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.sync.SubscriptionStatus;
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
            List<String> addresses,
            String version,
            String transport,
            Integer pollIntervalSec,
            String username,
            String secretEnv,
            String contextPath,
            Integer timeoutSec,
            Boolean tlsInsecureSkipVerify,
            Options options) {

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
            Map<String, Object> healthchecks) {

        public UpstreamConfig toDomain() {
            return new UpstreamConfig(algorithm, hashOn, hashFallback, hashOnHeader, hashFallbackHeader, healthchecks);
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
            Boolean enabled) {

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

    public record KongClusterView(
            String name,
            String adminUrl,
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
            List<String> addresses,
            String version,
            String transport,
            String effectiveTransport,
            int pollIntervalSec,
            String username,
            String secretEnv,
            String contextPath,
            int timeoutSec,
            boolean tlsInsecureSkipVerify) {

        public static RegistryView from(Registry registry) {
            return new RegistryView(
                    registry.name(),
                    registry.addresses(),
                    registry.version(),
                    registry.transport().name().toLowerCase(java.util.Locale.ROOT),
                    registry.effectiveTransport(),
                    registry.pollIntervalSec(),
                    registry.username(),
                    registry.secretEnv(),
                    registry.contextPath(),
                    registry.timeoutSec(),
                    registry.tlsInsecureSkipVerify());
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
            boolean enabled) {

        public static SubscriptionView from(Subscription subscription, Map<String, String> resolved) {
            List<ServiceRefView> services = new java.util.ArrayList<>();
            for (ServiceRef ref : subscription.services()) {
                services.add(new ServiceRefView(ref.service(), resolved.get(ref.service())));
            }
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
                    subscription.enabled());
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
            boolean connected,
            String version,
            String transport,
            String effectiveTransport,
            boolean tlsInsecureSkipVerify,
            String error,
            List<SubscriptionStatus> subscriptions) {}

    public record TriggeredView(List<String> triggered) {}
}
