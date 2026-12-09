package ai.toolkit.mcp.actuator;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves the toolkit's HTTP layer is hard read-only: every non-GET request is
 * rejected before it can reach the network, and a real GET round-trips.
 */
class ReadOnlyHttpClientTest {

    private HttpServer server;
    private ActuatorClient client;
    private final AtomicInteger requestsReceived = new AtomicInteger();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/actuator", exchange -> {
            requestsReceived.incrementAndGet();
            byte[] body = "{\"status\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(body);
            }
        });
        server.start();

        ActuatorClientProperties props = new ActuatorClientProperties();
        props.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/actuator");
        props.setConnectTimeout(java.time.Duration.ofSeconds(2));
        props.setReadTimeout(java.time.Duration.ofSeconds(2));
        client = new ActuatorClient(props, new SecretScrubber(), new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void getRequestReachesServer() {
        var node = client.getJson("/health");
        assertThat(node.path("status").asText()).isEqualTo("UP");
        assertThat(requestsReceived.get()).isEqualTo(1);
    }

    @Test
    void postIsRejectedBeforeNetwork() {
        HttpRequest post = HttpRequest.newBuilder()
                .uri(java.net.URI.create(props().getBaseUrl() + "/loggers"))
                .POST(HttpRequest.BodyPublishers.ofString("{\"levels\":{}}"))
                .build();
        assertThatThrownBy(() -> client.send(post))
                .isInstanceOf(ReadOnlyViolationException.class)
                .hasMessageContaining("Read-only violation");
        assertThat(requestsReceived.get()).isZero();
    }

    @Test
    void putPatchDeleteAreRejected() {
        for (var method : new String[]{"PUT", "PATCH", "DELETE"}) {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(java.net.URI.create(props().getBaseUrl() + "/shutdown"))
                    .method(method, HttpRequest.BodyPublishers.noBody())
                    .build();
            assertThatThrownBy(() -> client.send(req))
                    .isInstanceOf(ReadOnlyViolationException.class);
        }
        assertThat(requestsReceived.get()).isZero();
    }

    @Test
    void guardRejectsNonGetDirectly() {
        HttpRequest delete = HttpRequest.newBuilder()
                .uri(java.net.URI.create("http://localhost/actuator/env"))
                .DELETE()
                .build();
        assertThatThrownBy(() -> ReadOnlyHttpGuard.requireReadOnly(delete))
                .isInstanceOf(ReadOnlyViolationException.class);
        ReadOnlyHttpGuard.requireReadOnly(HttpRequest.newBuilder()
                .uri(java.net.URI.create("http://localhost/actuator/health")).GET().build());
    }

    @Test
    void publicApiExposesNoMutationMethods() {
        // Compile-time guarantee: ActuatorClient has no post/put/delete methods.
        var methods = java.util.Arrays.stream(ActuatorClient.class.getDeclaredMethods())
                .map(java.lang.reflect.Method::getName).toList();
        assertThat(methods).noneMatch(m -> m.equalsIgnoreCase("post")
                || m.equalsIgnoreCase("put") || m.equalsIgnoreCase("delete")
                || m.equalsIgnoreCase("patch"));
    }

    private ActuatorClientProperties props() {
        return client.getProperties();
    }
}
