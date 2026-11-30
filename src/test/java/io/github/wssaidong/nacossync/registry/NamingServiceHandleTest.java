package io.github.wssaidong.nacossync.registry;

import static org.assertj.core.api.Assertions.assertThat;

import com.alibaba.nacos.api.naming.NamingService;
import com.alibaba.nacos.api.naming.listener.EventListener;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** of() 把 subscribe/unsubscribe/close 一路转给底层 NamingService(close 映射到 shutDown)。 */
class NamingServiceHandleTest {

    @Test
    void ofDelegatesEveryCallToNamingService() throws Exception {
        List<String> calls = new ArrayList<>();
        NamingService namingService = (NamingService) Proxy.newProxyInstance(
                NamingService.class.getClassLoader(), new Class<?>[] {NamingService.class}, (proxy, method, args) -> {
                    calls.add(method.getName());
                    return null;
                });
        NamingServiceHandle handle = NamingServiceHandle.of(namingService);
        EventListener listener = event -> {};
        handle.subscribe("demo-svc", "DEFAULT_GROUP", listener);
        handle.unsubscribe("demo-svc", "DEFAULT_GROUP", listener);
        handle.close();
        assertThat(calls).containsExactly("subscribe", "unsubscribe", "shutDown");
    }
}
