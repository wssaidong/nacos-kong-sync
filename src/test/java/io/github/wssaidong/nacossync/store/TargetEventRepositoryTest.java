package io.github.wssaidong.nacossync.store;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * target_events 表的读写、过滤与保留行数清理(gh-19)。
 */
class TargetEventRepositoryTest {

    @TempDir
    Path tempDir;

    private JdbcTemplate jdbc;
    private TargetEventRepository events;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + tempDir.resolve("nks.db"));
        dataSource.setDriverClassName("org.sqlite.JDBC");
        jdbc = new JdbcTemplate(dataSource);
        new SchemaMigrator(jdbc, dataSource).migrate();
        events = new TargetEventRepository(jdbc);
    }

    @Test
    void insertAndFindInReverseOrder() {
        assertThat(events.find("sub-a", null, 100)).isEmpty();
        events.insert(event("sub-a", "demo-svc", "upstream-a", "add", "10.0.0.1:80", "t1", null, 100));
        events.insert(event("sub-a", "demo-svc", "upstream-a", "patch", "10.0.0.1:80", "t1", 100, 50));
        events.insert(event("sub-b", "user-svc", "upstream-b", "remove", "10.0.0.2:80", "t2", 30, null));

        List<TargetEvent> all = events.find("sub-a", null, 100);
        assertThat(all).hasSize(2);
        assertThat(all.get(0).action()).isEqualTo("patch");
        assertThat(all.get(0).weightBefore()).isEqualTo(100);
        assertThat(all.get(0).weightAfter()).isEqualTo(50);
        assertThat(all.get(0).targetId()).isEqualTo("t1");
        assertThat(all.get(0).createdAt()).isNotBlank();
        assertThat(all.get(1).action()).isEqualTo("add");
        assertThat(all.get(1).weightBefore()).isNull();
        assertThat(all.get(1).weightAfter()).isEqualTo(100);

        assertThat(events.find("sub-a", "demo-svc", 100)).hasSize(2);
        assertThat(events.find("sub-a", "user-svc", 100)).isEmpty();
        assertThat(events.find("sub-b", null, 100)).hasSize(1);
        assertThat(events.find("sub-a", null, 1)).hasSize(1);
        assertThat(events.count()).isEqualTo(3);
    }

    @Test
    void trimKeepsNewestRows() {
        for (int i = 1; i <= 5; i++) {
            events.insert(event("sub-a", "demo-svc", "upstream-a", "add", "10.0.0." + i + ":80", "t" + i, null, i));
        }
        events.trim(100);
        assertThat(events.count()).isEqualTo(5);

        events.trim(3);
        assertThat(events.count()).isEqualTo(3);
        List<TargetEvent> remaining = events.find("sub-a", null, 100);
        assertThat(remaining).extracting(TargetEvent::targetId).containsExactly("t5", "t4", "t3");
    }

    private static TargetEvent event(
            String subscription,
            String service,
            String upstream,
            String action,
            String target,
            String targetId,
            Integer weightBefore,
            Integer weightAfter) {
        return new TargetEvent(
                0, subscription, service, upstream, action, target, targetId, weightBefore, weightAfter, null);
    }
}
