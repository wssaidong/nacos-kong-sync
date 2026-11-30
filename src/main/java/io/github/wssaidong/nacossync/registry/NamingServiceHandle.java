package io.github.wssaidong.nacossync.registry;

import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.listener.EventListener;
import java.util.Properties;

/**
 * NamingService 的薄壳:只露订阅、退订、关连接三个动作,其余逻辑都能用假实现测。
 */
public interface NamingServiceHandle extends AutoCloseable {

    void subscribe(String service, String group, EventListener listener) throws NacosException;

    void unsubscribe(String service, String group, EventListener listener) throws NacosException;

    @Override
    void close() throws NacosException;

    static NamingServiceHandle of(NamingService namingService) {
        return new NamingServiceHandle() {
            @Override
            public void subscribe(String service, String group, EventListener listener) throws NacosException {
                namingService.subscribe(service, group, listener);
            }

            @Override
            public void unsubscribe(String service, String group, EventListener listener) throws NacosException {
                namingService.unsubscribe(service, group, listener);
            }

            @Override
            public void close() throws NacosException {
                namingService.shutDown();
            }
        };
    }

    static NamingServiceHandle fromProperties(Properties properties) throws NacosException {
        return of(com.alibaba.nacos.api.NacosFactory.createNamingService(properties));
    }
}
