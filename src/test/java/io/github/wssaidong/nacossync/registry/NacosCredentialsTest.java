package io.github.wssaidong.nacossync.registry;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 没配用户名就不登录;配了用户名、密码读得到才解析出来;读不到返回 empty。
 */
class NacosCredentialsTest {

    private Registry registry(String username, String secretEnv) {
        return new Registry(
                "reg-a",
                List.of("127.0.0.1:8848"),
                "2.x",
                RegistryTransport.AUTO,
                10,
                username,
                secretEnv,
                "/nacos",
                5,
                false);
    }

    @Test
    void noUsernameMeansNoLogin() {
        NacosCredentials credentials = new NacosCredentials(new SecretLookup(name -> null, () -> null));
        assertThat(credentials.resolve(registry(null, "TOKEN"))).contains(new NacosCredentials.Resolved("", ""));
    }

    @Test
    void resolvesFromEnvVar() {
        NacosCredentials credentials =
                new NacosCredentials(new SecretLookup(name -> "pw-value".equals(name) ? "pw" : null, () -> null));
        assertThat(credentials.resolve(registry("probe-user", "pw-value")))
                .contains(new NacosCredentials.Resolved("probe-user", "pw"));
    }

    @Test
    void missingPasswordIsEmpty() {
        NacosCredentials credentials = new NacosCredentials(new SecretLookup(name -> null, () -> null));
        assertThat(credentials.resolve(registry("probe-user", "TOKEN"))).isEmpty();
    }

    @Test
    void blankUsernameIgnoresSecretEnv() {
        Map<String, String> env = Map.of("TOKEN", "unused");
        NacosCredentials credentials = new NacosCredentials(new SecretLookup(env::get, () -> null));
        assertThat(credentials.resolve(registry("  ", "TOKEN"))).contains(new NacosCredentials.Resolved("", ""));
    }
}
