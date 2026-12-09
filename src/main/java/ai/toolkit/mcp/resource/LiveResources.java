package ai.toolkit.mcp.resource;

import ai.toolkit.mcp.actuator.ActuatorClientProperties;
import ai.toolkit.mcp.analysis.MetricReader;
import ai.toolkit.mcp.tool.RemoteActuatorSupport;
import com.fasterxml.jackson.databind.JsonNode;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.server.McpServerFeatures.SyncResourceSpecification;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * Live read-only MCP resources exposing concise Actuator snapshots:
 * {@code spring://health/summary}, {@code spring://jvm/memory},
 * {@code spring://hikari/pool}. All payloads are secret-scrubbed by
 * {@link ai.toolkit.mcp.actuator.ActuatorClient} before being returned.
 */
@Configuration
public class LiveResources {

    private final RemoteActuatorSupport remote;
    private final ActuatorClientProperties props;

    public LiveResources(RemoteActuatorSupport remote, ActuatorClientProperties props) {
        this.remote = remote;
        this.props = props;
    }

    @Bean
    public List<SyncResourceSpecification> springActuatorResourceSpecs() {
        return List.of(
                resource("spring://health/summary", "Spring Boot health summary",
                        "Compact health status + non-UP components from /actuator/health",
                        this::healthSummary),
                resource("spring://jvm/memory", "JVM memory & GC snapshot",
                        "Heap used/max and GC pause metrics from /actuator/metrics",
                        this::jvmMemory),
                resource("spring://hikari/pool", "HikariCP pool snapshot",
                        "Active/idle/pending/max connections and acquire timings",
                        this::hikariPool)
        );
    }

    private SyncResourceSpecification resource(String uri, String name, String description,
                                               BiFunction<McpSyncServerExchange, McpSchema.ReadResourceRequest, String> reader) {
        McpSchema.Resource resource = McpSchema.Resource.builder()
                .uri(uri)
                .name(name)
                .description(description)
                .mimeType("text/plain")
                .build();
        BiFunction<McpSyncServerExchange, McpSchema.ReadResourceRequest, McpSchema.ReadResourceResult> handler =
                (exchange, request) -> new McpSchema.ReadResourceResult(List.of(
                        new McpSchema.TextResourceContents(uri, "text/plain", reader.apply(exchange, request))));
        return new SyncResourceSpecification(resource, handler);
    }

    // ------------------------------------------------------------------

    private String healthSummary(McpSyncServerExchange exchange, McpSchema.ReadResourceRequest request) {
        String base = baseFor(request);
        Optional<JsonNode> health = remote.get(base, "/health");
        if (health.isEmpty()) {
            return "Health endpoint not available at " + base + "/health";
        }
        JsonNode h = health.get();
        StringBuilder sb = new StringBuilder();
        sb.append("status: ").append(h.path("status").asText("UNKNOWN")).append('\n');
        JsonNode components = h.get("components");
        if (components != null && components.isObject()) {
            components.fields().forEachRemaining(e -> {
                String st = e.getValue().path("status").asText("");
                sb.append("  ").append(e.getKey()).append(": ").append(st).append('\n');
            });
        }
        return sb.toString();
    }

    private String jvmMemory(McpSyncServerExchange exchange, McpSchema.ReadResourceRequest request) {
        String base = baseFor(request);
        StringBuilder sb = new StringBuilder("JVM memory (bytes):\n");
        appendMetric(sb, base, "jvm.memory.used", "area", "heap", "heap.used");
        appendMetric(sb, base, "jvm.memory.max", "area", "heap", "heap.max");
        appendMetric(sb, base, "jvm.memory.used", "area", "nonheap", "nonheap.used");
        remote.get(base, "/metrics/jvm.gc.pause").ifPresent(m -> {
            sb.append("gc.pause.count: ").append(MetricReader.value(m, "COUNT").orElse(-1.0)).append('\n');
            sb.append("gc.pause.totalTime.ms: ").append(MetricReader.value(m, "TOTAL_TIME").orElse(-1.0)).append('\n');
            sb.append("gc.pause.max.ms: ").append(MetricReader.value(m, "MAX").orElse(-1.0)).append('\n');
        });
        return sb.toString();
    }

    private String hikariPool(McpSyncServerExchange exchange, McpSchema.ReadResourceRequest request) {
        String base = baseFor(request);
        StringBuilder sb = new StringBuilder("HikariCP pool:\n");
        for (String m : List.of("active", "idle", "pending", "max", "min")) {
            remote.metric(base, "hikaricp.connections." + m, null, null)
                    .flatMap(mm -> MetricReader.gauge(mm))
                    .ifPresent(v -> sb.append("  ").append(m).append(": ").append(v.longValue()).append('\n'));
        }
        remote.get(base, "/metrics/hikaricp.connections.acquire").ifPresent(m -> {
            sb.append("  acquire.count: ").append(MetricReader.value(m, "COUNT").orElse(-1.0)).append('\n');
            sb.append("  acquire.max.ms: ").append(MetricReader.value(m, "MAX").orElse(-1.0)).append('\n');
        });
        return sb.toString();
    }

    private void appendMetric(StringBuilder sb, String base, String name, String tagKey, String tagValue, String label) {
        remote.metric(base, name, tagKey, tagValue)
                .flatMap(m -> MetricReader.gauge(m))
                .ifPresent(v -> sb.append("  ").append(label).append(": ").append(v.longValue()).append('\n'));
    }

    /** Resource URIs may carry ?target= override for ad-hoc instances. */
    private String baseFor(McpSchema.ReadResourceRequest request) {
        String uri = request != null && request.uri() != null ? request.uri().toString() : "";
        int q = uri.indexOf("target=");
        if (q >= 0) {
            String v = uri.substring(q + "target=".length());
            int amp = v.indexOf('&');
            if (amp >= 0) v = v.substring(0, amp);
            try {
                return java.net.URLDecoder.decode(v, java.nio.charset.StandardCharsets.UTF_8);
            } catch (Exception e) {
                return v;
            }
        }
        return props.getBaseUrl();
    }
}
