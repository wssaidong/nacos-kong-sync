package io.github.wssaidong.nacossync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RegistryTest {

    @Test
    void exposesConfiguredValues() {
        Registry registry = new Registry(
                "nacos-a",
                List.of("127.0.0.1:8848"),
                "2.5.5",
                RegistryTransport.PUSH,
                30,
                "nacos",
                "NACOS_A_PASSWORD",
                "/nacos",
                5,
                false);

        assertThat(registry.name()).isEqualTo("nacos-a");
        assertThat(registry.addresses()).containsExactly("127.0.0.1:8848");
        assertThat(registry.version()).isEqualTo("2.5.5");
        assertThat(registry.transport()).isEqualTo(RegistryTransport.PUSH);
        assertThat(registry.pollIntervalSec()).isEqualTo(30);
        assertThat(registry.username()).isEqualTo("nacos");
        assertThat(registry.secretEnv()).isEqualTo("NACOS_A_PASSWORD");
        assertThat(registry.contextPath()).isEqualTo("/nacos");
        assertThat(registry.timeoutSec()).isEqualTo(5);
        assertThat(registry.tlsInsecureSkipVerify()).isFalse();
    }

    @Test
    void defaultsBlankContextPathAndCopiesAddresses() {
        List<String> addresses = new ArrayList<>(List.of("10.0.0.1:8848"));
        Registry registry = new Registry("r", addresses, null, RegistryTransport.AUTO, 10, null, null, " ", 3, true);

        addresses.add("10.0.0.2:8848");

        assertThat(registry.contextPath()).isEqualTo("/nacos");
        assertThat(registry.addresses()).containsExactly("10.0.0.1:8848");
        assertThat(registry.version()).isNull();
        assertThat(registry.tlsInsecureSkipVerify()).isTrue();
    }

    @Test
    void setVersionWritesBackProbeResult() {
        Registry registry = new Registry(
                "r", List.of("10.0.0.1:8848"), null, RegistryTransport.POLL, 10, null, null, null, 3, false);

        registry.setVersion("3.3.1");

        assertThat(registry.version()).isEqualTo("3.3.1");
    }
}
