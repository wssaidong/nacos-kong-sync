package io.github.wssaidong.nacossync.sync;

import cn.hutool.core.util.StrUtil;
import io.github.wssaidong.nacossync.domain.Instance;

/**
 * Higress 风格的服务/实例过滤规则:跳过 consumers: 服务与 mcp-bridge 注册的 MCP 资源实例。
 */
final class DiscoveryFilters {

    private DiscoveryFilters() {}

    static boolean shouldDiscover(String service) {
        return StrUtil.isNotBlank(service) && !service.startsWith("consumers:");
    }

    static boolean isMcpBridgeResource(Instance instance) {
        return "mcp-bridge".equalsIgnoreCase(instance.metadata().get("register-resource"));
    }
}
