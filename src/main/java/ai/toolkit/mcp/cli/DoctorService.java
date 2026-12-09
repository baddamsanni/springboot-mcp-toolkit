package ai.toolkit.mcp.cli;

import ai.toolkit.mcp.actuator.ActuatorClient;
import ai.toolkit.mcp.actuator.ActuatorClientProperties;
import ai.toolkit.mcp.actuator.ActuatorFetchException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code --doctor}: verifies the configured Actuator target is reachable,
 * authenticated, and reports latency plus which endpoints are exposed.
 */
@Component
public class DoctorService {

    private static final List<String> PROBED_ENDPOINTS = List.of(
            "health", "info", "metrics", "threaddump", "env", "beans",
            "conditions", "startup", "loggers", "heapdump", "caches",
            "mappings", "configprops", "scheduledtasks", "flyway", "liquibase");

    private final ActuatorClient client;
    private final ActuatorClientProperties props;

    public DoctorService(ActuatorClient client, ActuatorClientProperties props) {
        this.client = client;
        this.props = props;
    }

    public record EndpointStatus(String path, int statusCode, long latencyMs, String verdict) {
    }

    public static final class DoctorReport {
        public String target;
        public boolean reachable;
        public boolean authOk;
        public String authHint;
        public long healthLatencyMs = -1;
        public String healthStatus;
        public List<EndpointStatus> endpoints = new ArrayList<>();
        public List<String> missing = new ArrayList<>();
        public List<String> exposed = new ArrayList<>();
        public List<String> problems = new ArrayList<>();
        public int exitCode;
    }

    private static String url(String base, String path) {
        String b = base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        return b + (path.startsWith("/") ? path : "/" + path);
    }

    public DoctorReport run() {
        DoctorReport r = new DoctorReport();
        String base = props.getBaseUrl();
        r.target = base;

        // ---- 1. Reachability + latency -------------------------------------
        long t0 = System.nanoTime();
        HttpResponse<String> healthResp;
        try {
            healthResp = client.getRaw(url(base, "/health"));
        } catch (ActuatorFetchException e) {
            r.reachable = false;
            r.problems.add("UNREACHABLE: " + e.getMessage());
            r.exitCode = 2;
            return r;
        } catch (Exception e) {
            r.reachable = false;
            r.problems.add("UNREACHABLE: " + e.getMessage());
            r.exitCode = 2;
            return r;
        }
        r.healthLatencyMs = (System.nanoTime() - t0) / 1_000_000;
        r.reachable = true;
        int status = healthResp.statusCode();
        r.authOk = status != HttpStatus.UNAUTHORIZED.value() && status != HttpStatus.FORBIDDEN.value();
        r.authHint = switch (status) {
            case 401 -> "Authentication required — set --actuator-token (Bearer) or "
                    + "--actuator-username/--actuator-password (Basic).";
            case 403 -> "Authenticated but forbidden — check gateway/firewall rules or token scopes.";
            default -> null;
        };
        if (!r.authOk) {
            r.problems.add("AUTH " + status + ": " + r.authHint);
        }
        if (status >= 200 && status < 300) {
            r.healthStatus = extractStatus(healthResp.body());
        } else {
            r.problems.add("Health endpoint returned HTTP " + status);
        }

        // ---- 2. Endpoint inventory ------------------------------------------
        for (String ep : PROBED_ENDPOINTS) {
            String epUrl = url(base, "/" + ep);
            long start = System.nanoTime();
            try {
                HttpResponse<String> resp = client.getRaw(epUrl);
                long ms = (System.nanoTime() - start) / 1_000_000;
                int code = resp.statusCode();
                String verdict = code >= 200 && code < 300 ? "enabled"
                        : code == HttpStatus.NOT_FOUND.value() ? "missing (404)"
                        : "error " + code;
                r.endpoints.add(new EndpointStatus("/" + ep, code, ms, verdict));
                if (code >= 200 && code < 300) {
                    r.exposed.add(ep);
                } else if (code == HttpStatus.NOT_FOUND.value()) {
                    r.missing.add(ep);
                } else {
                    r.problems.add("/" + ep + " returned HTTP " + code);
                }
            } catch (Exception e) {
                r.endpoints.add(new EndpointStatus("/" + ep, -1, -1, "unreachable"));
                r.problems.add("/" + ep + " unreachable: " + e.getMessage());
            }
        }

        // Core endpoints expected for full diagnostics
        for (String required : List.of("health", "metrics", "threaddump", "env")) {
            if (!r.exposed.contains(required)) {
                r.problems.add("Core diagnostic endpoint /" + required + " is not exposed");
            }
        }

        r.exitCode = r.problems.isEmpty() ? 0 : (r.reachable ? 1 : 2);
        return r;
    }

    private String extractStatus(String body) {
        if (body == null) return null;
        int i = body.indexOf("\"status\"");
        if (i < 0) return null;
        int colon = body.indexOf(':', i);
        int q1 = body.indexOf('"', colon + 1);
        int q2 = body.indexOf('"', q1 + 1);
        return q1 >= 0 && q2 > q1 ? body.substring(q1 + 1, q2) : null;
    }

    public static String render(DoctorReport r) {
        StringBuilder sb = new StringBuilder();
        sb.append("springboot-mcp-toolkit --doctor\n");
        sb.append("================================\n");
        sb.append("Target:      ").append(r.target).append('\n');
        if (!r.reachable) {
            sb.append("Reachable:   NO\n");
            r.problems.forEach(p -> sb.append("  ! ").append(p).append('\n'));
            return sb.toString();
        }
        sb.append("Reachable:   YES (").append(r.healthLatencyMs).append("ms)\n");
        sb.append("Auth:        ").append(r.authOk ? "OK" : "FAILED").append('\n');
        if (r.healthStatus != null) {
            sb.append("Health:      ").append(r.healthStatus).append('\n');
        }
        sb.append('\n');
        sb.append("Endpoints:\n");
        for (EndpointStatus e : r.endpoints) {
            sb.append(String.format("  %-18s %-10s %8s ms  %s%n",
                    e.path(), e.statusCode() > 0 ? String.valueOf(e.statusCode()) : "-",
                    e.latencyMs() >= 0 ? String.valueOf(e.latencyMs()) : "-",
                    e.verdict()));
        }
        if (!r.problems.isEmpty()) {
            sb.append('\n');
            sb.append("Problems:\n");
            r.problems.forEach(p -> sb.append("  ! ").append(p).append('\n'));
        } else {
            sb.append('\n');
            sb.append("All core diagnostic endpoints exposed. Ready to serve MCP tools.\n");
        }
        return sb.toString();
    }
}
