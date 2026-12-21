package io.github.wssaidong.nacossync.config;

import java.nio.file.Path;
import org.springframework.beans.factory.DisposableBean;

/**
 * Spring 上下文关闭时释放数据目录锁,保证同 JVM 重建上下文(测试/热重启)能重新获取。
 */
class DataDirLockReleaser implements DisposableBean {

    private final Path dataDir;

    DataDirLockReleaser(Path dataDir) {
        this.dataDir = dataDir;
    }

    @Override
    public void destroy() {
        DataDirLock.releaseOne(dataDir);
    }
}
