package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.analysis.ProdConfigAuditor;
import ai.toolkit.mcp.actuator.SecretScrubber;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Scans the remote app's {@code /actuator/env} (and best-effort
 * {@code /actuator/conditions}) for common production footguns:
 * dangerous ddl-auto, show-sql, overexposed Actuator, DevTools, missing
 * profiles, unbounded caches, noisy logging.
 */
@Component
public class AuditProdConfigTool {

    private final RemoteActuatorSupport remote;
    private final ProdConfigAuditor auditor = new ProdConfigAuditor();
    private final SecretScrubber scrubber = new SecretScrubber();

    public AuditProdConfigTool(RemoteActuatorSupport remote) {
        this.remote = remote;
    }

    @Tool(name = "audit_prod_config",
            description = "Audits a remote Spring Boot app's /actuator/env and /actuator/conditions for production footguns: dangerous JPA ddl-auto, show-sql, overexposed Actuator endpoints, DevTools, missing active profile, unbounded caches, debug logging. Returns ranked findings with remediation. Optional param actuatorUrl overrides the configured target.")
    public ProdConfigReport auditProdConfig(String actuatorUrl) {
        String base = remote.resolveBase(actuatorUrl);
        ProdConfigReport report = new ProdConfigReport();
        report.target = base;
        report.analyzedAt = java.time.Instant.now().toString();
        report.findings = new ArrayList<>();
        report.notes = new ArrayList<>();

        // ---- /env ----------------------------------------------------------
        Optional<JsonNode> env = remote.get(base, "/env");
        Map<String, String> flattened = new LinkedHashMap<>();
        if (env.isPresent()) {
            flattenEnv(env.get(), flattened);
        } else {
            report.notes.add("/actuator/env not exposed or unreachable — configuration audit limited");
        }
        report.propertyCount = flattened.size();
        report.activeProfile = flattened.get("spring.profiles.active");

        List<ProdConfigAuditor.Finding> findings = auditor.audit(flattened);
        for (ProdConfigAuditor.Finding f : findings) {
            Finding out = new Finding();
            out.severity = f.severity;
            out.rule = f.rule;
            out.property = f.property;
            out.value = scrubber.scrubText(f.value);
            out.message = f.message;
            out.recommendation = f.recommendation;
            report.findings.add(out);
        }

        // ---- /conditions (best-effort DevTools detection) --------------------
        remote.get(base, "/conditions").ifPresent(conditions -> {
            String devtools = detectDevToolsCondition(conditions);
            if (devtools != null) {
                Finding f = new Finding();
                f.severity = "HIGH";
                f.rule = "devtools-condition";
                f.property = "spring.devtools.*";
                f.message = "DevTools auto-configuration positively matched in /actuator/conditions: "
                        + devtools;
                f.recommendation = "Remove spring-boot-devtools from the production classpath.";
                report.findings.add(f);
            }
        });

        // Re-sort after conditions pass (HIGH may have been appended last)
        report.findings.sort((a, b) -> Integer.compare(severityRank(a.severity), severityRank(b.severity)));

        long critical = report.findings.stream().filter(f -> "CRITICAL".equals(f.severity)).count();
        long high = report.findings.stream().filter(f -> "HIGH".equals(f.severity)).count();
        if (report.findings.isEmpty()) {
            report.summary = "No production footguns detected.";
        } else {
            report.summary = critical + " critical, " + high + " high findings across "
                    + report.propertyCount + " properties.";
        }
        return report;
    }

    /**
     * Flattens Boot's {@code propertySources[].properties} map into
     * key → value. First source wins (Boot lists higher-precedence sources
     * first in practice; duplicates across sources are rare).
     */
    private void flattenEnv(JsonNode env, Map<String, String> out) {
        JsonNode sources = env.get("propertySources");
        if (sources == null || !sources.isArray()) return;
        for (JsonNode source : sources) {
            JsonNode props = source.get("properties");
            if (props == null || !props.isObject()) continue;
            props.fields().forEachRemaining(e -> {
                JsonNode v = e.getValue();
                String value = v.isObject() ? v.path("value").asText("") : v.asText("");
                // ActuatorClient already secret-scrubbed values; keep a defensive pass
                out.putIfAbsent(e.getKey(), scrubber.scrubText(value));
            });
        }
    }

    private String detectDevToolsCondition(JsonNode conditions) {
        // Walk contexts → positiveMatches → condition.class / message looking for devtools/restart
        JsonNode contexts = conditions.get("contexts");
        if (contexts == null) return null;
        StringBuilder found = new StringBuilder();
        contexts.fields().forEachRemaining(ctx -> {
            JsonNode positives = ctx.getValue().get("positiveMatches");
            if (positives == null || !positives.isArray()) return;
            for (JsonNode match : positives) {
                String text = match.toString().toLowerCase(java.util.Locale.ROOT);
                if (text.contains("devtools") || text.contains("restartclassloader")
                        || text.contains("restart.classloader")) {
                    if (found.length() > 0) found.append("; ");
                    found.append(match.path("condition").path("class").asText("devtools"));
                }
            }
        });
        return found.length() == 0 ? null : found.toString();
    }

    private int severityRank(String s) {
        return switch (s == null ? "" : s) {
            case "CRITICAL" -> 0;
            case "HIGH" -> 1;
            case "MEDIUM" -> 2;
            case "LOW" -> 3;
            default -> 4;
        };
    }

    public static class ProdConfigReport {
        public String target;
        public String analyzedAt;
        public int propertyCount;
        public String activeProfile;
        public List<Finding> findings = new ArrayList<>();
        public List<String> notes = new ArrayList<>();
        public String summary;
    }

    public static class Finding {
        public String severity;
        public String rule;
        public String property;
        public String value;
        public String message;
        public String recommendation;
    }
}
