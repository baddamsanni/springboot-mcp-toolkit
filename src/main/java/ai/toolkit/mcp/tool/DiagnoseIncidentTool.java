package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.actuator.ActuatorFetchException;
import ai.toolkit.mcp.analysis.MetricReader;
import ai.toolkit.mcp.analysis.ThreadDumpJsonAnalyzer;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Flagship one-shot incident analyzer. Correlates health, JVM heap/GC,
 * HikariCP pool pressure, HTTP error metrics, and thread state into a ranked
 * root-cause summary — instead of dumping raw multi-MB Actuator JSON.
 */
@Component
public class DiagnoseIncidentTool {

    private final RemoteActuatorSupport remote;

    public DiagnoseIncidentTool(RemoteActuatorSupport remote) {
        this.remote = remote;
    }

    @Tool(name = "diagnose_incident",
            description = "One-shot incident triage for a remote Spring Boot app. Correlates /actuator/health, JVM heap & GC metrics, HikariCP pool pressure, HTTP 5xx/latency metrics, and thread deadlocks/blocked threads into a ranked root-cause summary. Optional param actuatorUrl overrides the configured target.")
    public IncidentReport diagnoseIncident(String actuatorUrl) {
        long start = System.nanoTime();
        String base = remote.resolveBase(actuatorUrl);
        IncidentReport report = new IncidentReport();
        report.target = base;
        report.analyzedAt = java.time.Instant.now().toString();
        report.findings = new ArrayList<>();
        report.missingEndpoints = new ArrayList<>();
        report.metrics = new LinkedHashMap<>();

        // ---- Health (lenient: /health returns 503 WITH a JSON body when DOWN;
        //      a hung health check — e.g. pool-exhausted db indicator — is itself
        //      a critical signal, so transport failures become a finding, not an abort)
        Optional<JsonNode> health;
        boolean healthUnreachable = false;
        try {
            health = remote.client().getJsonLenient(base, "/health");
        } catch (ActuatorFetchException e) {
            health = Optional.empty();
            healthUnreachable = true;
            report.healthStatus = "UNREACHABLE";
            add(report, "CRITICAL", "health",
                    "Health endpoint did not respond (" + e.getMessage() + ")",
                    "A hanging /actuator/health usually means a health indicator is blocked — "
                            + "commonly an exhausted DB pool or deadlock. Check diagnose_db_pool and analyze_thread_dump.");
        }
        if (health.isPresent()) {
            JsonNode h = health.get();
            report.healthStatus = h.path("status").asText("UNKNOWN");
            JsonNode components = h.get("components");
            if (components != null && components.isObject()) {
                components.fields().forEachRemaining(e -> {
                    String st = e.getValue().path("status").asText("");
                    if (!"UP".equalsIgnoreCase(st) && !st.isBlank()) {
                        report.downComponents.add(e.getKey() + "=" + st);
                    }
                });
            }
        } else if (!healthUnreachable) {
            report.missingEndpoints.add("health");
            report.healthStatus = "UNREACHABLE";
        }

        // ---- JVM memory / GC ----------------------------------------------
        Optional<JsonNode> heapUsed = remote.metric(base, "jvm.memory.used", "area", "heap");
        Optional<JsonNode> heapMax = remote.metric(base, "jvm.memory.max", "area", "heap");
        Double heapUsedBytes = heapUsed.flatMap(m -> MetricReader.gauge(m)).orElse(null);
        Double heapMaxBytes = heapMax.flatMap(m -> MetricReader.gauge(m)).orElse(null);
        if (heapUsedBytes != null) {
            report.metrics.put("heapUsedMb", heapUsedBytes / (1024 * 1024));
        }
        if (heapMaxBytes != null) {
            report.metrics.put("heapMaxMb", heapMaxBytes / (1024 * 1024));
        }
        double heapPct = (heapUsedBytes != null && heapMaxBytes != null && heapMaxBytes > 0)
                ? heapUsedBytes / heapMaxBytes * 100.0 : -1;
        if (heapPct >= 0) {
            report.metrics.put("heapUsedPct", Math.round(heapPct * 10) / 10.0);
        }

        Optional<JsonNode> gcPause = remote.get(base, "/metrics/jvm.gc.pause");
        if (gcPause.isPresent()) {
            JsonNode m = gcPause.get();
            report.metrics.put("gcPauseCount", MetricReader.value(m, "COUNT").orElse(null));
            report.metrics.put("gcPauseTotalMs", MetricReader.value(m, "TOTAL_TIME").orElse(null));
            Double gcMax = MetricReader.value(m, "MAX").orElse(null);
            report.metrics.put("gcPauseMaxMs", gcMax);
        } else {
            report.missingEndpoints.add("metrics/jvm.gc.pause");
        }

        // ---- HikariCP -------------------------------------------------------
        Map<String, Double> hikari = new LinkedHashMap<>();
        for (String m : List.of("active", "idle", "pending", "max", "timeout")) {
            remote.metric(base, "hikaricp.connections." + m, null, null)
                    .flatMap(mm -> MetricReader.gauge(mm))
                    .ifPresent(v -> hikari.put(m, v));
        }
        remote.get(base, "/metrics/hikaricp.connections.acquire")
                .ifPresent(m -> {
                    MetricReader.value(m, "COUNT").ifPresent(v -> hikari.put("acquireCount", v));
                    MetricReader.value(m, "TOTAL_TIME").ifPresent(v -> hikari.put("acquireTotalMs", v));
                    MetricReader.value(m, "MAX").ifPresent(v -> hikari.put("acquireMaxMs", v));
                });
        remote.get(base, "/metrics/hikaricp.connections.usage")
                .flatMap(m -> MetricReader.value(m, "MEAN"))
                .ifPresent(v -> hikari.put("usageMean", v));
        report.metrics.put("hikari", hikari);

        // ---- HTTP server requests -------------------------------------------
        // status tag holds real codes (200, 500, ...), not "5xx" patterns —
        // enumerate 5xx codes from availableTags and sum their counts.
        Map<String, Double> http = new LinkedHashMap<>();
        Optional<JsonNode> reqMetric = remote.get(base, "/metrics/http.server.requests");
        if (reqMetric.isPresent()) {
            JsonNode m = reqMetric.get();
            MetricReader.value(m, "COUNT").ifPresent(v -> http.put("requestsTotal", v));
            MetricReader.value(m, "MAX").ifPresent(v -> http.put("maxLatencyMs", v));
            double err5xx = 0;
            double maxLat5xx = -1;
            List<String> statusValues = MetricReader.tagValues(m, "status");
            int probed = 0;
            for (String code : statusValues) {
                if (!code.startsWith("5") || probed >= 6) continue;
                probed++;
                remote.metric(base, "http.server.requests", "status", code)
                        .ifPresent(sm -> {
                            MetricReader.value(sm, "COUNT").ifPresent(v -> http.merge("requests5xx", v, Double::sum));
                            MetricReader.value(sm, "MAX").ifPresent(v -> {
                                double cur = http.getOrDefault("maxLatencyMs5xx", -1.0);
                                http.put("maxLatencyMs5xx", Math.max(cur, v));
                            });
                        });
            }
            http.put("requests5xx", http.getOrDefault("requests5xx", 0.0));
        } else {
            report.missingEndpoints.add("metrics/http.server.requests");
        }
        report.metrics.put("http", http);

        // ---- Threads ---------------------------------------------------------
        int deadlocked = 0;
        int blocked = 0;
        int waiting = 0;
        Optional<JsonNode> threaddump = remote.get(base, "/threaddump");
        if (threaddump.isPresent()) {
            ThreadDumpJsonAnalyzer.Report td = new ThreadDumpJsonAnalyzer()
                    .analyze(threaddump.get(), new ThreadDumpJsonAnalyzer.Options());
            deadlocked = td.deadlocks.size();
            blocked = (int) td.stateCounts.getOrDefault("BLOCKED", 0);
            waiting = (int) td.stateCounts.getOrDefault("WAITING", 0)
                    + (int) td.stateCounts.getOrDefault("TIMED_WAITING", 0);
            report.totalThreads = td.totalThreads;
            if (!td.deadlocks.isEmpty()) {
                report.topDeadlock = td.deadlocks.get(0).description;
            }
            report.detectedAppPackage = td.detectedAppPackage;
        } else {
            report.missingEndpoints.add("threaddump");
        }
        report.metrics.put("threads", Map.of(
                "total", report.totalThreads,
                "blocked", blocked,
                "waiting", waiting,
                "deadlocked", deadlocked));

        // ---- Endpoint availability -------------------------------------------
        probeEndpointPresence(base, report);

        // ---- Compose findings --------------------------------------------------
        composeFindings(report, heapPct, hikari, http, deadlocked, blocked);

        // ---- Summary ------------------------------------------------------------
        if (report.findings.isEmpty()) {
            report.summary = "No anomalies detected — service appears healthy.";
        } else {
            Finding top = report.findings.get(0);
            report.summary = top.severity + ": " + top.summary
                    + (report.findings.size() > 1 ? " (+" + (report.findings.size() - 1) + " more)" : "");
        }
        report.elapsedMs = (System.nanoTime() - start) / 1_000_000;
        return report;
    }

    private void probeEndpointPresence(String base, IncidentReport report) {
        for (String ep : List.of("env", "beans", "conditions", "startup", "metrics")) {
            try {
                if (remote.client().getJsonIfPresent(base, "/" + ep).isEmpty()) {
                    report.missingEndpoints.add(ep);
                }
            } catch (ActuatorFetchException e) {
                if (e.isNotFound()) {
                    report.missingEndpoints.add(ep);
                }
                // auth/transport errors already surfaced via earlier calls
            }
        }
    }

    private void composeFindings(IncidentReport r, double heapPct, Map<String, Double> hikari,
                                 Map<String, Double> http, int deadlocked, int blocked) {
        // Health — skip the generic finding when a specific one was already added
        boolean healthFindingExists = r.findings.stream().anyMatch(f -> "health".equals(f.category));
        if (!"UP".equalsIgnoreCase(r.healthStatus) && !healthFindingExists) {
            add(r, "CRITICAL", "health", "Service reports status " + r.healthStatus
                    + (r.downComponents.isEmpty() ? "" : " — down components: " + String.join(", ", r.downComponents)),
                    "Investigate failing health components first; they often reveal the root cause.");
        }

        // Deadlocks
        if (deadlocked > 0) {
            add(r, "CRITICAL", "deadlock",
                    deadlocked + " deadlock cycle(s) detected"
                            + (r.topDeadlock != null ? ": " + r.topDeadlock : ""),
                    "Capture a fresh threaddump and inspect lock ordering; likely a synchronized/lock-ordering bug.");
        }

        // Heap
        if (heapPct >= 95) {
            add(r, "CRITICAL", "memory", String.format("Heap at %.1f%% of max — imminent OOM", heapPct),
                    "Take a heap dump and look for retained collections; check for memory leak.");
        } else if (heapPct >= 85) {
            add(r, "HIGH", "memory", String.format("Heap at %.1f%% of max — under pressure", heapPct),
                    "Monitor GC frequency; consider whether a leak or undersized heap is the cause.");
        }

        // GC
        Object gcMaxObj = r.metrics.get("gcPauseMaxMs");
        if (gcMaxObj instanceof Double gcMax && gcMax > 5000) {
            add(r, "HIGH", "gc", String.format("Max GC pause %.0fms — stop-the-world stall", gcMax),
                    "Check heap sizing and allocation rate; long pauses correlate with latency spikes.");
        }

        // HikariCP
        double pending = hikari.getOrDefault("pending", 0.0);
        double active = hikari.getOrDefault("active", 0.0);
        double max = hikari.getOrDefault("max", 0.0);
        if (pending > 0) {
            add(r, "CRITICAL", "db-pool",
                    String.format("HikariCP pool exhausted: %d pending, %d/%d active",
                            (int) pending, (int) active, (int) max),
                    "Threads are starving for connections — check for leaks, long transactions, or undersized pool.");
        } else if (max > 0 && active / max > 0.9) {
            add(r, "HIGH", "db-pool",
                    String.format("HikariCP near saturation: %d/%d active", (int) active, (int) max),
                    "Pool is close to exhaustion; expect pending threads under load.");
        }
        double acquireMax = hikari.getOrDefault("acquireMaxMs", 0.0);
        if (acquireMax > 1000) {
            add(r, "MEDIUM", "db-pool", String.format("Slow connection acquisition: max %.0fms", acquireMax),
                    "Connection acquisition latency is high — pool sizing or DB responsiveness issue.");
        }

        // HTTP errors
        double err5xx = http.getOrDefault("requests5xx", 0.0);
        double totalReq = http.getOrDefault("requestsTotal", 0.0);
        if (err5xx > 0) {
            double rate = totalReq > 0 ? err5xx / totalReq * 100 : 0;
            String sev = err5xx > 50 || rate > 5 ? "HIGH" : "MEDIUM";
            add(r, sev, "http", String.format("%.0f HTTP 5xx responses (%.1f%% of %d requests)",
                            err5xx, rate, (int) totalReq),
                    "Check application logs for the exception behind 5xx; correlate with slow endpoints.");
        }

        // Blocked threads
        if (blocked > 15) {
            add(r, "MEDIUM", "threads", blocked + " threads in BLOCKED state",
                    "High blocked-thread count suggests lock contention — inspect analyze_thread_dump for lock chains.");
        }

        // Missing endpoints (informational)
        if (!r.missingEndpoints.isEmpty()) {
            add(r, "INFO", "coverage", "Actuator endpoints not exposed: " + String.join(", ", r.missingEndpoints),
                    "Expose additional endpoints (management.endpoints.web.exposure.include) for deeper diagnosis.");
        }
    }

    private void add(IncidentReport r, String severity, String category, String summary, String recommendation) {
        Finding f = new Finding();
        f.severity = severity;
        f.category = category;
        f.summary = summary;
        f.recommendation = recommendation;
        r.findings.add(f);
    }

    public static class IncidentReport {
        public String target;
        public String analyzedAt;
        public String healthStatus;
        public List<String> downComponents = new ArrayList<>();
        public Map<String, Object> metrics = new LinkedHashMap<>();
        public int totalThreads;
        public String topDeadlock;
        public String detectedAppPackage;
        public List<String> missingEndpoints = new ArrayList<>();
        public List<Finding> findings = new ArrayList<>();
        public String summary;
        public long elapsedMs;
    }

    public static class Finding {
        public String severity;
        public String category;
        public String summary;
        public String recommendation;
    }
}
