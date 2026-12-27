package io.github.wssaidong.nacossync.cli;

import picocli.CommandLine.Option;

/**
 * 各级命令共用的 --help 选项(mixin)。
 */
final class CliHelp {

    @Option(
            names = {"-h", "--help"},
            usageHelp = true,
            description = "显示帮助。")
    boolean help;
}
