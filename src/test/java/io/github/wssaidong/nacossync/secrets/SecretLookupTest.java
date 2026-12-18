package io.github.wssaidong.nacossync.secrets;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * 凭据读取顺序:先同名环境变量,再凭据目录下的同名文件;读不到为 empty;没配名字为空串。
 */
class SecretLookupTest {

    @TempDir
    Path tempDir;

    private SecretLookup lookupWith(Map<String, String> env) {
        return new SecretLookup(env::get, () -> tempDir.toString());
    }

    @Test
    void envVarWins() throws IOException {
        Files.writeString(tempDir.resolve("TOKEN"), "from-file");
        SecretLookup lookup = lookupWith(new HashMap<>(Map.of("TOKEN", "from-env")));
        assertThat(lookup.lookup("TOKEN")).contains("from-env");
    }

    @Test
    void fileIsFallbackAndTrimmed() throws IOException {
        Files.writeString(tempDir.resolve("TOKEN"), "from-file\n");
        SecretLookup lookup = lookupWith(Map.of());
        assertThat(lookup.lookup("TOKEN")).contains("from-file");
    }

    @Test
    void missingEverywhereIsEmpty() {
        assertThat(lookupWith(Map.of()).lookup("TOKEN")).isEmpty();
    }

    @Test
    void blankNameMeansNotRequired() {
        assertThat(lookupWith(Map.of()).lookup(" ")).contains("");
        assertThat(lookupWith(Map.of()).lookup(null)).contains("");
    }

    @Test
    void unreadableFileIsEmpty() throws IOException {
        Path file = tempDir.resolve("TOKEN");
        Files.writeString(file, "secret");
        assertThat(lookupWith(Map.of()).lookup("TOKEN")).contains("secret");
        Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("---------"));
        assertThat(lookupWith(Map.of()).lookup("TOKEN")).isEmpty();
    }

    @Test
    void unsafeSecretNamesAreRejected() throws IOException {
        Files.writeString(tempDir.resolve("TOKEN"), "secret");
        SecretLookup lookup = lookupWith(Map.of());
        assertThat(lookup.lookup("../TOKEN")).isEmpty();
        assertThat(lookup.lookup("sub/TOKEN")).isEmpty();
        assertThat(lookup.lookup("TOKEN..x")).isEmpty();
        assertThat(lookup.lookup("TOKEN;rm")).isEmpty();
    }
}
