package io.github.wssaidong.nacossync.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.ReplicationRule;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.TargetOverride;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * replication_rules 表的读写(issue 27):一条订阅到多个 Kong 集群的复制规则。
 */
class ReplicationRuleRepositoryTest {

    @TempDir
    Path tempDir;

    private JdbcTemplate jdbc;
    private ReplicationRuleRepository rules;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + tempDir.resolve("nks.db"));
        dataSource.setDriverClassName("org.sqlite.JDBC");
        jdbc = new JdbcTemplate(dataSource);
        new SchemaMigrator(jdbc, dataSource).migrate();
        rules = new ReplicationRuleRepository(jdbc);
    }

    @Test
    void insertFindAndListRules() {
        assertThat(rules.findBySubscription("sub-a")).isEmpty();
        assertThat(rules.exists("sub-a", "kong-b")).isFalse();

        rules.insert(new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true));
        rules.insert(new ReplicationRule(
                "sub-a", "kong-c", new TargetOverride(new SyncPolicy("fixed", 50.0, null, null, null, null)), false));

        assertThat(rules.exists("sub-a", "kong-b")).isTrue();
        List<ReplicationRule> found = rules.findBySubscription("sub-a");
        assertThat(found).extracting(ReplicationRule::kongCluster).containsExactly("kong-b", "kong-c");
        assertThat(found.get(0).configOverride()).isEqualTo(TargetOverride.EMPTY);
        assertThat(found.get(0).enabled()).isTrue();
        assertThat(found.get(1).configOverride().syncPolicy().effectiveWeightStrategy())
                .isEqualTo("fixed");
        assertThat(found.get(1).enabled()).isFalse();

        assertThat(rules.findSubscriptionNamesByCluster("kong-b")).containsExactly("sub-a");
        assertThat(rules.findSubscriptionNamesByCluster("kong-x")).isEmpty();
        assertThat(rules.countByCluster("kong-c")).isEqualTo(1);
        assertThat(rules.countByCluster("kong-x")).isZero();
        assertThat(rules.find("sub-a", "kong-c")).isPresent();
        assertThat(rules.find("sub-a", "kong-x")).isEmpty();
    }

    @Test
    void updateReplacesOverrideAndEnabled() {
        rules.insert(new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true));

        rules.update(new ReplicationRule(
                "sub-a", "kong-b", new TargetOverride(new SyncPolicy("raw", null, null, null, 30, null)), false));

        ReplicationRule updated = rules.find("sub-a", "kong-b").orElseThrow();
        assertThat(updated.enabled()).isFalse();
        assertThat(updated.configOverride().syncPolicy().effectiveWeightStrategy())
                .isEqualTo("raw");
        assertThat(updated.configOverride().syncPolicy().effectiveDrainSec()).isEqualTo(30);
    }

    @Test
    void deleteSingleRuleAndBySubscription() {
        rules.insert(new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true));
        rules.insert(new ReplicationRule("sub-a", "kong-c", TargetOverride.EMPTY, true));
        rules.insert(new ReplicationRule("sub-b", "kong-b", TargetOverride.EMPTY, true));

        assertThat(rules.delete("sub-a", "kong-b")).isTrue();
        assertThat(rules.delete("sub-a", "kong-b")).isFalse();
        assertThat(rules.findBySubscription("sub-a"))
                .extracting(ReplicationRule::kongCluster)
                .containsExactly("kong-c");
        assertThat(rules.findBySubscription("sub-b")).hasSize(1);

        rules.deleteBySubscription("sub-a");
        assertThat(rules.findBySubscription("sub-a")).isEmpty();
        assertThat(rules.findBySubscription("sub-b")).hasSize(1);
    }

    @Test
    void sameClusterNameAllowedAcrossSubscriptions() {
        rules.insert(new ReplicationRule("sub-a", "kong-b", TargetOverride.EMPTY, true));
        rules.insert(new ReplicationRule("sub-b", "kong-b", TargetOverride.EMPTY, true));

        assertThat(rules.findSubscriptionNamesByCluster("kong-b")).containsExactly("sub-a", "sub-b");
    }
}
