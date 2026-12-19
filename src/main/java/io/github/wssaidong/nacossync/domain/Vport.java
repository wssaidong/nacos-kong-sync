package io.github.wssaidong.nacossync.domain;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.Map;
import java.util.Optional;

/**
 * Higress 风格的虚拟端口配置:为整个注册中心或指定服务覆盖实例端口。
 * services 的键同时支持 Nacos 服务名和解析出的 upstream 名。
 */
public record Vport(@JsonProperty("default") int defaultPort, Map<String, Integer> services) {

    public static final Vport NONE = new Vport(0, Map.of());

    public Vport {
        services = services == null ? Map.of() : Map.copyOf(services);
    }

    public static Vport none() {
        return NONE;
    }

    public boolean isConfigured() {
        return isValidPort(defaultPort) || services.values().stream().anyMatch(Vport::isValidPort);
    }

    public int resolvePort(String service, String upstream) {
        Optional<Integer> specific = findServicePort(service).or(() -> findServicePort(upstream));
        if (specific.isPresent()) {
            return specific.get();
        }
        return isValidPort(defaultPort) ? defaultPort : 0;
    }

    private Optional<Integer> findServicePort(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        for (Map.Entry<String, Integer> entry : services.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name) && isValidPort(entry.getValue())) {
                return Optional.of(entry.getValue());
            }
        }
        return Optional.empty();
    }

    public static boolean isValidPort(int port) {
        return port > 0 && port <= 65535;
    }
}
