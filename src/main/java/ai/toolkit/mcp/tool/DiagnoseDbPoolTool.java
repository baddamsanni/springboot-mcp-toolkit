package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.analysis.MetricReader;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Inspects HikariCP metrics from a remote Actuator endpoint: active/idle/
 * pending/max connections plus acquire &amp; usage timings. Flags pool
 * exhaustion and suspected connection leaks.
 */
@Component
public class DiagnoseDbPoolTool {

    private static final int MAX_POOLS = 5;

    private final RemoteActuatorSupport remote;

    public DiagnoseDbPoolTool(RemoteActuatorSupport remote) {
        this.remote = remote;
    }

    @Tool(name = "diagnose_db_pool",
            description = "Diagnoses the remote app's HikariCP connection pool via /actuator/metrics: active/idle/pending/max connections, acquire latency and usage ratio. Flags pool exhaustion, saturation, slow acquisition and suspected connection leaks. Optional param actuatorUrl overrides the configured target.")
    public DbPoolReport diagnoseDbPool(String actuatorUrl) {
        String base = remote.resolveBase(actuatorUrl);
        DbPoolReport report = new DbPoolReport();
        report.target = base;
        report.analyzedAt = java.time.Instant.now().toString();
        report.pools = new ArrayList<>();
        report.findings = new ArrayList<>();

        // Discover pool names from the active metric's availableTags
        List<String> poolNames = new ArrayList<>();
        Optional<JsonNode> activeMetric = remote.get(base, "/metrics/hikaricp.connections.active");
        if (activeMetric.isPresent()) {
            poolNames.addAll(MetricReader.tagValues(activeMetric.get(), "pool"));
        }

        if (poolNames.isEmpty()) {
            // Single unnamed pool — use untagged metric values
            PoolStats stats = fetchPoolStats(base, null);
            if (stats.isEmpty()) {
                report.notes = "No HikariCP metrics found — either the app does not use HikariCP "
                        + "or /actuator/metrics is not exposed.";
                return report;
            }
            report.pools.add(stats);
        } else {
            for (String pool : poolNames.stream().limit(MAX_POOLS).toList()) {
                report.pools.add(fetchPoolStats(base, pool));
            }
            if (poolNames.size() > MAX_POOLS) {
                report.notes = "Showing first " + MAX_POOLS + " of " + poolNames.size() + " pools";
            }
        }

        for (PoolStats p : report.pools) {
            composePoolFindings(p, report);
        }
        if (report.findings.isEmpty()) {
            report.summary = "Connection pool healthy — no exhaustion or leak signals.";
        } else {
            report.summary = report.findings.get(0).summary
                    + (report.findings.size() > 1 ? " (+" + (report.findings.size() - 1) + " more)" : "");
        }
        return report;
    }

    private PoolStats fetchPoolStats(String base, String pool) {
        PoolStats p = new PoolStats();
        p.pool = pool == null ? "default" : pool;

        p.active = gauge(base, "hikaricp.connections.active", pool);
        p.idle = gauge(base, "hikaricp.connections.idle", pool);
        p.pending = gauge(base, "hikaricp.connections.pending", pool);
        p.max = gauge(base, "hikaricp.connections.max", pool);
        p.min = gauge(base, "hikaricp.connections.min", pool);
        p.timeoutTotal = counter(base, "hikaricp.connections.timeout", pool, "COUNT");

        p.acquireCount = counter(base, "hikaricp.connections.acquire", pool, "COUNT");
        Double acquireTotal = counter(base, "hikaricp.connections.acquire", pool, "TOTAL_TIME");
        p.acquireAvgMs = (acquireTotal != null && p.acquireCount != null && p.acquireCount > 0)
                ? acquireTotal / p.acquireCount : null;
        p.acquireMaxMs = counter(base, "hikaricp.connections.acquire", pool, "MAX");
        p.usageMean = mean(base, "hikaricp.connections.usage", pool);

        return p;
    }

    private Double gauge(String base, String metric, String pool) {
        return metricOpt(base, metric, pool).flatMap(m -> MetricReader.gauge(m)).orElse(null);
    }

    private Double counter(String base, String metric, String pool, String stat) {
        return metricOpt(base, metric, pool).flatMap(m -> MetricReader.value(m, stat)).orElse(null);
    }

    private Double mean(String base, String metric, String pool) {
        return metricOpt(base, metric, pool).flatMap(m -> MetricReader.value(m, "MEAN")).orElse(null);
    }

    private Optional<JsonNode> metricOpt(String base, String name, String pool) {
        return remote.metric(base, name, pool != null ? "pool" : null, pool);
    }

    private void composePoolFindings(PoolStats p, DbPoolReport report) {
        String prefix = "[" + p.pool + "] ";
        double pending = nz(p.pending);
        double active = nz(p.active);
        double max = nz(p.max);

        if (pending > 0) {
            add(report, "CRITICAL", "pool-exhausted",
                    prefix + String.format("Pool exhausted: %d threads waiting for a connection "
                                    + "(%d/%d active)", (int) pending, (int) active, (int) max),
                    "Immediate: find what holds connections — long transactions, unclosed "
                            + "connections, or undersized maximumPoolSize.");
        } else if (max > 0 && active / max >= 0.9) {
            add(report, "HIGH", "pool-saturated",
                    prefix + String.format("Pool near saturation: %d/%d connections active",
                            (int) active, (int) max),
                    "Pool is one spike away from exhaustion; check peak load vs pool sizing.");
        }

        if (p.acquireMaxMs != null && p.acquireMaxMs > 1000) {
            add(report, "HIGH", "slow-acquire",
                    prefix + String.format("Connection acquisition peaked at %.0fms", p.acquireMaxMs),
                    "Slow handshakes suggest DB/network latency or pool contention.");
        } else if (p.acquireAvgMs != null && p.acquireAvgMs > 250) {
            add(report, "MEDIUM", "slow-acquire",
                    prefix + String.format("Average connection acquisition %.0fms", p.acquireAvgMs),
                    "Elevated acquisition latency — review pool sizing and DB responsiveness.");
        }

        // Leak heuristic: usage high AND timeouts occurring AND pending threads
        double timeouts = nz(p.timeoutTotal);
        double usage = nz(p.usageMean);
        if (pending > 0 && timeouts > 0) {
            add(report, "CRITICAL", "possible-leak",
                    prefix + String.format("Pending threads + %d acquisition timeouts — "
                                    + "suspected connection leak (connections not returned)", (int) timeouts),
                    "Check for unclosed Connection/EntityManager usage; enable "
                            + "leakDetectionThreshold on HikariCP.");
        } else if (usage > 0.95 && max > 0 && active >= max * 0.95) {
            add(report, "MEDIUM", "high-utilization",
                    prefix + String.format("Pool utilization %.0f%% sustained", usage * 100),
                    "Connections are held nearly continuously — investigate long-held "
                            + "connections or undersized pool.");
        }
    }

    private void add(DbPoolReport r, String severity, String rule, String summary, String recommendation) {
        Finding f = new Finding();
        f.severity = severity;
        f.rule = rule;
        f.summary = summary;
        f.recommendation = recommendation;
        r.findings.add(f);
    }

    private double nz(Double v) {
        return v == null ? 0 : v;
    }

    public static class DbPoolReport {
        public String target;
        public String analyzedAt;
        public List<PoolStats> pools = new ArrayList<>();
        public List<Finding> findings = new ArrayList<>();
        public String notes;
        public String summary;
    }

    public static class PoolStats {
        public String pool;
        public Double active;
        public Double idle;
        public Double pending;
        public Double max;
        public Double min;
        public Double timeoutTotal;
        public Double acquireCount;
        public Double acquireTotalMs;
        public Double acquireAvgMs;
        public Double acquireMaxMs;
        public Double usageMean;

        public boolean isEmpty() {
            return active == null && idle == null && pending == null && max == null;
        }
    }

    public static class Finding {
        public String severity;
        public String rule;
        public String summary;
        public String recommendation;
    }
}
