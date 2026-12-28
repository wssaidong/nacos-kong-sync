package io.github.wssaidong.nacossync.store;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.ServiceRef;
import io.github.wssaidong.nacossync.domain.Subscription;
import io.github.wssaidong.nacossync.domain.SyncPolicy;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.domain.Vport;
import io.github.wssaidong.nacossync.domain.WebhookEndpoint;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * 迁移器与三张配置表的 SQLite 读写。
 */
class StorePersistenceTest {

    @TempDir
    Path tempDir;

    private JdbcTemplate jdbc;
    private KongClusterRepository kongClusters;
    private RegistryRepository registries;
    private SubscriptionRepository subscriptions;
    private SchemaMigrator migrator;

    @BeforeEach
    void setUp() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + tempDir.resolve("nks.db"));
        dataSource.setDriverClassName("org.sqlite.JDBC");
        jdbc = new JdbcTemplate(dataSource);
        migrator = new SchemaMigrator(jdbc, dataSource);
        migrator.migrate();
        kongClusters = new KongClusterRepository(jdbc);
        registries = new RegistryRepository(jdbc);
        subscriptions = new SubscriptionRepository(jdbc);
    }

    @Test
    void migrationIsIdempotentAndUsesWal() {
        migrator.migrate();
        assertThat(migrator.appliedFilenames())
                .containsExactly(
                        "V1__init.sql",
                        "V2__add_discover_all.sql",
                        "V3__add_sync_policy.sql",
                        "V4__add_workspace.sql",
                        "V5__add_target_events.sql",
                        "V6__add_registry_type.sql",
                        "V7__add_replication_rules.sql",
                        "V8__add_target_events_cluster.sql",
                        "V9__add_subscription_notifications.sql",
                        "V10__add_subscription_state.sql");
        String mode = jdbc.queryForObject("PRAGMA journal_mode", String.class);
        assertThat(mode).isEqualToIgnoringCase("wal");
    }

    @Test
    void kongClusterRoundTrip() {
        assertThat(kongClusters.findAll()).isEmpty();
        KongCluster cluster = new KongCluster(
                "kong-a", "http://127.0.0.1:8001", "Kong-Admin-Token", "KONG_TOKEN", 15, true, true, "3.9.2");
        kongClusters.insert(cluster);

        assertThat(kongClusters.exists("kong-a")).isTrue();
        assertThat(kongClusters.findByName("kong-a")).contains(cluster);

        KongCluster updated =
                new KongCluster("kong-a", "https://kong.example:8443", null, null, 20, false, false, "3.8.0");
        kongClusters.update(updated);
        assertThat(kongClusters.findByName("kong-a")).contains(updated);
        assertThat(kongClusters.findAll()).containsExactly(updated);

        assertThat(kongClusters.delete("kong-a")).isTrue();
        assertThat(kongClusters.findByName("kong-a")).isEmpty();
        assertThat(kongClusters.delete("missing")).isFalse();
    }

    @Test
    void kongClusterWorkspaceRoundTrip() {
        KongCluster workspace = new KongCluster(
                "kong-ws",
                "http://127.0.0.1:8001",
                "Kong-Admin-Token",
                "KONG_TOKEN",
                15,
                true,
                true,
                "3.9.2",
                "Team-A");
        kongClusters.insert(workspace);
        assertThat(kongClusters.findByName("kong-ws")).contains(workspace);

        KongCluster blank =
                new KongCluster("kong-ws", "http://127.0.0.1:8002", null, null, 15, true, true, "3.9.2", "  ");
        kongClusters.update(blank);
        assertThat(kongClusters.findByName("kong-ws"))
                .contains(
                        new KongCluster("kong-ws", "http://127.0.0.1:8002", null, null, 15, true, true, "3.9.2", null));
    }

    @Test
    void registryRoundTrip() {
        Registry registry = new Registry(
                "nacos-a",
                List.of("127.0.0.1:8848", "127.0.0.1:8849"),
                "3.x",
                RegistryTransport.PUSH,
                15,
                "nacos",
                "NACOS_PASSWORD",
                "/custom",
                8,
                true,
                new Vport(8080, Map.of("demo-svc", 9090)));
        registries.insert(registry);

        Registry loaded = registries.findByName("nacos-a").orElseThrow();
        assertThat(loaded.name()).isEqualTo("nacos-a");
        assertThat(loaded.addresses()).containsExactly("127.0.0.1:8848", "127.0.0.1:8849");
        assertThat(loaded.version()).isEqualTo("3.x");
        assertThat(loaded.transport()).isEqualTo(RegistryTransport.PUSH);
        assertThat(loaded.pollIntervalSec()).isEqualTo(15);
        assertThat(loaded.username()).isEqualTo("nacos");
        assertThat(loaded.secretEnv()).isEqualTo("NACOS_PASSWORD");
        assertThat(loaded.contextPath()).isEqualTo("/custom");
        assertThat(loaded.timeoutSec()).isEqualTo(8);
        assertThat(loaded.tlsInsecureSkipVerify()).isTrue();
        assertThat(loaded.vport().defaultPort()).isEqualTo(8080);
        assertThat(loaded.vport().services()).containsEntry("demo-svc", 9090);

        Registry updated = new Registry(
                "nacos-a", List.of("127.0.0.1:8848"), "1.x", RegistryTransport.AUTO, 10, null, null, null, 10, false);
        registries.update(updated);
        assertThat(registries.findByName("nacos-a").orElseThrow().effectiveTransport())
                .isEqualTo("poll");
        assertThat(registries.findByName("nacos-a").orElseThrow().vport().isConfigured())
                .isFalse();
        assertThat(registries.findAll()).hasSize(1);
        assertThat(registries.exists("nacos-a")).isTrue();
        assertThat(registries.delete("nacos-a")).isTrue();
    }

    @Test
    void subscriptionInsertAndQueries() {
        Subscription subscription = new Subscription(
                "sub-a",
                "kong-a",
                "nacos-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc"), new ServiceRef("user-svc", "custom.user")),
                true,
                new UpstreamConfig("round-robin", null, null, null, null, null),
                120,
                true);
        Map<String, String> resolved = Map.of("demo-svc", "nacos.nacos-a.public.demo-svc", "user-svc", "custom.user");
        subscriptions.insert(subscription, resolved);

        Subscription loaded = subscriptions.findByName("sub-a").orElseThrow();
        assertThat(loaded.services())
                .containsExactly(ServiceRef.of("demo-svc"), new ServiceRef("user-svc", "custom.user"));
        assertThat(loaded.adoptExisting()).isTrue();
        assertThat(loaded.upstreamConfig().algorithm()).isEqualTo("round-robin");
        assertThat(loaded.emptyGraceSec()).isEqualTo(120);
        assertThat(loaded.enabled()).isTrue();
        assertThat(subscriptions.findResolved("sub-a")).containsAllEntriesOf(resolved);
        assertThat(subscriptions.findAll("kong-a", "nacos-a")).hasSize(1);
        assertThat(subscriptions.findAll("kong-b", null)).isEmpty();
        assertThat(subscriptions.findAll(null, "nacos-b")).isEmpty();
        assertThat(subscriptions.findByKongCluster("kong-a")).hasSize(1);
        assertThat(subscriptions.findByRegistry("nacos-a")).hasSize(1);
        assertThat(subscriptions.countByKongCluster("kong-a")).isEqualTo(1);
        assertThat(subscriptions.countByRegistry("nacos-a")).isEqualTo(1);
        assertThat(subscriptions.upstreamInUse("kong-a", "custom.user", "other"))
                .isTrue();
        assertThat(subscriptions.upstreamInUse("kong-a", "custom.user", "sub-a"))
                .isFalse();
    }

    @Test
    void subscriptionUpdateAndDelete() {
        Subscription subscription = new Subscription(
                "sub-a",
                "kong-a",
                "nacos-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc"), new ServiceRef("user-svc", "custom.user")),
                true,
                new UpstreamConfig("round-robin", null, null, null, null, null),
                120,
                true);
        subscriptions.insert(
                subscription, Map.of("demo-svc", "nacos.nacos-a.public.demo-svc", "user-svc", "custom.user"));
        Subscription updated = new Subscription(
                "sub-a",
                "kong-a",
                "nacos-a",
                "public",
                "OTHER_GROUP",
                List.of(new ServiceRef("user-svc", "custom.user")),
                false,
                UpstreamConfig.EMPTY,
                0,
                false);
        subscriptions.update(updated, Map.of("user-svc", "custom.user"));
        Subscription afterUpdate = subscriptions.findByName("sub-a").orElseThrow();
        assertThat(afterUpdate.services()).hasSize(1);
        assertThat(afterUpdate.enabled()).isFalse();
        assertThat(afterUpdate.group()).isEqualTo("OTHER_GROUP");
        assertThat(subscriptions.findResolved("sub-a")).containsOnlyKeys("user-svc");

        assertThat(subscriptions.delete("sub-a")).isTrue();
        assertThat(subscriptions.findByName("sub-a")).isEmpty();
        assertThat(subscriptions.findResolved("sub-a")).isEmpty();
        assertThat(subscriptions.delete("missing")).isFalse();
    }

    @Test
    void subscriptionNotificationsRoundTripAndLegacyDefault() {
        Subscription subscription = new Subscription(
                "sub-a",
                "kong-a",
                "nacos-a",
                "public",
                "DEFAULT_GROUP",
                List.of(ServiceRef.of("demo-svc")),
                false,
                UpstreamConfig.EMPTY,
                300,
                true,
                false,
                SyncPolicy.DEFAULT,
                List.of(new WebhookEndpoint("http://hook.example/ding", "dingtalk", List.of("sync_failed"))));
        subscriptions.insert(subscription, Map.of("demo-svc", "nacos.nacos-a.public.demo-svc"));
        Subscription loaded = subscriptions.findByName("sub-a").orElseThrow();
        assertThat(loaded.notifications()).hasSize(1);
        assertThat(loaded.notifications().get(0).url()).isEqualTo("http://hook.example/ding");
        assertThat(loaded.notifications().get(0).effectiveFormat()).isEqualTo("dingtalk");
        assertThat(loaded.notifications().get(0).events()).containsExactly("sync_failed");

        subscriptions.update(
                new Subscription(
                        "sub-a",
                        "kong-a",
                        "nacos-a",
                        "public",
                        "DEFAULT_GROUP",
                        List.of(ServiceRef.of("demo-svc")),
                        false,
                        UpstreamConfig.EMPTY,
                        300,
                        true,
                        false,
                        SyncPolicy.DEFAULT,
                        List.of()),
                Map.of("demo-svc", "nacos.nacos-a.public.demo-svc"));
        assertThat(subscriptions.findByName("sub-a").orElseThrow().notifications())
                .isEmpty();

        // V9 之前的旧行:notifications 列为缺省 '[]',读取为空列表,行为不变
        jdbc.update(
                "INSERT INTO subscriptions(name, kong_cluster, registry, namespace, group_name, services, adopt_existing, upstream_config, empty_grace_sec, enabled, discover_all, sync_policy) VALUES ('legacy', 'kong-a', 'nacos-a', 'public', 'DEFAULT_GROUP', '[]', 0, '{}', 300, 1, 0, '{}')");
        assertThat(subscriptions.findByName("legacy").orElseThrow().notifications())
                .isEmpty();
    }

    @Test
    void wildcardSubscriptionRoundTrip() {
        Subscription subscription = new Subscription(
                "sub-wild",
                "kong-a",
                "nacos-a",
                "public",
                "DEFAULT_GROUP",
                List.of(),
                false,
                UpstreamConfig.EMPTY,
                300,
                true,
                true);
        subscriptions.insert(subscription, Map.of());
        Subscription loaded = subscriptions.findByName("sub-wild").orElseThrow();
        assertThat(loaded.discoverAll()).isTrue();
        assertThat(loaded.services()).isEmpty();
        assertThat(subscriptions.findResolved("sub-wild")).isEmpty();
    }

    @Test
    void cleaningStateColumnLegacyRowAndRoundTrip() {
        // V10 之前的旧行:state 列为 NULL,不表示任何显式生命周期状态,读取不受影响
        jdbc.update(
                "INSERT INTO subscriptions(name, kong_cluster, registry, namespace, group_name, services, adopt_existing, upstream_config, empty_grace_sec, enabled, discover_all, sync_policy, notifications) VALUES ('legacy', 'kong-a', 'nacos-a', 'public', 'DEFAULT_GROUP', '[]', 0, '{}', 300, 1, 0, '{}', '[]')");
        assertThat(subscriptions.findState("legacy")).isEmpty();

        subscriptions.markCleaningFailed("legacy");
        assertThat(subscriptions.findState("legacy")).contains("cleaning_failed");

        subscriptions.clearCleaningState("legacy");
        assertThat(subscriptions.findState("legacy")).isEmpty();
        assertThat(subscriptions.findByName("legacy")).isPresent();
    }
}
