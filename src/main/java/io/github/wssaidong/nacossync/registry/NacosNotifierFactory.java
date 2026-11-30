package io.github.wssaidong.nacossync.registry;

import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.exception.NacosException;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.registry.NacosCredentials.Resolved;
import java.util.Properties;

/**
 * 通知客户端的创建参数(设计第 9 节):
 * 缓存目录指到数据目录并按(注册中心, namespace)区分;空列表推送保持打开;自带指标关掉。
 */
public final class NacosNotifierFactory {

    private final NamingServiceFactory factory;
    private final String dataDir;

    public NacosNotifierFactory(String dataDir) {
        this(NamingServiceHandle::fromProperties, dataDir);
    }

    NacosNotifierFactory(NamingServiceFactory factory, String dataDir) {
        this.factory = factory;
        this.dataDir = dataDir;
    }

    public NacosNotifier create(Registry registry, String namespace, Resolved credentials) {
        Properties properties = new Properties();
        properties.setProperty(PropertyKeyConst.SERVER_ADDR, String.join(",", registry.addresses()));
        properties.setProperty(PropertyKeyConst.NAMESPACE, namespace);
        properties.setProperty("JM.SNAPSHOT.PATH", dataDir);
        properties.setProperty(PropertyKeyConst.NAMING_CACHE_REGISTRY_DIR, registry.name() + "/" + namespace);
        properties.setProperty(PropertyKeyConst.CONTEXT_PATH, registry.contextPath());
        properties.setProperty(PropertyKeyConst.NAMING_PUSH_EMPTY_PROTECTION, "false");
        properties.setProperty(PropertyKeyConst.ENABLE_CLIENT_METRICS, "false");
        if (!credentials.username().isEmpty()) {
            properties.setProperty(PropertyKeyConst.USERNAME, credentials.username());
            properties.setProperty(PropertyKeyConst.PASSWORD, credentials.password());
        }
        try {
            return new NacosNotifier(factory.create(properties));
        } catch (NacosException e) {
            throw new NacosRequestException(
                    "creating naming client for [" + registry.name() + "/" + namespace + "] failed", e);
        }
    }
}
