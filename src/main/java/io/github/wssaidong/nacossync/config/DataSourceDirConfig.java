package io.github.wssaidong.nacossync.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 在 DataSource 初始化之前创建 SQLite 文件所在目录。DataSource bean 比 ApplicationRunner 更早创建,
 * 所以这里用 BeanFactoryPostProcessor 抢在前面。
 */
@Configuration
public class DataSourceDirConfig {

    @Bean
    static BeanFactoryPostProcessor dataDirPreparer(Environment environment) {
        return beanFactory -> createDirectories(environment);
    }

    static void createDirectories(Environment environment) {
        String dataDir = environment.getProperty("nks.data-dir", "./data");
        createDir(Path.of(dataDir));
        String url = environment.getProperty("spring.datasource.url", "");
        if (url.startsWith("jdbc:sqlite:")) {
            String file = url.substring("jdbc:sqlite:".length());
            int query = file.indexOf('?');
            if (query >= 0) {
                file = file.substring(0, query);
            }
            if (!file.isEmpty() && !":memory:".equals(file)) {
                Path parent = Path.of(file).toAbsolutePath().getParent();
                if (parent != null) {
                    createDir(parent);
                }
            }
        }
    }

    private static void createDir(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IllegalStateException("cannot create data directory " + dir, e);
        }
    }
}
