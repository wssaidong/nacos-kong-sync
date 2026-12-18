package io.github.wssaidong.nacossync.sync;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TargetAddressesTest {

    @Test
    void ipv4AddressIsHostAndPort() {
        assertThat(TargetAddresses.of("10.0.0.1", 8001)).isEqualTo("10.0.0.1:8001");
        assertThat(TargetAddresses.normalize("10.0.0.1:8001")).isEqualTo("10.0.0.1:8001");
    }

    @Test
    void ipv6IsExpandedLikeKong() {
        assertThat(TargetAddresses.of("::1", 8001)).isEqualTo("[0000:0000:0000:0000:0000:0000:0000:0001]:8001");
        assertThat(TargetAddresses.normalize("[::1]:8001")).isEqualTo("[0000:0000:0000:0000:0000:0000:0000:0001]:8001");
        assertThat(TargetAddresses.normalize("[0000:0000:0000:0000:0000:0000:0000:0001]:8001"))
                .isEqualTo("[0000:0000:0000:0000:0000:0000:0000:0001]:8001");
    }

    @Test
    void malformedInputsPassThroughLowercased() {
        assertThat(TargetAddresses.normalize(null)).isEmpty();
        assertThat(TargetAddresses.normalize("Weird")).isEqualTo("weird");
        assertThat(TargetAddresses.normalize("[broken")).isEqualTo("[broken");
        assertThat(TargetAddresses.normalize("[x]y")).isEqualTo("[x]y");
        assertThat(TargetAddresses.normalize("host")).isEqualTo("host");
    }
}
