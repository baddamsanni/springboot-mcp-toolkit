package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.analysis.InstanceDiffer;
import ai.toolkit.mcp.analysis.MetricReader;
import ai.toolkit.mcp.analysis.ThreadDumpJsonAnalyzer;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Compares two remote Actuator instances (e.g. healthy pod vs degraded pod,
 * staging vs prod): health, key JVM/HikariCP/HTTP metrics, env properties
 * (secret-scrubbed) and thread-state distribution.
 */
@Component
public class CompareInstancesTool {

    private final RemoteActuatorSupport remote;

    public CompareInstancesTool(RemoteActuatorSupport remote) {
        this.remote = remote;
    }

    @Tool(name = "compare_instances",
            description = "Compares two Spring Boot Actuator instances side-by-side. Provide two base URLs (e.g. http://pod-a:8080/actuator and http://pod-b:8080/actuator). Returns structured diffs of health status, JVM/HikariCP/HTTP metrics, environment properties (secret-scrubbed) and thread states.")
    public InstanceDiffReport compareInstances(String actuatorUrlA, String actuatorUrlB) {
        if (actuatorUrlA == null || actuatorUrlA.isBlank() || actuatorUrlB == null || actuatorUrlB.isBlank()) {
            throw new IllegalArgumentException("compare_instances requires two non-blank Actuator base URLs");
        }
        InstanceDiffer.Snapshot a = capture(actuatorUrlA.trim(), "A:" + actuatorUrlA.trim());
        InstanceDiffer.Snapshot b = capture(actuatorUrlB.trim(), "B:" + actuatorUrlB.trim());

        InstanceDiffer.Report diff = new InstanceDiffer().diff(a, b);
        InstanceDiffReport report = new InstanceDiffReport();
        report.urlA = actuatorUrlA.trim();
        report.urlB = actuatorUrlB.trim();
        report.analyzedAt = java.time.Instant.now().toString();
        report.healthDiffers = diff.healthDiffers;
        report.healthA = diff.healthA;
        report.healthB = diff.healthB;
        for (InstanceDiffer.MetricDelta md : diff.metricDeltas) {
            MetricRow row = new MetricRow();
            row.name = md.name;
            row.a = md.a;
            row.b = md.b;
            row.delta = md.delta;
            row.deltaPct = md.deltaPct;
            report.metricDeltas.add(row);
        }
        report.envAdded = toEnvRows(diff.envAdded);
        report.envRemoved = toEnvRows(diff.envRemoved);
        report.envChanged = toEnvRows(diff.envChanged);
        report.threadStateDiffs = new LinkedHashMap<>(diff.threadStateDiffs);
        report.notes = diff.notes;
        return report;
    }

    private InstanceDiffer.Snapshot capture(String base, String label) {
        InstanceDiffer.Snapshot s = new InstanceDiffer.Snapshot();
        s.label = label;

        // Health
        remote.get(base, "/health").ifPresent(h -> {
            s.healthStatus = h.path("status").asText("UNKNOWN");
            JsonNode components = h.get("components");
            if (components != null && components.isObject()) {
                components.fields().forEachRemaining(e ->
                        s.healthComponents.put(e.getKey(), e.getValue().path("status").asText("")));
            }
        });

        // Metrics of interest
        putMetric(s, base, "jvm.memory.used", "area", "heap", "heapUsedBytes");
        putMetric(s, base, "jvm.memory.max", "area", "heap", "heapMaxBytes");
        putMetric(s, base, "jvm.gc.pause", null, null, "gcPauseTotalMs", "TOTAL_TIME");
        putMetric(s, base, "jvm.threads.live", null, null, "threadsLive");
        putMetric(s, base, "hikaricp.connections.active", null, null, "hikariActive");
        putMetric(s, base, "hikaricp.connections.pending", null, null, "hikariPending");
        putMetric(s, base, "hikaricp.connections.max", null, null, "hikariMax");
        putMetric(s, base, "http.server.requests", null, null, "httpRequestsTotal", "COUNT");
        putMetric(s, base, "http.server.requests", null, null, "httpMaxLatencyMs", "MAX");
        s.metrics.put("http5xx", count5xx(base));
        putMetric(s, base, "process.cpu.usage", null, null, "cpuUsage", "VALUE");

        // Env (scrubbed by client) — flatten propertySources
        remote.get(base, "/env").ifPresent(env -> flattenEnv(env, s.env));

        // Thread states
        remote.get(base, "/threaddump").ifPresent(td -> {
            ThreadDumpJsonAnalyzer.Report r = new ThreadDumpJsonAnalyzer()
                    .analyze(td, new ThreadDumpJsonAnalyzer.Options());
            s.totalThreads = r.totalThreads;
            s.threadStates.putAll(r.stateCounts);
        });

        return s;
    }

    private void putMetric(InstanceDiffer.Snapshot s, String base, String name,
                           String tagKey, String tagValue, String outName) {
        putMetric(s, base, name, tagKey, tagValue, outName, "VALUE");
    }

    private void putMetric(InstanceDiffer.Snapshot s, String base, String name,
                           String tagKey, String tagValue, String outName, String statistic) {
        remote.metric(base, name, tagKey, tagValue)
                .flatMap(m -> MetricReader.value(m, statistic))
                .ifPresent(v -> s.metrics.put(outName, v));
    }

    /** Sums http.server.requests COUNT across real 5xx status codes (tag values are codes, not patterns). */
    private double count5xx(String base) {
        double total = 0;
        Optional<JsonNode> metric = remote.get(base, "/metrics/http.server.requests");
        if (metric.isEmpty()) return 0;
        int probed = 0;
        for (String code : MetricReader.tagValues(metric.get(), "status")) {
            if (!code.startsWith("5") || probed >= 6) continue;
            probed++;
            total += remote.metric(base, "http.server.requests", "status", code)
                    .flatMap(m -> MetricReader.value(m, "COUNT"))
                    .orElse(0.0);
        }
        return total;
    }

    private void flattenEnv(JsonNode env, Map<String, String> out) {
        JsonNode sources = env.get("propertySources");
        if (sources == null || !sources.isArray()) return;
        sources.forEach(source -> {
            JsonNode props = source.get("properties");
            if (props != null && props.isObject()) {
                props.fields().forEachRemaining(e -> {
                    JsonNode v = e.getValue();
                    String value = v.isObject() ? v.path("value").asText("") : v.asText("");
                    out.putIfAbsent(e.getKey(), value);
                });
            }
        });
    }

    private List<EnvRow> toEnvRows(java.util.List<InstanceDiffer.EnvDiff> diffs) {
        List<EnvRow> rows = new java.util.ArrayList<>();
        for (InstanceDiffer.EnvDiff d : diffs) {
            EnvRow row = new EnvRow();
            row.key = d.key;
            row.valueA = d.valueA;
            row.valueB = d.valueB;
            rows.add(row);
        }
        return rows;
    }

    public static class InstanceDiffReport {
        public String urlA;
        public String urlB;
        public String analyzedAt;
        public boolean healthDiffers;
        public Map<String, String> healthA = new LinkedHashMap<>();
        public Map<String, String> healthB = new LinkedHashMap<>();
        public List<MetricRow> metricDeltas = new java.util.ArrayList<>();
        public List<EnvRow> envAdded = new java.util.ArrayList<>();
        public List<EnvRow> envRemoved = new java.util.ArrayList<>();
        public List<EnvRow> envChanged = new java.util.ArrayList<>();
        public Map<String, Integer> threadStateDiffs = new LinkedHashMap<>();
        public java.util.List<String> notes = new java.util.ArrayList<>();
    }

    public static class MetricRow {
        public String name;
        public Double a;
        public Double b;
        public Double delta;
        public Double deltaPct;
    }

    public static class EnvRow {
        public String key;
        public String valueA;
        public String valueB;
    }
}
