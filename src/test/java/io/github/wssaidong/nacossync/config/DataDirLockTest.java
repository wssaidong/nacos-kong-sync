package io.github.wssaidong.nacossync.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DataDirLockTest {

    @TempDir
    Path tempDir;

    @Test
    void secondProcessOnSameDataDirFailsWithClearMessage() throws Exception {
        Path dataDir = Files.createDirectories(tempDir.resolve("data"));
        Path lockFile = dataDir.toAbsolutePath().normalize().resolve(DataDirLock.LOCK_FILE_NAME);
        ForeignLock foreign = ForeignLock.start(tempDir, lockFile);
        try {
            assertThatThrownBy(() -> DataDirLock.acquire(dataDir))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("数据目录被锁定")
                    .hasMessageContaining("已有实例在运行")
                    .hasMessageContaining(lockFile.toString())
                    .hasMessageContaining("nks.data-dir");
        } finally {
            foreign.close();
        }
    }

    @Test
    void lockCanBeReacquiredAfterOtherProcessReleases() throws Exception {
        Path dataDir = Files.createDirectories(tempDir.resolve("reacquire"));
        Path lockFile = dataDir.toAbsolutePath().normalize().resolve(DataDirLock.LOCK_FILE_NAME);
        ForeignLock foreign = ForeignLock.start(tempDir, lockFile);
        try {
            foreign.release();
            assertThat(DataDirLock.acquire(dataDir)).isTrue();
            DataDirLock.releaseOne(dataDir);
        } finally {
            foreign.close();
        }
    }

    @Test
    void differentDataDirsDoNotInterfere() throws IOException {
        Path dirA = Files.createDirectories(tempDir.resolve("a"));
        Path dirB = Files.createDirectories(tempDir.resolve("b"));
        assertThat(DataDirLock.acquire(dirA)).isTrue();
        assertThat(DataDirLock.acquire(dirB)).isTrue();
        DataDirLock.releaseOne(dirA);
        DataDirLock.releaseOne(dirB);
    }

    @Test
    void sameJvmAcquireSharesAndReacquiresAfterFullRelease() throws IOException {
        Path dir = Files.createDirectories(tempDir.resolve("c"));
        assertThat(DataDirLock.acquire(dir)).isTrue();
        assertThat(DataDirLock.acquire(dir)).isFalse();
        DataDirLock.releaseOne(dir);
        DataDirLock.releaseOne(dir);
        assertThat(DataDirLock.acquire(dir)).isTrue();
        DataDirLock.releaseOne(dir);
    }

    /**
     * 用独立 JVM 进程持有锁,模拟同一数据目录上的第二个实例;通过信号文件确认锁已到手。
     */
    private static final class ForeignLock {

        private static final String HELPER_SOURCE = """
            import java.io.RandomAccessFile;
            import java.nio.channels.FileChannel;
            import java.nio.charset.StandardCharsets;
            import java.nio.file.Files;
            import java.nio.file.Path;

            public class ForeignLockHelper {
                public static void main(String[] args) throws Exception {
                    FileChannel channel = new RandomAccessFile(args[0], "rw").getChannel();
                    channel.lock();
                    Files.writeString(Path.of(args[1]), "LOCKED", StandardCharsets.UTF_8);
                    Thread.sleep(30_000);
                }
            }
            """;

        private final Process process;

        private ForeignLock(Process process) {
            this.process = process;
        }

        static ForeignLock start(Path helperDir, Path lockFile) throws IOException, InterruptedException {
            Path source = helperDir.resolve("ForeignLockHelper.java");
            Path signal = helperDir.resolve("locked.signal");
            Files.deleteIfExists(signal);
            Files.writeString(source, HELPER_SOURCE, StandardCharsets.UTF_8);
            String javaBin =
                    Path.of(System.getProperty("java.home"), "bin", "java").toString();
            Process process = new ProcessBuilder(
                            javaBin,
                            source.toAbsolutePath().toString(),
                            lockFile.toAbsolutePath().toString(),
                            signal.toAbsolutePath().toString())
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            awaitSignal(signal);
            return new ForeignLock(process);
        }

        private static void awaitSignal(Path signal) throws InterruptedException {
            for (int i = 0; i < 100 && Files.notExists(signal); i++) {
                TimeUnit.MILLISECONDS.sleep(100);
            }
            if (Files.notExists(signal)) {
                throw new IllegalStateException("helper JVM 10s 内未拿到锁,无法模拟第二个实例");
            }
        }

        void release() throws InterruptedException {
            process.destroy();
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
            }
        }

        void close() {
            process.destroyForcibly();
        }
    }
}
