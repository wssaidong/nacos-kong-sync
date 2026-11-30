package io.github.wssaidong.nacossync.registry;

import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import java.util.Optional;

/**
 * Nacos 凭据解析(设计第 6 节)。没配用户名就不登录;配了用户名但密码读不到返回 empty。
 * 每轮对账开始时才读,换了凭据不用重启。
 */
public final class NacosCredentials {

    private final SecretLookup secrets;

    public NacosCredentials() {
        this(new SecretLookup());
    }

    public NacosCredentials(SecretLookup secrets) {
        this.secrets = secrets;
    }

    public Optional<Resolved> resolve(Registry registry) {
        if (registry.username() == null || registry.username().isBlank()) {
            return Optional.of(new Resolved("", ""));
        }
        return secrets.lookup(registry.secretEnv())
                .map(password -> new Resolved(registry.username().trim(), password));
    }

    public record Resolved(String username, String password) {}
}
