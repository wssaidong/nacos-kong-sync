package io.github.wssaidong.nacossync.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;
import picocli.CommandLine.Command;

class NksCliTest {

    private MockWebServer server;
    private ByteArrayOutputStream out;
    private ByteArrayOutputStream err;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
        out = new ByteArrayOutputStream();
        err = new ByteArrayOutputStream();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private int run(String... args) {
        return NksCli.execute(withServer(args), outWriter(), errWriter());
    }

    private java.io.PrintWriter outWriter() {
        return new java.io.PrintWriter(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), true);
    }

    private java.io.PrintWriter errWriter() {
        return new java.io.PrintWriter(new java.io.OutputStreamWriter(err, StandardCharsets.UTF_8), true);
    }

    private String[] withServer(String... args) {
        String[] all = new String[args.length + 2];
        all[0] = "--server";
        all[1] = server.url("/").toString().replaceAll("/$", "");
        System.arraycopy(args, 0, all, 2, args.length);
        return all;
    }

    private void enqueue(String body) {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(body));
    }

    private String stdout() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private String stderr() {
        return err.toString(StandardCharsets.UTF_8);
    }

    @Test
    void rootHelpListsCommandGroups() {
        int code = run("--help");

        assertThat(code).isZero();
        assertThat(stdout())
                .contains("subscription")
                .contains("registry")
                .contains("cluster")
                .contains("--server");
    }

    @Test
    void groupHelpIsAvailable() {
        assertThat(run("subscription", "--help")).isZero();
        assertThat(stdout()).contains("list").contains("get").contains("create").contains("delete");

        assertThat(run("registry", "notify", "--help")).isZero();
        assertThat(stdout()).contains("--services");
    }

    @Test
    void subscriptionListPassesFilters() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        int code = run("subscription", "list", "--kong", "k1", "--registry", "r1");

        assertThat(code).isZero();
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions?kong=k1&registry=r1");
        assertThat(stdout()).contains("items");
    }

    @Test
    void subscriptionGetPrintsData() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\",\"enabled\":true}}");

        assertThat(run("subscription", "get", "demo")).isZero();

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo");
        assertThat(stdout()).contains("\"name\" : \"demo\"");
    }

    @Test
    void subscriptionCreateBuildsSnakeCaseBody() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");

        int code = run(
                "subscription",
                "create",
                "--name",
                "demo",
                "--kong-cluster",
                "k1",
                "--registry",
                "r1",
                "--services",
                "a,b",
                "--namespace",
                "prod",
                "--adopt-existing",
                "true",
                "--upstream-config",
                "{\"slots\":100}");

        assertThat(code).isZero();
        RecordedRequest request = server.takeRequest();
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions");
        assertThat(request.getBody().readUtf8())
                .contains("\"name\"")
                .contains("\"kong_cluster\":\"k1\"")
                .contains("\"services\":[\"a\",\"b\"]")
                .contains("\"namespace\":\"prod\"")
                .contains("\"adopt_existing\":true")
                .contains("\"upstream_config\":{\"slots\":100}");
    }

    @Test
    void subscriptionCreateRequiresNameAndServices() {
        int code = run("subscription", "create", "--kong-cluster", "k1", "--registry", "r1");

        assertThat(code).isNotZero();
        assertThat(stderr()).contains("--name");
    }

    @Test
    void subscriptionUpdatePutsPartialBody() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");

        assertThat(run("subscription", "update", "demo", "--services", "[\"a\"]"))
                .isZero();

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("PUT");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo");
        assertThat(request.getBody().readUtf8()).contains("\"services\":[\"a\"]");
    }

    @Test
    void subscriptionNotificationsOptionPassesThroughAsJson() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");

        assertThat(run(
                        "subscription",
                        "update",
                        "demo",
                        "--notifications",
                        "[{\"url\":\"http://hook.example\",\"format\":\"wecom\"}]"))
                .isZero();

        RecordedRequest request = server.takeRequest();
        assertThat(request.getBody().readUtf8())
                .contains("\"notifications\":[{\"url\":\"http://hook.example\",\"format\":\"wecom\"}]");
    }

    @Test
    void subscriptionDeletePassesCleanupFlags() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"subscription\":\"demo\",\"deleted\":[]}}");

        assertThat(run("subscription", "delete", "demo", "--cleanup", "--dry-run"))
                .isZero();

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo?cleanup=true&dryRun=true");
        assertThat(stdout()).contains("deleted");
    }

    @Test
    void subscriptionDeletePlainOmitsQuery() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":null}");

        assertThat(run("subscription", "delete", "demo")).isZero();

        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo");
    }

    @Test
    void subscriptionResumePostsAction() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"action\":\"continue_cleanup\",\"cleanup\":{}}}");

        assertThat(run("subscription", "resume", "demo", "--action", "continue_cleanup"))
                .isZero();

        RecordedRequest request = server.takeRequest();
        assertThat(request.getMethod()).isEqualTo("POST");
        assertThat(request.getPath()).isEqualTo("/api/v1/subscriptions/demo/resume");
        assertThat(request.getBody().readUtf8()).contains("\"action\":\"continue_cleanup\"");
        assertThat(stdout()).contains("continue_cleanup");
    }

    @Test
    void subscriptionResumeRejectsMissingAction() {
        assertThat(run("subscription", "resume", "demo")).isNotZero();
        assertThat(stderr()).isNotBlank();
    }

    @Test
    void subscriptionStatusEventsSyncHitSubPaths() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"name\":\"demo\"}}");
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"triggered\":[\"demo\"]}}");

        assertThat(run("subscription", "status", "demo")).isZero();
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo/status");

        assertThat(run("subscription", "events", "demo", "--service", "svc", "--limit", "5"))
                .isZero();
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo/events?service=svc&limit=5");

        assertThat(run("subscription", "sync", "demo")).isZero();
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/demo/sync");
    }

    @Test
    void registryAndClusterCommands() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"triggered\":[]}}");
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        assertThat(run("registry", "list")).isZero();
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/registries");

        assertThat(run("registry", "notify", "prod", "--services", "a,b")).isZero();
        RecordedRequest notify = server.takeRequest();
        assertThat(notify.getPath()).isEqualTo("/api/v1/registries/prod/notify");
        assertThat(notify.getBody().readUtf8()).isEqualTo("{\"services\":[\"a\",\"b\"]}");

        assertThat(run("cluster", "list")).isZero();
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/kong-clusters");
    }

    @Test
    void replicationTargetCommandsHitPathsAndBodies() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");
        assertThat(run("subscription", "targets", "list", "sub-a")).isZero();
        assertThat(server.takeRequest().getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets");
        assertThat(stdout()).contains("total");

        enqueue("{\"success\":true,\"code\":0,\"data\":{\"kong_cluster\":\"kong-b\"}}");
        assertThat(run(
                        "subscription",
                        "targets",
                        "add",
                        "sub-a",
                        "--kong-cluster",
                        "kong-b",
                        "--sync-policy",
                        "{\"drain_sec\":30}",
                        "--enabled",
                        "false"))
                .isZero();
        RecordedRequest add = server.takeRequest();
        assertThat(add.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets");
        String addBody = add.getBody().readUtf8();
        assertThat(addBody).contains("\"kong_cluster\":\"kong-b\"");
        assertThat(addBody).contains("\"sync_policy\":{\"drain_sec\":30}");
        assertThat(addBody).contains("\"enabled\":false");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        assertThat(run(
                        "subscription",
                        "targets",
                        "update",
                        "sub-a",
                        "kong-b",
                        "--sync-policy",
                        "{\"weight_strategy\":\"raw\"}"))
                .isZero();
        RecordedRequest update = server.takeRequest();
        assertThat(update.getMethod()).isEqualTo("PUT");
        assertThat(update.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets/kong-b");

        enqueue("{\"success\":true,\"code\":0,\"data\":{}}");
        assertThat(run("subscription", "targets", "remove", "sub-a", "kong-b")).isZero();
        RecordedRequest remove = server.takeRequest();
        assertThat(remove.getMethod()).isEqualTo("DELETE");
        assertThat(remove.getPath()).isEqualTo("/api/v1/subscriptions/sub-a/targets/kong-b");
    }

    @Test
    void targetsAddRequiresKongClusterOption() {
        int code = run("subscription", "targets", "add", "sub-a");

        assertThat(code).isNotZero();
        assertThat(stderr()).contains("--kong-cluster");
    }

    @Test
    void apiFailureExitsNonZeroWithReadableError() {
        server.enqueue(new MockResponse()
                .setResponseCode(404)
                .setHeader("Content-Type", "application/json")
                .setBody("{\"success\":false,\"code\":404,\"message\":\"subscription not found\"}"));

        int code = run("subscription", "get", "missing");

        assertThat(code).isEqualTo(1);
        assertThat(stderr()).contains("subscription not found").contains("404");
    }

    @Test
    void unknownSubcommandFailsWithUsage() {
        int code = run("subscription", "bogus");

        assertThat(code).isNotZero();
        assertThat(stderr()).isNotEmpty();
    }

    @Test
    void apiKeyFlagReachesServer() throws Exception {
        enqueue("{\"success\":true,\"code\":0,\"data\":{\"items\":[],\"total\":0}}");

        int code = NksCli.execute(
                new String[] {
                    "--server",
                    server.url("/").toString().replaceAll("/$", ""),
                    "--api-key",
                    "from-flag",
                    "subscription",
                    "list"
                },
                outWriter(),
                errWriter());

        assertThat(code).isZero();
        assertThat(server.takeRequest().getHeader("X-API-Key")).isEqualTo("from-flag");
    }

    @Test
    void serverDefaultsToLocalhost8080() {
        assertThat(new NksCli().effectiveServer()).isEqualTo("http://localhost:8080");
    }

    @Test
    void apiKeyResolutionPrefersFlagOverEnv() {
        assertThat(NksCli.resolveApiKey("flag-key", "env-key")).isEqualTo("flag-key");
        assertThat(NksCli.resolveApiKey("", "env-key")).isEqualTo("env-key");
        assertThat(NksCli.resolveApiKey(null, "env-key")).isEqualTo("env-key");
        assertThat(NksCli.resolveApiKey(null, "")).isEmpty();
    }

    @Test
    void topLevelVerbsDerivedFromPicocliCommandTree() {
        assertThat(NksCli.topLevelVerbs()).containsExactlyInAnyOrder("subscription", "registry", "cluster");
    }

    @Test
    void topLevelVerbsFollowNewlyRegisteredCommand() {
        CommandLine root = new CommandLine(new NksCli());
        root.addSubcommand("backup", new BackupCmd());
        assertThat(NksCli.topLevelVerbs(root)).contains("backup");
    }

    @Command(name = "backup", description = "测试用合成顶层命令。")
    static final class BackupCmd implements Runnable {

        @Override
        public void run() {}
    }

    @Test
    void bareGlobalOptionMissingValueFailsReadableBeforeAnyServerStartup() {
        int code = NksCli.execute(new String[] {"--server"}, outWriter(), errWriter());

        assertThat(code).isEqualTo(2);
        assertThat(stderr()).contains("Missing required parameter");
        assertThat(stderr()).contains("--server");
    }
}
