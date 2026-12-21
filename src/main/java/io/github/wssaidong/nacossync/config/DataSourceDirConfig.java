package io.github.wssaidong.nacossync.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * 在 DataSource 初始化之前准备数据目录:创建目录并抢占数据目录文件锁(.nks-lock),
 * 保证同一数据目录只有一个实例在运行,第二个实例启动即失败。
 * DataSource bean 比 ApplicationRunner 更早创建,所以这里用 BeanFactoryPostProcessor 抢在前面。
 */
@Configuration
public class DataSourceDirConfig {

    @Bean
    static BeanFactoryPostProcessor dataDirPreparer(Environment environment) {
        return beanFactory -> prepare(environment, beanFactory);
    }

    static void prepare(Environment environment, ConfigurableListableBeanFactory beanFactory) {
        Path dataDir = Path.of(environment.getProperty("nks.data-dir", "./data"));
        createDir(dataDir);
        if (DataDirLock.acquire(dataDir) && beanFactory instanceof BeanDefinitionRegistry registry) {
            registry.registerBeanDefinition("nksDataDirLockReleaser", releaserDefinition(dataDir));
        }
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

    private static BeanDefinition releaserDefinition(Path dataDir) {
        return BeanDefinitionBuilder.genericBeanDefinition(DataDirLockReleaser.class)
                .addConstructorArgValue(dataDir)
                .getBeanDefinition();
    }

    private static void createDir(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new IllegalStateException("cannot create data directory " + dir, e);
        }
    }
}
