package io.github.wssaidong.nacossync.mcp;

import io.github.wssaidong.nacossync.client.ClientConfig;
import io.github.wssaidong.nacossync.client.NksApiClient;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema.Implementation;
import io.modelcontextprotocol.spec.McpSchema.ServerCapabilities;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import org.slf4j.LoggerFactory;

/**
 * --mcp 模式(issue 24):只起 stdio 工具循环,不起 web/reconciler,不读写数据目录与锁。
 */
public final class McpMode {

    private static final String SERVER_NAME = "nacos-kong-sync";

    private McpMode() {}

    public static int run(String[] args, String envApiKey, InputStream stdin) {
        Options options;
        try {
            options = Options.parse(args, envApiKey);
        } catch (IllegalArgumentException e) {
            System.err.append("nks: ").append(e.getMessage()).append("\n");
            return 2;
        }
        McpLogging.routeLogsToStderr();
        NksApiClient client = new NksApiClient(options.server(), options.apiKey());

        CountDownLatch stdinClosed = new CountDownLatch(1);
        InputStream guarded = eofGuard(stdin, stdinClosed);
        McpSyncServer server = McpServer.sync(
                        new StdioServerTransportProvider(McpJsonDefaults.getMapper(), guarded, System.out))
                .serverInfo(new Implementation(SERVER_NAME, version()))
                .capabilities(ServerCapabilities.builder().tools(true).build())
                .tools(NksMcpTools.build(client))
                .build();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> closeQuietly(server)));
        awaitStdinClose(stdinClosed);
        closeQuietly(server);
        return 0;
    }

    private static InputStream eofGuard(InputStream stdin, CountDownLatch stdinClosed) {
        return new FilterInputStream(stdin) {
            @Override
            public int read() throws IOException {
                int value = super.read();
                if (value == -1) {
                    stdinClosed.countDown();
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int read = super.read(buffer, offset, length);
                if (read == -1) {
                    stdinClosed.countDown();
                }
                return read;
            }
        };
    }

    private static void awaitStdinClose(CountDownLatch stdinClosed) {
        try {
            stdinClosed.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @SuppressWarnings("IllegalCatch")
    private static void closeQuietly(McpSyncServer server) {
        try {
            server.closeGracefully();
        } catch (Exception e) {
            LoggerFactory.getLogger(McpMode.class).debug("closeGracefully failed", e);
        }
    }

    private static String version() {
        String version = McpMode.class.getPackage() == null
                ? null
                : McpMode.class.getPackage().getImplementationVersion();
        return version == null ? "dev" : version;
    }

    record Options(String server, String apiKey) {

        static Options parse(String[] args, String envApiKey) {
            String server = ClientConfig.DEFAULT_SERVER;
            String apiKey = null;
            for (int i = 0; i < args.length; i++) {
                String arg = args[i];
                if (arg.equals("--mcp")) {
                    continue;
                }
                if (arg.startsWith("--server=")) {
                    server = ClientConfig.normalizeServer(valueOf(arg, "--server="));
                    continue;
                }
                if (arg.equals("--server")) {
                    server = ClientConfig.normalizeServer(requireValue(args, ++i, "--server"));
                    continue;
                }
                if (arg.startsWith("--api-key=")) {
                    apiKey = valueOf(arg, "--api-key=");
                    continue;
                }
                if (arg.equals("--api-key")) {
                    apiKey = requireValue(args, ++i, "--api-key");
                    continue;
                }
                throw new IllegalArgumentException("未知选项: " + arg + "(--mcp 模式仅支持 --server 与 --api-key)");
            }
            return new Options(server, ClientConfig.resolveApiKey(apiKey, envApiKey));
        }

        private static String valueOf(String arg, String prefix) {
            return arg.substring(prefix.length());
        }

        private static String requireValue(String[] args, int index, String option) {
            if (index >= args.length) {
                throw new IllegalArgumentException("选项 " + option + " 缺少参数值");
            }
            return args[index];
        }
    }
}
