package io.github.wssaidong.nacossync.config;

import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.stereotype.Component;

/**
 * 支持 NKS_LISTEN 写成 "8080" 或设计里的 ":8080";未设置时交给 application.yml。
 */
@Component
public class ServerPortConfig implements WebServerFactoryCustomizer<ConfigurableServletWebServerFactory> {

    @Override
    public void customize(ConfigurableServletWebServerFactory factory) {
        String listen = System.getenv("NKS_LISTEN");
        if (listen == null || listen.isBlank()) {
            return;
        }
        String value = listen.trim();
        if (value.startsWith(":")) {
            value = value.substring(1);
        }
        try {
            factory.setPort(Integer.parseInt(value));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("NKS_LISTEN must be PORT or :PORT, got [" + listen + "]", e);
        }
    }
}
