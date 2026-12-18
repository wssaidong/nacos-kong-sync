package io.github.wssaidong.nacossync.secrets;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * 凭据读取(设计第 6 节):先找同名环境变量,再找凭据目录(NKS_SECRET_DIR)下的同名文件。
 * 返回 empty 表示配了名字但读不到;返回空串表示没要求凭据。
 */
public final class SecretLookup {

    private final Function<String, String> env;
    private final Supplier<String> secretDir;
    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]+");

    public SecretLookup() {
        this(System::getenv, () -> System.getenv("NKS_SECRET_DIR"));
    }

    public SecretLookup(Function<String, String> env, Supplier<String> secretDir) {
        this.env = env;
        this.secretDir = secretDir;
    }

    public Optional<String> lookup(String secretEnv) {
        if (secretEnv == null || secretEnv.isBlank()) {
            return Optional.of("");
        }
        String name = secretEnv.trim();
        if (!isSafeName(name)) {
            return Optional.empty();
        }
        String value = env.apply(name);
        if (value != null && !value.isBlank()) {
            return Optional.of(value.trim());
        }
        String dir = secretDir.get();
        if (dir != null && !dir.isBlank()) {
            Path file = Path.of(dir.trim(), name);
            if (Files.isReadable(file)) {
                try {
                    String content = Files.readString(file).trim();
                    if (!content.isEmpty()) {
                        return Optional.of(content);
                    }
                } catch (IOException e) {
                    return Optional.empty();
                }
            }
        }
        return Optional.empty();
    }

    private static boolean isSafeName(String name) {
        return SAFE_NAME.matcher(name).matches() && !name.contains("..");
    }
}
