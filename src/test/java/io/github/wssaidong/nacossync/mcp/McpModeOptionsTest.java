package io.github.wssaidong.nacossync.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.wssaidong.nacossync.mcp.McpMode.Options;
import org.junit.jupiter.api.Test;

class McpModeOptionsTest {

    @Test
    void defaultsToLocalhostAndEnvApiKey() {
        Options options = Options.parse(new String[] {"--mcp"}, "env-key");

        assertThat(options.server()).isEqualTo("http://localhost:8080");
        assertThat(options.apiKey()).isEqualTo("env-key");
    }

    @Test
    void flagOverridesEnv() {
        Options options = Options.parse(
                new String[] {"--mcp", "--server", "http://nks:8080/", "--api-key", "flag-key"}, "env-key");

        assertThat(options.server()).isEqualTo("http://nks:8080");
        assertThat(options.apiKey()).isEqualTo("flag-key");
    }

    @Test
    void equalsFormIsAccepted() {
        Options options = Options.parse(new String[] {"--server=http://nks:9000", "--api-key=k1"}, null);

        assertThat(options.server()).isEqualTo("http://nks:9000");
        assertThat(options.apiKey()).isEqualTo("k1");
    }

    @Test
    void missingValueIsRejected() {
        assertThatThrownBy(() -> Options.parse(new String[] {"--mcp", "--server"}, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--server");
    }

    @Test
    void unknownOptionIsRejected() {
        assertThatThrownBy(() -> Options.parse(new String[] {"--mcp", "--data-dir", "/tmp"}, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("--data-dir");
    }

    @Test
    void emptyEnvFallsBackToBlankKey() {
        assertThat(Options.parse(new String[] {"--mcp"}, "").apiKey()).isEmpty();
    }
}
