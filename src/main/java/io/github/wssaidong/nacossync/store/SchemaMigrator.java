package io.github.wssaidong.nacossync.store;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;

/**
 * 编号 SQL 脚本迁移器(设计第 5 节):按版本号顺序执行 db/migration/V{n}__*.sql,
 * 每个脚本一个事务,已执行版本记入 schema_migrations。SQLite 启动时打开 WAL。
 */
@Component
public class SchemaMigrator {

    private static final Pattern VERSION_PATTERN = Pattern.compile("^V(\\d+)__.+\\.sql$");
    private final JdbcTemplate jdbcTemplate;
    private final DataSource dataSource;

    public SchemaMigrator(JdbcTemplate jdbcTemplate, DataSource dataSource) {
        this.jdbcTemplate = jdbcTemplate;
        this.dataSource = dataSource;
    }

    @PostConstruct
    public void migrate() {
        configureSqlite();
        ensureMigrationsTable();
        Set<Integer> applied = appliedVersions();
        for (Migration migration : discoverMigrations()) {
            if (!applied.contains(migration.version())) {
                apply(migration);
            }
        }
    }

    private void configureSqlite() {
        jdbcTemplate.execute("PRAGMA journal_mode=WAL");
        jdbcTemplate.execute("PRAGMA busy_timeout=5000");
        jdbcTemplate.execute("PRAGMA foreign_keys=ON");
    }

    private void ensureMigrationsTable() {
        jdbcTemplate.execute("""
                CREATE TABLE IF NOT EXISTS schema_migrations (
                    version    INTEGER PRIMARY KEY,
                    filename   TEXT    NOT NULL,
                    applied_at TEXT    NOT NULL DEFAULT (datetime('now'))
                )
                """);
    }

    private Set<Integer> appliedVersions() {
        Set<Integer> versions = new HashSet<>();
        jdbcTemplate.query("SELECT version FROM schema_migrations", rs -> {
            versions.add(rs.getInt(1));
        });
        return versions;
    }

    private List<Migration> discoverMigrations() {
        List<Migration> migrations = new ArrayList<>();
        try {
            Resource[] resources =
                    new PathMatchingResourcePatternResolver().getResources("classpath*:db/migration/V*__*.sql");
            for (Resource resource : resources) {
                String filename = resource.getFilename();
                if (filename == null) {
                    continue;
                }
                Matcher matcher = VERSION_PATTERN.matcher(filename);
                if (matcher.matches()) {
                    migrations.add(new Migration(Integer.parseInt(matcher.group(1)), filename, resource));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("cannot scan db/migration scripts", e);
        }
        migrations.sort(Comparator.comparingInt(Migration::version));
        return migrations;
    }

    @SuppressWarnings("IllegalCatch")
    private void apply(Migration migration) {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                ScriptUtils.executeSqlScript(
                        connection, new EncodedResource(migration.resource(), StandardCharsets.UTF_8));
                recordApplied(connection, migration);
                connection.commit();
            } catch (Exception e) {
                // 迁移脚本任何失败都要回滚并阻止启动
                connection.rollback();
                throw new IllegalStateException("migration " + migration.filename() + " failed", e);
            } finally {
                connection.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot run migration " + migration.filename(), e);
        }
    }

    private void recordApplied(Connection connection, Migration migration) throws SQLException {
        try (PreparedStatement statement =
                connection.prepareStatement("INSERT INTO schema_migrations(version, filename) VALUES (?, ?)")) {
            statement.setInt(1, migration.version());
            statement.setString(2, migration.filename());
            statement.executeUpdate();
        }
    }

    public List<String> appliedFilenames() {
        return jdbcTemplate.queryForList("SELECT filename FROM schema_migrations ORDER BY version", String.class);
    }

    private record Migration(int version, String filename, Resource resource) {}
}
