package io.github.wssaidong.nacossync.store;

import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.json.JsonCodec;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * kong_clusters 表的读写。options JSON 里放 timeout_sec / tls_insecure_skip_verify。
 */
@Repository
public class KongClusterRepository {

    private final JdbcTemplate jdbc;

    public KongClusterRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<KongCluster> findAll() {
        return jdbc.query("SELECT * FROM kong_clusters ORDER BY name", (rs, rowNum) -> mapRow(rs));
    }

    public Optional<KongCluster> findByName(String name) {
        List<KongCluster> rows =
                jdbc.query("SELECT * FROM kong_clusters WHERE name = ?", (rs, rowNum) -> mapRow(rs), name);
        return rows.stream().findFirst();
    }

    public boolean exists(String name) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM kong_clusters WHERE name = ?", Integer.class, name);
        return count != null && count > 0;
    }

    public void insert(KongCluster cluster) {
        jdbc.update(
                "INSERT INTO kong_clusters(name, admin_url, workspace, auth_header, secret_env, readonly, options, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                cluster.name(),
                cluster.adminUrl(),
                cluster.workspace(),
                cluster.authHeader(),
                cluster.secretEnv(),
                cluster.readonly() ? 1 : 0,
                optionsJson(cluster),
                cluster.version());
    }

    public void update(KongCluster cluster) {
        jdbc.update(
                "UPDATE kong_clusters SET admin_url = ?, workspace = ?, auth_header = ?, secret_env = ?, readonly = ?, options = ?, version = ?, updated_at = datetime('now') WHERE name = ?",
                cluster.adminUrl(),
                cluster.workspace(),
                cluster.authHeader(),
                cluster.secretEnv(),
                cluster.readonly() ? 1 : 0,
                optionsJson(cluster),
                cluster.version(),
                cluster.name());
    }

    public boolean delete(String name) {
        return jdbc.update("DELETE FROM kong_clusters WHERE name = ?", name) > 0;
    }

    private static String optionsJson(KongCluster cluster) {
        return JsonCodec.write(Map.of(
                "timeout_sec", cluster.timeoutSec(),
                "tls_insecure_skip_verify", cluster.tlsInsecureSkipVerify()));
    }

    private static KongCluster mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        Options options = JsonCodec.read(rs.getString("options"), Options.class);
        return new KongCluster(
                rs.getString("name"),
                rs.getString("admin_url"),
                rs.getString("auth_header"),
                rs.getString("secret_env"),
                options.timeoutSecOrDefault(),
                options.tlsInsecure(),
                rs.getInt("readonly") == 1,
                rs.getString("version"),
                rs.getString("workspace"));
    }

    private record Options(
            @com.fasterxml.jackson.annotation.JsonProperty("timeout_sec")
            Integer timeoutSec,

            @com.fasterxml.jackson.annotation.JsonProperty("tls_insecure_skip_verify")
            Boolean tlsInsecureSkipVerify) {

        int timeoutSecOrDefault() {
            return timeoutSec == null || timeoutSec <= 0 ? 10 : timeoutSec;
        }

        boolean tlsInsecure() {
            return Boolean.TRUE.equals(tlsInsecureSkipVerify);
        }
    }
}
