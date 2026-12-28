package io.github.wssaidong.nacossync.cli;

import io.github.wssaidong.nacossync.client.ClientConfig;
import io.github.wssaidong.nacossync.client.NksApiClient;
import java.io.PrintWriter;
import java.util.Set;
import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * nks 根命令(issue 24):--server / --api-key 全局选项,各级 --help。
 */
@Command(
        name = "nks",
        description = "nacos-kong-sync 管理 CLI(REST API 薄客户端)。",
        subcommands = {SubscriptionCli.class, RegistryCli.class, ClusterCli.class})
public class NksCli {

    @Spec
    CommandSpec spec;

    @Mixin
    CliHelp help = new CliHelp();

    @Option(
            names = "--server",
            description = "nks 服务地址(默认 " + ClientConfig.DEFAULT_SERVER + ")。",
            defaultValue = ClientConfig.DEFAULT_SERVER)
    private String server;

    @Option(names = "--api-key", description = "API Key(默认读环境变量 NKS_API_KEY)。")
    private String apiKey;

    private final ClientFactory factory;
    private NksApiClient client;

    public NksCli() {
        this(ClientFactory.DEFAULT);
    }

    NksCli(ClientFactory factory) {
        this.factory = factory;
    }

    public static int execute(String[] args, PrintWriter out, PrintWriter err) {
        return execute(args, out, err, ClientFactory.DEFAULT);
    }

    /** 顶层 CLI 动词从 picocli 命令树派生(issue 35):新增顶层命令只改 @Command subcommands 一处。 */
    public static Set<String> topLevelVerbs() {
        return topLevelVerbs(new CommandLine(new NksCli()));
    }

    static Set<String> topLevelVerbs(CommandLine root) {
        return Set.copyOf(root.getSubcommands().keySet());
    }

    public static int execute(String[] args, PrintWriter out, PrintWriter err, ClientFactory factory) {
        return new CommandLine(new NksCli(factory))
                .setOut(out)
                .setErr(err)
                .setExecutionExceptionHandler((ex, cmd, parseResult) -> {
                    cmd.getErr().println("nks: " + ex.getMessage());
                    return 1;
                })
                .execute(args);
    }

    /** 惰性建客户端:picocli 先填充全局选项,run() 阶段才使用。 */
    NksApiClient client() {
        if (client == null) {
            client = factory.create(effectiveServer(), resolveApiKey(apiKey, System.getenv("NKS_API_KEY")));
        }
        return client;
    }

    String effectiveServer() {
        return ClientConfig.normalizeServer(server);
    }

    static String resolveApiKey(String flagValue, String envValue) {
        return ClientConfig.resolveApiKey(flagValue, envValue);
    }

    static JsonMapper prettyMapper() {
        return JsonMapper.builder()
                .enable(tools.jackson.databind.SerializationFeature.INDENT_OUTPUT)
                .build();
    }

    static void printJson(CommandSpec targetSpec, JsonNode data) {
        PrintWriter out = targetSpec.commandLine().getOut();
        if (data == null || data.isNull() || data.isMissingNode()) {
            out.println("ok");
            return;
        }
        out.println(prettyMapper().writeValueAsString(data));
    }
}
