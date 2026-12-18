package io.github.wssaidong.nacossync.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.domain.Instance;
import io.github.wssaidong.nacossync.domain.KongCluster;
import io.github.wssaidong.nacossync.domain.Registry;
import io.github.wssaidong.nacossync.domain.RegistryTransport;
import io.github.wssaidong.nacossync.domain.Target;
import io.github.wssaidong.nacossync.domain.UpstreamConfig;
import io.github.wssaidong.nacossync.kong.KongAdminClient;
import io.github.wssaidong.nacossync.registry.NacosCredentials;
import io.github.wssaidong.nacossync.registry.NacosInstanceSource;
import io.github.wssaidong.nacossync.registry.RegistryVersionDetector;
import io.github.wssaidong.nacossync.secrets.SecretLookup;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

/**
 * 真实容器端到端冒烟:真实 Nacos 2.5.5 实例列表/版本探测 + 真实 Kong 3.9.2 写入流。
 * 默认 mvn verify 不运行;用 {@code ./mvnw -Pit verify} 运行(需要 Docker 与镜像/网络)。
 */
@Tag("integration")
class RealBackendsIT {

    private static Network network;
    private static GenericContainer<?> postgres;
    private static GenericContainer<?> kong;
    private static GenericContainer<?> nacos;

    @BeforeAll
    static void startContainers() {
        Assumptions.assumeTrue(
                DockerClientFactory.instance().isDockerAvailable(),
                "Docker is not available, skipping real backends IT");
        network = Network.newNetwork();
        postgres = new GenericContainer<>(DockerImageName.parse("postgres:16-alpine"))
                .withNetwork(network)
                .withNetworkAliases("postgres")
                .withEnv("POSTGRES_USER", "kong")
                .withEnv("POSTGRES_PASSWORD", "kong-it")
                .withEnv("POSTGRES_DB", "kong")
                .waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\s", 2))
                .withStartupTimeout(Duration.ofMinutes(2));
        postgres.start();

        kong = new GenericContainer<>(DockerImageName.parse("kong:3.9.2-ubuntu"))
                .withNetwork(network)
                .withNetworkAliases("kong")
                .withExposedPorts(8001)
                .withEnv("KONG_DATABASE", "postgres")
                .withEnv("KONG_PG_HOST", "postgres")
                .withEnv("KONG_PG_PORT", "5432")
                .withEnv("KONG_PG_USER", "kong")
                .withEnv("KONG_PG_PASSWORD", "kong-it")
                .withEnv("KONG_PG_DATABASE", "kong")
                .withEnv("KONG_ADMIN_LISTEN", "0.0.0.0:8001")
                .withEnv("KONG_PROXY_LISTEN", "0.0.0.0:8000")
                .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/bin/sh")
                        .withCmd("-c", "kong migrations bootstrap && kong start && tail -f /dev/null"))
                .waitingFor(Wait.forHttp("/").forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)));
        kong.start();

        nacos = new GenericContainer<>(DockerImageName.parse("nacos/nacos-server:v2.5.5"))
                .withExposedPorts(8848)
                .withEnv("MODE", "standalone")
                .withEnv("JVM_XMS", "256m")
                .withEnv("JVM_XMX", "512m")
                .waitingFor(Wait.forHttp("/nacos/v1/ns/instance/list?serviceName=__nks_probe__")
                        .forStatusCode(200)
                        .withStartupTimeout(Duration.ofMinutes(4)));
        nacos.start();
    }

    @AfterAll
    static void stopContainers() {
        if (nacos != null) {
            nacos.stop();
        }
        if (kong != null) {
            kong.stop();
        }
        if (postgres != null) {
            postgres.stop();
        }
        if (network != null) {
            network.close();
        }
    }

    @Test
    void realKongSupportsUpstreamAndTargetLifecycle() {
        KongCluster cluster = new KongCluster(
                "it-kong",
                "http://" + kong.getHost() + ":" + kong.getMappedPort(8001),
                null,
                null,
                10,
                false,
                false,
                null);
        SecretLookup secrets = new SecretLookup();
        String version = KongAdminClient.detectVersion(cluster, secrets);
        assertThat(version).startsWith("3.");

        KongAdminClient client = new KongAdminClient(cluster, secrets);
        client.ensureUpstream("it-sub-demo", UpstreamConfig.EMPTY, "it-sub");
        client.addTarget("it-sub-demo", "10.0.0.1:8001", 200);
        Map<String, Target> targets = client.listTargets("it-sub-demo");
        assertThat(targets).containsKey("10.0.0.1:8001");
        Target target = targets.get("10.0.0.1:8001");
        assertThat(target.weight()).isEqualTo(200);
        client.setTargetWeight("it-sub-demo", target.id(), 300);
        assertThat(client.listTargets("it-sub-demo").get("10.0.0.1:8001").weight())
                .isEqualTo(300);
        assertThat(client.findUpstream("it-sub-demo").orElseThrow().tags()).contains("nacos-sync", "nacos-sync:it-sub");
        client.removeTarget("it-sub-demo", target.id());
        assertThat(client.listTargets("it-sub-demo")).isEmpty();
    }

    @Test
    void realNacosSupportsVersionDetectionAndInstanceList() throws Exception {
        String address = nacos.getHost() + ":" + nacos.getMappedPort(8848);
        Registry discovered = new Registry(
                "it-nacos", List.of(address), null, RegistryTransport.POLL, 10, null, null, "/nacos", 10, false);
        assertThat(new RegistryVersionDetector().detect(discovered)).isEqualTo("2.x");
        Registry registry = new Registry(
                "it-nacos", List.of(address), "2.x", RegistryTransport.POLL, 10, null, null, "/nacos", 10, false);
        try (NacosInstanceSource source = new NacosInstanceSource(
                registry, "public", "DEFAULT_GROUP", new NacosCredentials(new SecretLookup()), null)) {
            assertThat(source.listInstances("it-demo-svc")).isEmpty();
            registerInstance(address, "it-demo-svc", "10.0.0.1", 8001);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            List<Instance> instances = List.of();
            while (System.nanoTime() < deadline) {
                instances = source.listInstances("it-demo-svc");
                if (!instances.isEmpty()) {
                    break;
                }
                Thread.sleep(200);
            }
            assertThat(instances).contains(new Instance("10.0.0.1", 8001, 2.0, true, true));
        }
    }

    private static void registerInstance(String address, String service, String ip, int port) throws Exception {
        String form = "serviceName=" + enc(service)
                + "&ip=" + enc(ip)
                + "&port=" + port
                + "&weight=2&healthy=true&enabled=true&ephemeral=true&namespaceId=public";
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + address + "/nacos/v1/ns/instance"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form))
                .timeout(Duration.ofSeconds(10))
                .build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualToIgnoringCase("ok");
    }

    private static String enc(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
