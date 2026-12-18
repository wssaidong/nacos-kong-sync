package io.github.wssaidong.nacossync.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动时保证数据目录存在:SQLite 文件和 nacos-client 磁盘缓存都放在这里。
 */
@Component
public class DataDirInitializer implements ApplicationRunner {

    private final String dataDir;

    @Autowired
    DataDirInitializer(NksProperties properties) {
        this.dataDir = properties.getDataDir();
    }

    DataDirInitializer(String dataDir) {
        this.dataDir = dataDir;
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        Files.createDirectories(Path.of(dataDir));
    }
}
