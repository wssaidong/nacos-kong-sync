package io.github.wssaidong.nacossync.store;

import io.github.wssaidong.nacossync.domain.ReplicationRule;
import io.github.wssaidong.nacossync.domain.TargetOverride;
import io.github.wssaidong.nacossync.json.JsonCodec;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/**
 * replication_rules 表的读写(issue 27):复制规则与订阅同库存,级联删除由服务层保证。
 */
@Repository
public class ReplicationRuleRepository {

    private final JdbcTemplate jdbc;

    public ReplicationRuleRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<ReplicationRule> findBySubscription(String subscription) {
        return jdbc.query(
                "SELECT * FROM replication_rules WHERE subscription = ? ORDER BY kong_cluster",
                (rs, rowNum) -> mapRow(rs),
                subscription);
    }

    public Optional<ReplicationRule> find(String subscription, String kongCluster) {
        List<ReplicationRule> rows = jdbc.query(
                "SELECT * FROM replication_rules WHERE subscription = ? AND kong_cluster = ?",
                (rs, rowNum) -> mapRow(rs),
                subscription,
                kongCluster);
        return rows.stream().findFirst();
    }

    public boolean exists(String subscription, String kongCluster) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM replication_rules WHERE subscription = ? AND kong_cluster = ?",
                Integer.class,
                subscription,
                kongCluster);
        return count != null && count > 0;
    }

    public List<String> findSubscriptionNamesByCluster(String kongCluster) {
        return jdbc.queryForList(
                "SELECT DISTINCT subscription FROM replication_rules WHERE kong_cluster = ? ORDER BY subscription",
                String.class,
                kongCluster);
    }

    public long countByCluster(String kongCluster) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM replication_rules WHERE kong_cluster = ?", Long.class, kongCluster);
        return count == null ? 0 : count;
    }

    @Transactional
    public void insert(ReplicationRule rule) {
        jdbc.update(
                "INSERT INTO replication_rules(subscription, kong_cluster, config_override, enabled) VALUES (?, ?, ?, ?)",
                rule.subscription(),
                rule.kongCluster(),
                JsonCodec.write(rule.configOverride()),
                rule.enabled() ? 1 : 0);
    }

    @Transactional
    public void update(ReplicationRule rule) {
        jdbc.update(
                "UPDATE replication_rules SET config_override = ?, enabled = ?, updated_at = datetime('now') WHERE subscription = ? AND kong_cluster = ?",
                JsonCodec.write(rule.configOverride()),
                rule.enabled() ? 1 : 0,
                rule.subscription(),
                rule.kongCluster());
    }

    @Transactional
    public boolean delete(String subscription, String kongCluster) {
        return jdbc.update(
                        "DELETE FROM replication_rules WHERE subscription = ? AND kong_cluster = ?",
                        subscription,
                        kongCluster)
                > 0;
    }

    @Transactional
    public void deleteBySubscription(String subscription) {
        jdbc.update("DELETE FROM replication_rules WHERE subscription = ?", subscription);
    }

    private static ReplicationRule mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        TargetOverride override =
                JsonCodec.read(rs.getString("config_override"), new TypeReference<TargetOverride>() {});
        return new ReplicationRule(
                rs.getString("subscription"),
                rs.getString("kong_cluster"),
                override == null ? TargetOverride.EMPTY : override,
                rs.getInt("enabled") == 1);
    }
}
