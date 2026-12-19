package io.github.wssaidong.nacossync.naming;

import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把订阅里 services 的两种写法解析成 服务名 → upstream 名(设计第 11 节)。
 * 显式名字在这里过校验;同步器直接用解析结果。
 */
public final class ServiceUpstreams {

    private ServiceUpstreams() {}

    public static Map<String, String> resolve(Subscription subscription, String registryName) {
        Map<String, String> resolved = new LinkedHashMap<>();
        if (subscription.discoverAll()) {
            return resolved;
        }
        for (ServiceRef ref : subscription.services()) {
            String upstream = ref.upstream() == null
                    ? UpstreamNaming.derive(registryName, subscription.namespace(), subscription.group(), ref.service())
                    : explicit(ref.upstream());
            if (resolved.containsKey(ref.service())) {
                throw new NameValidationException("service [" + ref.service() + "] appears more than once");
            }
            if (resolved.containsValue(upstream)) {
                throw new NameValidationException("upstream [" + upstream + "] resolved twice in one subscription");
            }
            resolved.put(ref.service(), upstream);
        }
        return resolved;
    }

    private static String explicit(String name) {
        UpstreamNaming.validateExplicit(name);
        return name;
    }
}
