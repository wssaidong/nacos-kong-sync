package io.github.wssaidong.nacossync;

import io.github.wssaidong.nacossync.cli.NksCli;
import io.github.wssaidong.nacossync.mcp.McpMode;
import java.io.PrintWriter;
import java.util.Set;

/**
 * 客户端模式分发(issue 24):--mcp 或 CLI 动词直接走薄客户端,不启动 Spring。
 */
public final class ClientModes {

    private static final Set<String> CLI_VERBS = Set.of("subscription", "registry", "cluster");

    private ClientModes() {}

    public static boolean isClientInvocation(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--mcp")) {
                return true;
            }
            if (arg.equals("-h") || arg.equals("--help")) {
                return true;
            }
            if (arg.equals("--server") || arg.equals("--api-key")) {
                i++;
                continue;
            }
            if (arg.startsWith("--")) {
                continue;
            }
            return CLI_VERBS.contains(arg);
        }
        return false;
    }

    public static int run(String[] args) {
        if (isMcp(args)) {
            return McpMode.run(args, System.getenv("NKS_API_KEY"), System.in);
        }
        return NksCli.execute(args, new PrintWriter(System.out, true), new PrintWriter(System.err, true));
    }

    private static boolean isMcp(String[] args) {
        for (String arg : args) {
            if (arg.equals("--mcp")) {
                return true;
            }
        }
        return false;
    }
}
