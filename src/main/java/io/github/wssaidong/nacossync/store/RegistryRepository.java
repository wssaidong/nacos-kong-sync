package io.github.wssaidong.nacossync.store;

import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.Vport;
import io.github.wssaidong.nacossync.json.JsonCodec;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;

/**
 * registries 表的读写。options JSON 里放 context_path / timeout_sec / tls_insecure_skip_verify。
 */
@Repository
public class RegistryRepository {

    private final JdbcTemplate jdbc;

    public RegistryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Registry> findAll() {
        return jdbc.query("SELECT * FROM registries ORDER BY name", (rs, rowNum) -> mapRow(rs));
    }

    public Optional<Registry> findByName(String name) {
        List<Registry> rows = jdbc.query("SELECT * FROM registries WHERE name = ?", (rs, rowNum) -> mapRow(rs), name);
        return rows.stream().findFirst();
    }

    public boolean exists(String name) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM registries WHERE name = ?", Integer.class, name);
        return count != null && count > 0;
    }

    public void insert(Registry registry) {
        jdbc.update(
                "INSERT INTO registries(name, type, addresses, version, transport, poll_interval_sec, username, secret_env, options) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                registry.name(),
                registry.type(),
                JsonCodec.write(registry.addresses()),
                registry.version(),
                transportText(registry.transport()),
                registry.pollIntervalSec(),
                registry.username(),
                registry.secretEnv(),
                optionsJson(registry));
    }

    public void update(Registry registry) {
        jdbc.update(
                "UPDATE registries SET type = ?, addresses = ?, version = ?, transport = ?, poll_interval_sec = ?, username = ?, secret_env = ?, options = ?, updated_at = datetime('now') WHERE name = ?",
                registry.type(),
                JsonCodec.write(registry.addresses()),
                registry.version(),
                transportText(registry.transport()),
                registry.pollIntervalSec(),
                registry.username(),
                registry.secretEnv(),
                optionsJson(registry),
                registry.name());
    }

    public boolean delete(String name) {
        return jdbc.update("DELETE FROM registries WHERE name = ?", name) > 0;
    }

    private static String transportText(RegistryTransport transport) {
        return transport.name().toLowerCase(Locale.ROOT);
    }

    private static String optionsJson(Registry registry) {
        Map<String, Object> options = new java.util.LinkedHashMap<>();
        options.put("context_path", registry.contextPath());
        options.put("timeout_sec", registry.timeoutSec());
        options.put("tls_insecure_skip_verify", registry.tlsInsecureSkipVerify());
        if (registry.vport().isConfigured()) {
            options.put("vport", registry.vport());
        }
        return JsonCodec.write(options);
    }

    private static Registry mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Options options = JsonCodec.read(rs.getString("options"), Options.class);
        List<String> addresses = JsonCodec.read(rs.getString("addresses"), new TypeReference<List<String>>() {});
        return new Registry(
                rs.getString("name"),
                rs.getString("type"),
                addresses,
                rs.getString("version"),
                RegistryTransport.valueOf(rs.getString("transport").toUpperCase(Locale.ROOT)),
                rs.getInt("poll_interval_sec"),
                rs.getString("username"),
                rs.getString("secret_env"),
                options.contextPathOrDefault(),
                options.timeoutSecOrDefault(),
                options.tlsInsecure(),
                options.vportOrDefault());
    }

    private record Options(
            @com.fasterxml.jackson.annotation.JsonProperty("context_path")
            String contextPath,

            @com.fasterxml.jackson.annotation.JsonProperty("timeout_sec")
            Integer timeoutSec,

            @com.fasterxml.jackson.annotation.JsonProperty("tls_insecure_skip_verify")
            Boolean tlsInsecureSkipVerify,

            @com.fasterxml.jackson.annotation.JsonProperty("vport")
            Vport vport) {

        String contextPathOrDefault() {
            return contextPath == null || contextPath.isBlank() ? "/nacos" : contextPath;
        }

        int timeoutSecOrDefault() {
            return timeoutSec == null || timeoutSec <= 0 ? 10 : timeoutSec;
        }

        boolean tlsInsecure() {
            return Boolean.TRUE.equals(tlsInsecureSkipVerify);
        }

        Vport vportOrDefault() {
            return vport == null ? Vport.NONE : vport;
        }
    }
}
