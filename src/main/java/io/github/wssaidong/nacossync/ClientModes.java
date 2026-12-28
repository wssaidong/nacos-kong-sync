package io.github.wssaidong.nacossync;

import io.github.wssaidong.nacossync.cli.NksCli;
import io.github.wssaidong.nacossync.mcp.McpMode;
import java.io.PrintWriter;

/**
 * 客户端模式分发(issue 24):--mcp 或 CLI 动词直接走薄客户端,不启动 Spring。
 *
 * <p>CLI 动词从 picocli 命令树派生(issue 35),此处零维护;全局选项缺值时同样路由进 CLI,
 * 由 picocli 在进 Spring 前给出可读错误与非零退出码。
 */
public final class ClientModes {

    private ClientModes() {}

    public static boolean isClientInvocation(String[] args) {
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--mcp") || arg.equals("-h") || arg.equals("--help")) {
                return true;
            }
            if (arg.equals("--server") || arg.equals("--api-key")) {
                if (i + 1 >= args.length || args[i + 1].startsWith("-")) {
                    // 缺值:交由 picocli 报可读错误 + 非零退出码,不穿透进 Spring(issue 35)。
                    return true;
                }
                i++;
                continue;
            }
            if (arg.startsWith("--")) {
                continue;
            }
            return NksCli.topLevelVerbs().contains(arg);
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
