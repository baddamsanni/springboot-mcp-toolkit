package ai.toolkit.mcp.actuator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class ActuatorClientAuthTest {

    private HttpServer server;
    private final AtomicReference<String> lastAuth = new AtomicReference<>();
    private final AtomicReference<String> lastCustom = new AtomicReference<>();

    private ActuatorClient client(ActuatorClientProperties props) {
        return new ActuatorClient(props, new SecretScrubber(), new ObjectMapper());
    }

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/actuator", exchange -> {
            lastAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            lastCustom.set(exchange.getRequestHeaders().getFirst("X-Gateway-Token"));
            byte[] body = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private ActuatorClientProperties props() {
        ActuatorClientProperties p = new ActuatorClientProperties();
        p.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/actuator");
        p.setConnectTimeout(java.time.Duration.ofSeconds(2));
        p.setReadTimeout(java.time.Duration.ofSeconds(2));
        return p;
    }

    @Test
    void bearerTokenSentAsAuthorizationHeader() {
        ActuatorClientProperties p = props();
        p.setBearerToken("my-jwt-token");
        client(p).getJson("/health");
        assertThat(lastAuth.get()).isEqualTo("Bearer my-jwt-token");
    }

    @Test
    void basicAuthSentWhenUsernameSet() {
        ActuatorClientProperties p = props();
        p.setUsername("admin");
        p.setPassword("s3cret");
        client(p).getJson("/health");
        String expected = "Basic " + Base64.getEncoder()
                .encodeToString("admin:s3cret".getBytes(StandardCharsets.UTF_8));
        assertThat(lastAuth.get()).isEqualTo(expected);
    }

    @Test
    void bearerTakesPrecedenceOverBasic() {
        ActuatorClientProperties p = props();
        p.setBearerToken("tok");
        p.setUsername("u");
        p.setPassword("p");
        client(p).getJson("/health");
        assertThat(lastAuth.get()).isEqualTo("Bearer tok");
    }

    @Test
    void customHeadersAreSent() {
        ActuatorClientProperties p = props();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("X-Gateway-Token", "gw-secret");
        headers.put("X-Tenant", "blue");
        p.setHeaders(headers);
        client(p).getJson("/health");
        assertThat(lastCustom.get()).isEqualTo("gw-secret");
    }

    @Test
    void responsesAreScrubbedBeforeReturning() throws Exception {
        server.removeContext("/actuator");
        server.createContext("/actuator", exchange -> {
            byte[] body = "{\"password\":\"leak-me\",\"jwt\":\"eyJhbGciOiJ9.abc.def\",\"safe\":\"ok\"}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) { os.write(body); }
        });
        ActuatorClientProperties p = props();
        var node = client(p).getJson("/env");
        assertThat(node.get("password").asText()).isEqualTo("[REDACTED]");
        assertThat(node.get("jwt").asText()).isEqualTo("[REDACTED]");
        assertThat(node.get("safe").asText()).isEqualTo("ok");
    }
}
