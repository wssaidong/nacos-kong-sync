package io.github.wssaidong.nacossync;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wssaidong.nacossync.cli.NksCli;
import org.junit.jupiter.api.Test;

class ClientModesTest {

    @Test
    void mcpFlagAnywhereIsClientInvocation() {
        assertThat(ClientModes.isClientInvocation(new String[] {"--mcp"})).isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"--server", "http://x", "--mcp"}))
                .isTrue();
    }

    @Test
    void cliVerbsAreClientInvocations() {
        assertThat(ClientModes.isClientInvocation(new String[] {"subscription", "list"}))
                .isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"registry", "notify", "prod"}))
                .isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"cluster", "list"}))
                .isTrue();
    }

    @Test
    void globalOptionsBeforeVerbStillRouteToCli() {
        assertThat(ClientModes.isClientInvocation(new String[] {"--server", "http://x:8080", "subscription", "list"}))
                .isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"--api-key", "k1", "registry", "list"}))
                .isTrue();
        assertThat(ClientModes.isClientInvocation(
                        new String[] {"--server", "http://x", "--api-key", "k", "cluster", "list"}))
                .isTrue();
    }

    @Test
    void serverModeIsNotClientInvocation() {
        assertThat(ClientModes.isClientInvocation(new String[0])).isFalse();
        assertThat(ClientModes.isClientInvocation(new String[] {"--server.port=9090"}))
                .isFalse();
        assertThat(ClientModes.isClientInvocation(new String[] {"--nks.data-dir=/data"}))
                .isFalse();
        assertThat(ClientModes.isClientInvocation(new String[] {"subscriptionx", "list"}))
                .isFalse();
    }

    @Test
    void bareHelpGoesToCliInsteadOfStartingServer() {
        assertThat(ClientModes.isClientInvocation(new String[] {"--help"})).isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"-h"})).isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"--help", "--server.port=9090"}))
                .isTrue();
    }

    @Test
    void everyTopLevelVerbFromPicocliTreeRoutesToCli() {
        for (String verb : NksCli.topLevelVerbs()) {
            assertThat(ClientModes.isClientInvocation(new String[] {verb, "list"}))
                    .isTrue();
        }
    }

    @Test
    void bareGlobalOptionWithoutValueRoutesToCliInsteadOfSpring() {
        assertThat(ClientModes.isClientInvocation(new String[] {"--server"})).isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"--api-key"})).isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"--server", "--api-key", "k"}))
                .isTrue();
        assertThat(ClientModes.isClientInvocation(new String[] {"--nks.data-dir=/data", "--server"}))
                .isTrue();
    }
}
