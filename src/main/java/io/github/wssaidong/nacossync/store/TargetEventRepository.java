package io.github.wssaidong.nacossync.store;

import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * target_events 表的写入、查询与保留行数清理(gh-19);cluster 为可选过滤维度(issue 27)。
 */
@Repository
public class TargetEventRepository {

    private final JdbcTemplate jdbc;

    public TargetEventRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void insert(TargetEvent event) {
        jdbc.update(
                "INSERT INTO target_events(subscription, service, upstream, cluster, action, target, target_id, weight_before, weight_after)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                event.subscription(),
                event.service(),
                event.upstream(),
                event.cluster(),
                event.action(),
                event.target(),
                event.targetId(),
                event.weightBefore(),
                event.weightAfter());
    }

    public List<TargetEvent> find(String subscription, String service, String cluster, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM target_events WHERE subscription = ?");
        List<Object> args = new ArrayList<>();
        args.add(subscription);
        if (service != null && !service.isBlank()) {
            sql.append(" AND service = ?");
            args.add(service);
        }
        if (cluster != null && !cluster.isBlank()) {
            sql.append(" AND cluster = ?");
            args.add(cluster);
        }
        sql.append(" ORDER BY id DESC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, rowNum) -> mapRow(rs), args.toArray());
    }

    @Transactional
    public void trim(int maxRows) {
        jdbc.update(
                "DELETE FROM target_events WHERE id < (SELECT id FROM target_events ORDER BY id DESC LIMIT 1 OFFSET ?)",
                maxRows - 1);
    }

    public long count() {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM target_events", Long.class);
        return count == null ? 0 : count;
    }

    private static TargetEvent mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new TargetEvent(
                rs.getLong("id"),
                rs.getString("subscription"),
                rs.getString("service"),
                rs.getString("upstream"),
                rs.getString("cluster"),
                rs.getString("action"),
                rs.getString("target"),
                rs.getString("target_id"),
                rs.getObject("weight_before") == null ? null : rs.getInt("weight_before"),
                rs.getObject("weight_after") == null ? null : rs.getInt("weight_after"),
                rs.getString("created_at"));
    }
}
