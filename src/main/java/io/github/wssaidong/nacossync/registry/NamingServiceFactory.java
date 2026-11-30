package io.github.wssaidong.nacossync.registry;

import com.alibaba.nacos.api.exception.NacosException;
import java.util.Properties;

/**
 * NamingService 创建口:真实实现连 SDK,测试给假实现。
 */
@FunctionalInterface
public interface NamingServiceFactory {

    NamingServiceHandle create(Properties properties) throws NacosException;
}
