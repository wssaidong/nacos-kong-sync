package io.github.wssaidong.nacossync;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class NacosKongSyncApplication {

    public static void main(String[] args) {
        if (ClientModes.isClientInvocation(args)) {
            System.exit(ClientModes.run(args));
        }
        SpringApplication.run(NacosKongSyncApplication.class, args);
    }
}
