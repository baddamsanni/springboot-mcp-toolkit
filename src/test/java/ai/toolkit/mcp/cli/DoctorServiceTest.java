package ai.toolkit.mcp.cli;

import ai.toolkit.mcp.actuator.ActuatorClient;
import ai.toolkit.mcp.actuator.ActuatorClientProperties;
import ai.toolkit.mcp.actuator.SecretScrubber;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;

class DoctorServiceTest {

    private HttpServer server;
    private final Map<String, Integer> routes = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/actuator", exchange -> {
            String path = exchange.getRequestURI().getPath();
            int code;
            byte[] body;
            if (path.endsWith("/health")) {
                code = 200;
                body = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
            } else if (path.endsWith("/metrics") || path.endsWith("/env") || path.endsWith("/beans")) {
                code = 200;
                body = "{}".getBytes(StandardCharsets.UTF_8);
            } else {
                code = 404;
                body = "{}".getBytes(StandardCharsets.UTF_8);
            }
            exchange.sendResponseHeaders(code, body.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(body); }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private DoctorService doctor() {
        ActuatorClientProperties props = new ActuatorClientProperties();
        props.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/actuator");
        props.setConnectTimeout(java.time.Duration.ofSeconds(2));
        props.setReadTimeout(java.time.Duration.ofSeconds(2));
        ActuatorClient client = new ActuatorClient(props, new SecretScrubber(), new ObjectMapper());
        return new DoctorService(client, props);
    }

    @Test
    void reachableTargetReportsEndpoints() {
        DoctorService.DoctorReport r = doctor().run();
        assertThat(r.reachable).isTrue();
        assertThat(r.authOk).isTrue();
        assertThat(r.healthStatus).isEqualTo("UP");
        assertThat(r.exposed).contains("health", "metrics", "env", "beans");
        assertThat(r.missing).contains("threaddump", "startup");
        assertThat(r.endpoints).isNotEmpty();
    }

    @Test
    void unreachableTargetReturnsExitCode2() {
        ActuatorClientProperties props = new ActuatorClientProperties();
        props.setBaseUrl("http://127.0.0.1:1/actuator"); // nothing listening
        props.setConnectTimeout(java.time.Duration.ofMillis(500));
        props.setReadTimeout(java.time.Duration.ofMillis(500));
        ActuatorClient client = new ActuatorClient(props, new SecretScrubber(), new ObjectMapper());
        DoctorService.DoctorReport r = new DoctorService(client, props).run();
        assertThat(r.reachable).isFalse();
        assertThat(r.exitCode).isEqualTo(2);
    }
}
