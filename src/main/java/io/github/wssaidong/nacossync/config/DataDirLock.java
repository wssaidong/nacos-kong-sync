package io.github.wssaidong.nacossync.config;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * 数据目录文件锁(.nks-lock + FileLock):跨进程硬约束单副本,必须在 DataSource 初始化前抢占。
 * 同 JVM 的多个 Spring 上下文(测试场景)共享同一把锁;被其他进程占用则启动立即失败。
 * 锁随 Spring 上下文关闭或 JVM 退出自动释放;kill -9 由 OS 释放,无残留死锁。
 */
final class DataDirLock {

    static final String LOCK_FILE_NAME = ".nks-lock";

    private static final Map<Path, LockHandle> ACTIVE = new HashMap<>();

    private static volatile boolean shutdownHookRegistered;

    private DataDirLock() {}

    /**
     * 锁定数据目录:返回 true 表示本次调用持有锁(应注册上下文释放回调);同 JVM 已持有则共享并返回 false;
     * 被其他进程占用则抛出 IllegalStateException 阻止启动。
     */
    static synchronized boolean acquire(Path dataDir) {
        Path dir = dataDir.toAbsolutePath().normalize();
        LockHandle existing = ACTIVE.get(dir);
        if (existing != null) {
            existing.holders++;
            return false;
        }
        Path lockFile = dir.resolve(LOCK_FILE_NAME);
        FileChannel channel = openChannel(lockFile);
        FileLock lock;
        try {
            lock = channel.tryLock();
        } catch (OverlappingFileLockException e) {
            // 同一 JVM 内其他渠道已锁同一路径(测试多上下文),视为共享,不影响跨进程裁决
            closeQuietly(channel);
            return false;
        } catch (IOException e) {
            closeQuietly(channel);
            throw new IllegalStateException("cannot lock data directory " + lockFile, e);
        }
        if (lock == null) {
            closeQuietly(channel);
            throw new IllegalStateException(lockFailureMessage(dir, lockFile));
        }
        writePid(channel);
        ACTIVE.put(dir, new LockHandle(channel, lock));
        registerShutdownHook();
        return true;
    }

    /** 上下文关闭时归一次引用,计数归零才真正释放底层锁。 */
    static synchronized void releaseOne(Path dataDir) {
        Path dir = dataDir.toAbsolutePath().normalize();
        LockHandle handle = ACTIVE.get(dir);
        if (handle == null || --handle.holders > 0) {
            return;
        }
        ACTIVE.remove(dir);
        handle.release();
    }

    private static FileChannel openChannel(Path lockFile) {
        try {
            return new RandomAccessFile(lockFile.toFile(), "rw").getChannel();
        } catch (IOException e) {
            throw new IllegalStateException("cannot create lock file " + lockFile, e);
        }
    }

    private static void writePid(FileChannel channel) {
        try {
            channel.truncate(0);
            channel.write(ByteBuffer.wrap((ProcessHandle.current().pid() + "\n").getBytes(StandardCharsets.UTF_8)));
        } catch (IOException e) {
            // 诊断信息写不进去不影响锁本身
        }
    }

    private static String lockFailureMessage(Path dir, Path lockFile) {
        String pid = readHolderPid(lockFile);
        String holder = pid.isEmpty() ? "" : "(pid=" + pid + ") ";
        return "数据目录被锁定,已有实例在运行,第二个实例拒绝启动:" + holder + lockFile + "。请停止已有实例或更换 nks.data-dir 后重试。dataDir=" + dir;
    }

    private static String readHolderPid(Path lockFile) {
        try {
            return Files.readString(lockFile, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return "";
        }
    }

    private static void registerShutdownHook() {
        if (shutdownHookRegistered) {
            return;
        }
        shutdownHookRegistered = true;
        Runtime.getRuntime().addShutdownHook(new Thread(DataDirLock::releaseAll, "nks-data-dir-lock"));
    }

    private static synchronized void releaseAll() {
        ACTIVE.values().forEach(LockHandle::release);
        ACTIVE.clear();
    }

    private static void closeQuietly(FileChannel channel) {
        try {
            channel.close();
        } catch (IOException e) {
            // 进程退出时由 OS 兜底释放底层锁
        }
    }

    private static final class LockHandle {
        private final FileChannel channel;
        private final FileLock lock;
        private int holders = 1;

        private LockHandle(FileChannel channel, FileLock lock) {
            this.channel = channel;
            this.lock = lock;
        }

        private void release() {
            try {
                lock.release();
            } catch (IOException e) {
                // 释放失败由进程退出兜底
            } finally {
                closeQuietly(channel);
            }
        }
    }
}
