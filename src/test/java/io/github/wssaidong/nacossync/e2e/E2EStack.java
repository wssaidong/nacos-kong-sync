package io.github.wssaidong.nacossync.e2e;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.InternetProtocol;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Assumptions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.containers.wait.strategy.WaitStrategy;
import org.testcontainers.utility.DockerImageName;

/**
 * 完整 E2E 栈:真实 PostgreSQL、Kong 3.9.2 / 3.0.1、Nacos 2.5.5、Nacos 3.3.1(开鉴权)。
 * 同 JVM 内多个 IT 类共用一个栈,避免重复启动容器。
 */
final class E2EStack implements AutoCloseable {

    static final String NACOS3_USER = "nacos";
    static final String NACOS3_PASSWORD = "e2e-pass-123";
    static final String SECRET_DIR = "target/e2e-secrets";
    static final String NACOS3_SECRET_NAME = "E2E_NACOS3_PASSWORD";

    private static E2EStack instance;
    private static boolean attempted;

    private Network network;
    private GenericContainer<?> postgres;
    private GenericContainer<?> kong392;
    private GenericContainer<?> kong301;
    private GenericContainer<?> nacos255;
    private GenericContainer<?> nacos331;

    private E2EStack() {}

    @SuppressWarnings("IllegalCatch")
    static synchronized E2EStack get() {
        if (!attempted) {
            attempted = true;
            if (DockerClientFactory.instance().isDockerAvailable()) {
                E2EStack stack = new E2EStack();
                try {
                    stack.start();
                } catch (RuntimeException e) {
                    stack.close();
                    throw e;
                }
                instance = stack;
                Runtime.getRuntime().addShutdownHook(new Thread(instance::closeQuietly));
            }
        }
        Assumptions.assumeTrue(instance != null, "Docker is not available, skipping full E2E tests");
        return instance;
    }

    private void start() {
        writeSecretFile();
        network = Network.newNetwork();
        postgres = startPostgres();
        createKongDatabase();
        int[] nacos2Ports = freePortPairFrom(28000);
        int[] nacos3Ports = freePortPairFrom(nacos2Ports[0] + 137);
        CompletableFuture<GenericContainer<?>> fKong392 =
                CompletableFuture.supplyAsync(() -> startKong("kong392", "kong", "kong:3.9.2-ubuntu"));
        CompletableFuture<GenericContainer<?>> fKong301 =
                CompletableFuture.supplyAsync(() -> startKong("kong301", "kong301", "kong:3.0.1-ubuntu"));
        CompletableFuture<GenericContainer<?>> fNacos255 =
                CompletableFuture.supplyAsync(() -> startNacos255(nacos2Ports));
        CompletableFuture<GenericContainer<?>> fNacos331 =
                CompletableFuture.supplyAsync(() -> startNacos331(nacos3Ports));
        kong392 = join(fKong392, "Kong 3.9.2");
        kong301 = join(fKong301, "Kong 3.0.1");
        nacos255 = join(fNacos255, "Nacos 2.5.5");
        nacos331 = join(fNacos331, "Nacos 3.3.1");
        initializeNacos3Admin();
    }

    private void writeSecretFile() {
        try {
            Path dir = Path.of(SECRET_DIR);
            Files.createDirectories(dir);
            Files.writeString(dir.resolve(NACOS3_SECRET_NAME), NACOS3_PASSWORD + "\n");
        } catch (IOException e) {
            throw new IllegalStateException("cannot create E2E secret dir", e);
        }
    }

    private GenericContainer<?> startPostgres() {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse("postgres:16-alpine"))
                .withNetwork(network)
                .withNetworkAliases("postgres")
                .withEnv("POSTGRES_USER", "kong")
                .withEnv("POSTGRES_PASSWORD", "kong-it")
                .withEnv("POSTGRES_DB", "kong")
                .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2))
                .withStartupTimeout(Duration.ofMinutes(2));
        container.start();
        return container;
    }

    private void createKongDatabase() {
        try {
            var result = postgres.execInContainer("psql", "-U", "kong", "-d", "kong", "-c", "CREATE DATABASE kong301");
            if (result.getExitCode() != 0) {
                throw new IllegalStateException("cannot create kong301 database: " + result.getStderr());
            }
        } catch (IOException | InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("cannot create kong301 database", e);
        }
    }

    private GenericContainer<?> startKong(String alias, String database, String image) {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(image))
                .withNetwork(network)
                .withNetworkAliases(alias)
                .withExposedPorts(8001, 8000)
                .withEnv("KONG_DATABASE", "postgres")
                .withEnv("KONG_PG_HOST", "postgres")
                .withEnv("KONG_PG_PORT", "5432")
                .withEnv("KONG_PG_USER", "kong")
                .withEnv("KONG_PG_PASSWORD", "kong-it")
                .withEnv("KONG_PG_DATABASE", database)
                .withEnv("KONG_ADMIN_LISTEN", "0.0.0.0:8001")
                .withEnv("KONG_PROXY_LISTEN", "0.0.0.0:8000")
                .withEnv("KONG_PROXY_ACCESS_LOG", "/dev/stdout")
                .withEnv("KONG_ADMIN_ACCESS_LOG", "/dev/stdout")
                .withEnv("KONG_PROXY_ERROR_LOG", "/dev/stderr")
                .withEnv("KONG_ADMIN_ERROR_LOG", "/dev/stderr")
                .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/sh")
                        .withCmd("-c", "kong migrations bootstrap && kong start && tail -f /dev/null"))
                .waitingFor(
                        Wait.forHttp("/").forPort(8001).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));
        container.start();
        return container;
    }

    private GenericContainer<?> startNacos255(int[] ports) {
        GenericContainer<?> container = nacosContainer(
                        "nacos/nacos-server:v2.5.5",
                        ports,
                        Wait.forHttp("/nacos/v1/ns/instance/list?serviceName=__nks_e2e_probe__")
                                .forPort(8848)
                                .forStatusCode(200)
                                .withStartupTimeout(Duration.ofMinutes(4)))
                .withEnv("MODE", "standalone")
                .withEnv("JVM_XMS", "256m")
                .withEnv("JVM_XMX", "512m");
        container.start();
        return container;
    }

    private GenericContainer<?> startNacos331(int[] ports) {
        GenericContainer<?> container = nacosContainer(
                        "nacos/nacos-server:v3.3.1",
                        ports,
                        Wait.forHttp("/nacos/v3/admin/core/state")
                                .forPort(8848)
                                .forStatusCode(200)
                                .withStartupTimeout(Duration.ofMinutes(5)))
                .withEnv("MODE", "standalone")
                .withEnv("JVM_XMS", "256m")
                .withEnv("JVM_XMX", "512m")
                .withEnv("NACOS_AUTH_ENABLE", "true")
                .withEnv("NACOS_AUTH_TOKEN", "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=")
                .withEnv("NACOS_AUTH_IDENTITY_KEY", "serverIdentity")
                .withEnv("NACOS_AUTH_IDENTITY_VALUE", "security");
        container.start();
        return container;
    }

    private GenericContainer<?> nacosContainer(String image, int[] ports, WaitStrategy waitStrategy) {
        return new GenericContainer<>(DockerImageName.parse(image))
                .withExposedPorts(8848, 9848)
                .withCreateContainerCmdModifier(cmd -> {
                    Ports bindings = new Ports();
                    bindings.bind(new ExposedPort(8848, InternetProtocol.TCP), Ports.Binding.bindPort(ports[0]));
                    bindings.bind(new ExposedPort(9848, InternetProtocol.TCP), Ports.Binding.bindPort(ports[1]));
                    cmd.getHostConfig().withPortBindings(bindings);
                })
                .waitingFor(waitStrategy);
    }

    @SuppressWarnings("IllegalCatch")
    private void initializeNacos3Admin() {
        try {
            String base = nacos331BaseUrl();
            Map<String, String> form = Map.of("username", NACOS3_USER, "password", NACOS3_PASSWORD);
            HttpResponse<String> init = E2EHttp.postForm(base + "/nacos/v3/auth/user/admin", form, Map.of());
            if (init.statusCode() != 200) {
                HttpResponse<String> retry = E2EHttp.postForm(
                        base + "/nacos/v3/auth/user/admin?password=" + E2EHttp.enc(NACOS3_PASSWORD),
                        Map.of(),
                        Map.of());
                if (retry.statusCode() != 200) {
                    throw new IllegalStateException(
                            "cannot initialize Nacos 3 admin: " + init.statusCode() + " " + init.body());
                }
            }
            HttpResponse<String> login = E2EHttp.postForm(base + "/nacos/v3/auth/user/login", form, Map.of());
            if (login.statusCode() != 200 || !login.body().contains("accessToken")) {
                throw new IllegalStateException(
                        "cannot login Nacos 3 admin: " + login.statusCode() + " " + login.body());
            }
        } catch (Exception e) {
            throw new IllegalStateException("cannot initialize Nacos 3 admin", e);
        }
    }

    private static int[] freePortPairFrom(int startBase) {
        for (int base = startBase; base < 45000; base += 137) {
            if (isFree(base) && isFree(base + 1000)) {
                return new int[] {base, base + 1000};
            }
        }
        throw new IllegalStateException("cannot find free port pair for Nacos");
    }

    private static boolean isFree(int port) {
        try (ServerSocket socket = new ServerSocket(port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static <T> T join(CompletableFuture<T> future, String label) {
        try {
            return future.get();
        } catch (InterruptedException | java.util.concurrent.ExecutionException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            Throwable cause = e.getCause() == null ? e : e.getCause();
            throw new IllegalStateException("failed to start " + label + ": " + cause.getMessage(), cause);
        }
    }

    String kong392AdminUrl() {
        return "http://127.0.0.1:" + kong392.getMappedPort(8001);
    }

    String kong392ProxyUrl() {
        return "http://127.0.0.1:" + kong392.getMappedPort(8000);
    }

    String kong301AdminUrl() {
        return "http://127.0.0.1:" + kong301.getMappedPort(8001);
    }

    /** 灾难演练(issue 27):暂停/恢复 Kong 3.0.1 容器,模拟灾站宕机与恢复。 */
    void pauseKong301() {
        DockerClientFactory.instance()
                .client()
                .pauseContainerCmd(kong301.getContainerId())
                .exec();
    }

    void unpauseKong301() {
        DockerClientFactory.instance()
                .client()
                .unpauseContainerCmd(kong301.getContainerId())
                .exec();
    }

    @SuppressWarnings("IllegalCatch")
    void unpauseKong301Quietly() {
        if (kong301 == null) {
            return;
        }
        try {
            unpauseKong301();
        } catch (Exception ignored) {
            // 未处于暂停态或 Docker 不可用时忽略
        }
    }

    String nacos255Address() {
        return "127.0.0.1:" + nacos255.getMappedPort(8848);
    }

    String nacos331Address() {
        return "127.0.0.1:" + nacos331.getMappedPort(8848);
    }

    String nacos255BaseUrl() {
        return "http://" + nacos255Address();
    }

    String nacos331BaseUrl() {
        return "http://" + nacos331Address();
    }

    Network network() {
        return network;
    }

    @SuppressWarnings("IllegalCatch")
    @Override
    public void close() {
        List<AutoCloseable> closers = new ArrayList<>();
        addCloser(closers, nacos331);
        addCloser(closers, nacos255);
        addCloser(closers, kong301);
        addCloser(closers, kong392);
        addCloser(closers, postgres);
        addCloser(closers, network);
        for (AutoCloseable closer : closers) {
            try {
                closer.close();
            } catch (Exception ignored) {
                // 清理容器失败不掩盖测试结果
            }
        }
    }

    private static void addCloser(List<AutoCloseable> closers, AutoCloseable closer) {
        if (closer != null) {
            closers.add(closer);
        }
    }

    @SuppressWarnings("IllegalCatch")
    private void closeQuietly() {
        close();
    }
}
