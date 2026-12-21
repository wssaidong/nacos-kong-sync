package io.github.wssaidong.nacossync.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

class DataSourceDirConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void createsDataDirAndSqliteParentDirectory() {
        Path dataDir = tempDir.resolve("data");
        Path dbParent = tempDir.resolve("db/custom");
        MockEnvironment environment = new MockEnvironment()
                .withProperty("nks.data-dir", dataDir.toString())
                .withProperty("spring.datasource.url", "jdbc:sqlite:" + dbParent.resolve("nks.db") + "?mode=rwc");

        DataSourceDirConfig.prepare(environment, new DefaultListableBeanFactory());

        assertThat(dataDir).isDirectory();
        assertThat(dbParent).isDirectory();
    }

    @Test
    void ignoresMemoryAndNonSqliteUrls() {
        Path dataDir = tempDir.resolve("data2");
        MockEnvironment environment = new MockEnvironment()
                .withProperty("nks.data-dir", dataDir.toString())
                .withProperty("spring.datasource.url", "jdbc:sqlite::memory:");

        DataSourceDirConfig.prepare(environment, new DefaultListableBeanFactory());

        assertThat(dataDir).isDirectory();
    }
}
