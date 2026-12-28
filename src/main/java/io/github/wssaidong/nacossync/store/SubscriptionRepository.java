package io.github.wssaidong.nacossync.store;

import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import io.github.wssaidong.nacossync.json.JsonCodec;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;

/**
 * subscriptions 与 subscription_services 两张表的读写。
 */
@Repository
public class SubscriptionRepository {

    /** 清理失败显式状态(issue 34 方案 A):state 列取值,NULL 表示常规引擎托管。 */
    public static final String STATE_CLEANING_FAILED = "cleaning_failed";

    private final JdbcTemplate jdbc;

    public SubscriptionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Subscription> findAll(String kongCluster, String registry) {
        StringBuilder sql = new StringBuilder("SELECT * FROM subscriptions WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (kongCluster != null && !kongCluster.isBlank()) {
            sql.append(" AND kong_cluster = ?");
            args.add(kongCluster);
        }
        if (registry != null && !registry.isBlank()) {
            sql.append(" AND registry = ?");
            args.add(registry);
        }
        sql.append(" ORDER BY name");
        return jdbc.query(sql.toString(), (rs, rowNum) -> mapRow(rs), args.toArray());
    }

    public Optional<Subscription> findByName(String name) {
        List<Subscription> rows =
                jdbc.query("SELECT * FROM subscriptions WHERE name = ?", (rs, rowNum) -> mapRow(rs), name);
        return rows.stream().findFirst();
    }

    public boolean exists(String name) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM subscriptions WHERE name = ?", Integer.class, name);
        return count != null && count > 0;
    }

    public Optional<String> findState(String name) {
        List<String> rows = jdbc.query(
                "SELECT state FROM subscriptions WHERE name = ?", (rs, rowNum) -> rs.getString("state"), name);
        return rows.stream().filter(state -> state != null && !state.isBlank()).findFirst();
    }

    public void markCleaningFailed(String name) {
        jdbc.update("UPDATE subscriptions SET state = ? WHERE name = ?", STATE_CLEANING_FAILED, name);
    }

    public void clearCleaningState(String name) {
        jdbc.update("UPDATE subscriptions SET state = NULL WHERE name = ?", name);
    }

    public List<Subscription> findByKongCluster(String kongCluster) {
        return jdbc.query(
                "SELECT * FROM subscriptions WHERE kong_cluster = ? ORDER BY name",
                (rs, rowNum) -> mapRow(rs),
                kongCluster);
    }

    public List<Subscription> findByRegistry(String registry) {
        return jdbc.query(
                "SELECT * FROM subscriptions WHERE registry = ? ORDER BY name", (rs, rowNum) -> mapRow(rs), registry);
    }

    public long countByKongCluster(String kongCluster) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM subscriptions WHERE kong_cluster = ?", Long.class, kongCluster);
        return count == null ? 0 : count;
    }

    public long countByRegistry(String registry) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM subscriptions WHERE registry = ?", Long.class, registry);
        return count == null ? 0 : count;
    }

    @Transactional
    public void insert(Subscription subscription, Map<String, String> resolvedUpstreams) {
        jdbc.update(
                "INSERT INTO subscriptions(name, kong_cluster, registry, namespace, group_name, services, adopt_existing, upstream_config, empty_grace_sec, enabled, discover_all, sync_policy, notifications) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                subscription.name(),
                subscription.kongCluster(),
                subscription.registry(),
                subscription.namespace(),
                subscription.group(),
                JsonCodec.write(subscription.services()),
                subscription.adoptExisting() ? 1 : 0,
                JsonCodec.write(subscription.upstreamConfig()),
                subscription.emptyGraceSec(),
                subscription.enabled() ? 1 : 0,
                subscription.discoverAll() ? 1 : 0,
                JsonCodec.write(subscription.syncPolicy()),
                JsonCodec.write(subscription.notifications()));
        replaceResolvedServices(subscription, resolvedUpstreams);
    }

    @Transactional
    public void update(Subscription subscription, Map<String, String> resolvedUpstreams) {
        jdbc.update(
                "UPDATE subscriptions SET group_name = ?, services = ?, adopt_existing = ?, upstream_config = ?, empty_grace_sec = ?, enabled = ?, discover_all = ?, sync_policy = ?, notifications = ?, updated_at = datetime('now') WHERE name = ?",
                subscription.group(),
                JsonCodec.write(subscription.services()),
                subscription.adoptExisting() ? 1 : 0,
                JsonCodec.write(subscription.upstreamConfig()),
                subscription.emptyGraceSec(),
                subscription.enabled() ? 1 : 0,
                subscription.discoverAll() ? 1 : 0,
                JsonCodec.write(subscription.syncPolicy()),
                JsonCodec.write(subscription.notifications()),
                subscription.name());
        replaceResolvedServices(subscription, resolvedUpstreams);
    }

    @Transactional
    public boolean delete(String name) {
        jdbc.update("DELETE FROM subscription_services WHERE subscription = ?", name);
        return jdbc.update("DELETE FROM subscriptions WHERE name = ?", name) > 0;
    }

    public Map<String, String> findResolved(String subscriptionName) {
        Map<String, String> resolved = new LinkedHashMap<>();
        jdbc.query(
                "SELECT service, upstream FROM subscription_services WHERE subscription = ? ORDER BY service",
                rs -> {
                    resolved.put(rs.getString("service"), rs.getString("upstream"));
                },
                subscriptionName);
        return resolved;
    }

    public boolean upstreamInUse(String kongCluster, String upstream, String excludeSubscription) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM subscription_services WHERE kong_cluster = ? AND upstream = ? AND subscription <> ?",
                Integer.class,
                kongCluster,
                upstream,
                excludeSubscription == null ? "" : excludeSubscription);
        return count != null && count > 0;
    }

    private void replaceResolvedServices(Subscription subscription, Map<String, String> resolvedUpstreams) {
        jdbc.update("DELETE FROM subscription_services WHERE subscription = ?", subscription.name());
        for (Map.Entry<String, String> entry : resolvedUpstreams.entrySet()) {
            jdbc.update(
                    "INSERT INTO subscription_services(subscription, service, kong_cluster, upstream) VALUES (?, ?, ?, ?)",
                    subscription.name(),
                    entry.getKey(),
                    subscription.kongCluster(),
                    entry.getValue());
        }
    }

    private static Subscription mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        List<ServiceRef> services = JsonCodec.read(rs.getString("services"), new TypeReference<List<ServiceRef>>() {});
        UpstreamConfig upstreamConfig = JsonCodec.read(rs.getString("upstream_config"), UpstreamConfig.class);
        SyncPolicy syncPolicy = JsonCodec.read(rs.getString("sync_policy"), SyncPolicy.class);
        List<WebhookEndpoint> notifications =
                JsonCodec.read(rs.getString("notifications"), new TypeReference<List<WebhookEndpoint>>() {});
        return new Subscription(
                rs.getString("name"),
                rs.getString("kong_cluster"),
                rs.getString("registry"),
                rs.getString("namespace"),
                rs.getString("group_name"),
                services,
                rs.getInt("adopt_existing") == 1,
                upstreamConfig == null ? UpstreamConfig.EMPTY : upstreamConfig,
                rs.getInt("empty_grace_sec"),
                rs.getInt("enabled") == 1,
                rs.getInt("discover_all") == 1,
                syncPolicy == null ? SyncPolicy.DEFAULT : syncPolicy,
                notifications == null ? List.of() : notifications);
    }
}
