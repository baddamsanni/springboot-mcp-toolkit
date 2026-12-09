package ai.toolkit.mcp.cli;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ToolkitCliTest {

    @Test
    void defaultsToStdioTransport() {
        ToolkitCli.CliOptions opts = ToolkitCli.parse(new String[]{});
        assertThat(opts.transport).isEqualTo(ToolkitCli.Transport.STDIO);
        assertThat(opts.doctor).isFalse();

        Map<String, Object> p = ToolkitCli.transportProperties(opts);
        assertThat(p).containsEntry("spring.main.web-application-type", "none");
        assertThat(p).containsEntry("spring.ai.mcp.server.stdio", "true");
        assertThat(p).containsEntry("logging.config", "classpath:logback-stdio.xml");
    }

    @Test
    void httpTransportKeepsWebServer() {
        ToolkitCli.CliOptions opts = ToolkitCli.parse(new String[]{"--transport=http"});
        assertThat(opts.transport).isEqualTo(ToolkitCli.Transport.HTTP);
        Map<String, Object> p = ToolkitCli.transportProperties(opts);
        assertThat(p).containsEntry("spring.ai.mcp.server.stdio", "false");
        assertThat(p).doesNotContainKey("spring.main.web-application-type");
    }

    @Test
    void parsesAllFriendlyFlags() {
        ToolkitCli.CliOptions opts = ToolkitCli.parse(new String[]{
                "--transport=http", "--port=8090", "--doctor",
                "--actuator-url=http://pod:8080/actuator",
                "--actuator-token=tok123",
                "--actuator-username=u", "--actuator-password=p",
                "--actuator-headers=X-Api-Key:abc,X-Tenant:blue",
                "--actuator-connect-timeout=3s", "--actuator-read-timeout=30s",
                "--app-package=com.acme", "--audit-file=/tmp/audit.log",
                "--spring.main.lazy=true"});

        assertThat(opts.transport).isEqualTo(ToolkitCli.Transport.HTTP);
        assertThat(opts.doctor).isTrue();
        assertThat(opts.properties)
                .containsEntry("server.port", "8090")
                .containsEntry("toolkit.doctor", "true")
                .containsEntry("toolkit.actuator.base-url", "http://pod:8080/actuator")
                .containsEntry("toolkit.actuator.bearer-token", "tok123")
                .containsEntry("toolkit.actuator.username", "u")
                .containsEntry("toolkit.actuator.password", "p")
                .containsEntry("toolkit.actuator.headers.X-Api-Key", "abc")
                .containsEntry("toolkit.actuator.headers.X-Tenant", "blue")
                .containsEntry("toolkit.actuator.connect-timeout", "3s")
                .containsEntry("toolkit.actuator.read-timeout", "30s")
                .containsEntry("toolkit.actuator.app-package", "com.acme")
                .containsEntry("toolkit.audit.file", "/tmp/audit.log");
        // Unknown args are left alone (parsed by Spring Boot itself)
        assertThat(opts.properties).doesNotContainKey("spring.main.lazy");
    }
}
