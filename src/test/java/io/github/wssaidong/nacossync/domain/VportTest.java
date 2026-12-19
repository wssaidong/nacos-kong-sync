package io.github.wssaidong.nacossync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class VportTest {

    @Test
    void noneIsNotConfigured() {
        assertThat(Vport.NONE.isConfigured()).isFalse();
        assertThat(Vport.NONE.resolvePort("svc", "upstream")).isZero();
    }

    @Test
    void serviceSpecificPortWinsOverDefaultAndMatchesServiceOrUpstream() {
        Vport vport = new Vport(8080, Map.of("Demo-Svc", 9090, "nacos.reg.public.user-svc", 7070));
        assertThat(vport.resolvePort("demo-svc", "nacos.reg.public.demo-svc")).isEqualTo(9090);
        assertThat(vport.resolvePort("other-svc", "nacos.reg.public.user-svc")).isEqualTo(7070);
        assertThat(vport.resolvePort("other-svc", "nacos.reg.public.other-svc")).isEqualTo(8080);
    }

    @Test
    void invalidPortsAreIgnored() {
        Vport vport = new Vport(70000, Map.of("svc", 0, "svc2", 65536));
        assertThat(vport.isConfigured()).isFalse();
        assertThat(vport.resolvePort("svc", "up")).isZero();
        assertThat(vport.resolvePort("svc2", "up")).isZero();
        assertThat(Vport.isValidPort(1)).isTrue();
        assertThat(Vport.isValidPort(65535)).isTrue();
        assertThat(Vport.isValidPort(0)).isFalse();
    }
}
