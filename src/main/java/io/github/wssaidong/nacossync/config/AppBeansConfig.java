package io.github.wssaidong.nacossync.config;

import io.github.wssaidong.nacossync.registry.NacosNotifierFactory;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 共享基础设施 bean。
 */
@Configuration
public class AppBeansConfig {

    @Bean
    public SecretLookup secretLookup(NksProperties properties) {
        return new SecretLookup(name -> System.getenv(name), () -> {
            String dir = properties.getSecretDir();
            if (dir == null || dir.isBlank()) {
                return System.getenv("NKS_SECRET_DIR");
            }
            return dir;
        });
    }

    @Bean
    public NacosNotifierFactory nacosNotifierFactory(NksProperties properties) {
        return new NacosNotifierFactory(properties.getDataDir());
    }
}
