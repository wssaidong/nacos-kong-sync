package io.github.wssaidong.nacossync.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataDirInitializerTest {

    @TempDir
    Path tempDir;

    @Test
    void createsMissingDataDir() throws IOException {
        Path dataDir = tempDir.resolve("nested/data");
        new DataDirInitializer(dataDir.toString()).run(null);

        assertThat(dataDir).exists().isDirectory();
    }

    @Test
    void keepsExistingDataDir() throws IOException {
        Path dataDir = tempDir.resolve("existing");
        Files.createDirectories(dataDir);
        new DataDirInitializer(dataDir.toString()).run(null);

        assertThat(dataDir).exists().isDirectory();
    }
}
