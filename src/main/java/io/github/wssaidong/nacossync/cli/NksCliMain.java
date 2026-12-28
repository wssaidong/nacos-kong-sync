package io.github.wssaidong.nacossync.cli;

import io.github.wssaidong.nacossync.ClientModes;

/**
 * native-image 入口(issue 32):二进制固定走客户端路径(CLI 动词 + --mcp stdio),任何参数不进 Spring。
 */
public final class NksCliMain {

    private NksCliMain() {}

    public static void main(String[] args) {
        System.exit(ClientModes.run(args));
    }
}
