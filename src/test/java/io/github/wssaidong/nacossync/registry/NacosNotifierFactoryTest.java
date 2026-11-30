package io.github.wssaidong.nacossync.registry;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.exception.NacosException;
import com.alibaba.nacos.api.naming.listener.EventListener;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.registry.NacosCredentials.Resolved;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/**
 * 客户端创建参数按设计落位:地址逗号拼接、快照目录、缓存目录按(注册中心, namespace)区分、空推送保护开、自带指标关;
 * 凭据只在有用户名时带;创建失败包成 NacosRequestException。
 */
class NacosNotifierFactoryTest {

    private static Registry registry() {
        return new Registry(
                "reg-a",
                List.of("10.0.0.1:8848", "10.0.0.2:8848"),
                "2.x",
                RegistryTransport.AUTO,
                10,
                null,
                null,
                "/nacos",
                5,
                false);
    }

    private static NacosNotifierFactory factory(List<Properties> seen) {
        return new NacosNotifierFactory(
                props -> {
                    seen.add(props);
                    return new NoopHandle();
                },
                "/var/lib/nks");
    }

    @Test
    void createSetsClientPropertiesWithoutCredentials() {
        List<Properties> seen = new ArrayList<>();
        factory(seen).create(registry(), "public", new Resolved("", ""));
        Properties p = seen.get(0);
        assertThat(p.getProperty(PropertyKeyConst.SERVER_ADDR)).isEqualTo("10.0.0.1:8848,10.0.0.2:8848");
        assertThat(p.getProperty(PropertyKeyConst.NAMESPACE)).isEqualTo("public");
        assertThat(p.getProperty("JM.SNAPSHOT.PATH")).isEqualTo("/var/lib/nks");
        assertThat(p.getProperty(PropertyKeyConst.NAMING_CACHE_REGISTRY_DIR)).isEqualTo("reg-a/public");
        assertThat(p.getProperty(PropertyKeyConst.CONTEXT_PATH)).isEqualTo("/nacos");
        assertThat(p.getProperty(PropertyKeyConst.NAMING_PUSH_EMPTY_PROTECTION)).isEqualTo("false");
        assertThat(p.getProperty(PropertyKeyConst.ENABLE_CLIENT_METRICS)).isEqualTo("false");
        assertThat(p.getProperty(PropertyKeyConst.USERNAME)).isNull();
        assertThat(p.getProperty(PropertyKeyConst.PASSWORD)).isNull();
    }

    @Test
    void createSetsCredentialsWhenUsernamePresent() {
        List<Properties> seen = new ArrayList<>();
        factory(seen).create(registry(), "public", new Resolved("nacos-user", "nacos-pw"));
        assertThat(seen.get(0).getProperty(PropertyKeyConst.USERNAME)).isEqualTo("nacos-user");
        assertThat(seen.get(0).getProperty(PropertyKeyConst.PASSWORD)).isEqualTo("nacos-pw");
    }

    @Test
    void createFailureBecomesNacosRequestException() {
        NacosNotifierFactory failing = new NacosNotifierFactory(
                props -> {
                    throw new NacosException(400, "bad properties");
                },
                "/var/lib/nks");
        assertThatThrownBy(() -> failing.create(registry(), "public", new Resolved("", "")))
                .isInstanceOf(NacosRequestException.class)
                .hasMessageContaining("reg-a")
                .hasMessageContaining("public");
    }

    /** 什么都不做的 NamingServiceHandle,只为撑起工厂的返回值。 */
    private static final class NoopHandle implements NamingServiceHandle {

        @Override
        public void subscribe(String service, String group, EventListener listener) {}

        @Override
        public void unsubscribe(String service, String group, EventListener listener) {}

        @Override
        public void close() {}
    }
}
