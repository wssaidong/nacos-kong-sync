package io.github.wssaidong.nacossync.cli;

/**
 * CLI 可读错误:由根命令统一转 stderr + 非零退出码。
 */
public class CliException extends RuntimeException {

    public CliException(String message) {
        super(message);
    }

    public CliException(String message, Throwable cause) {
        super(message, cause);
    }
}
