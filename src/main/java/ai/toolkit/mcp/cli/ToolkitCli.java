package ai.toolkit.mcp.cli;

import java.util.HashMap;
import java.util.Map;

/**
 * Translates friendly CLI flags and environment variables into Spring Boot
 * default properties. Anything unrecognized is left untouched so standard
 * {@code --spring.*} / {@code --server.*} args keep working.
 *
 * Supported flags:
 * <pre>
 *   --transport=stdio|http        MCP transport (default: stdio)
 *   --port=8090                   server.port (http transport)
 *   --doctor                      run Actuator diagnostics and exit
 *   --actuator-url=URL            target Actuator base URL
 *   --actuator-token=TOKEN        Bearer token
 *   --actuator-username=U         Basic auth user
 *   --actuator-password=P         Basic auth password
 *   --actuator-headers="K:V,K2:V2"  custom headers (gateways/mTLS proxies)
 *   --actuator-connect-timeout=5s
 *   --actuator-read-timeout=15s
 *   --app-package=com.example.app
 *   --audit-file=PATH             audit log file (stderr always)
 * </pre>
 */
public final class ToolkitCli {

    public enum Transport { STDIO, HTTP }

    public static final class CliOptions {
        public Transport transport = Transport.STDIO;
        public boolean doctor = false;
        public final Map<String, Object> properties = new HashMap<>();

        public Map<String, Object> toProperties() {
            return properties;
        }
    }

    private ToolkitCli() {
    }

    public static CliOptions parse(String[] args) {
        CliOptions opts = new CliOptions();
        if (args == null) {
            return opts;
        }
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || !arg.startsWith("--")) continue;
            int eq = arg.indexOf('=');
            String key = (eq >= 0 ? arg.substring(2, eq) : arg.substring(2)).trim();
            String value = eq >= 0 ? arg.substring(eq + 1).trim() : "";
            // Support "--flag value" in addition to "--flag=value" for value-taking options
            if (eq < 0 && takesValue(key) && i + 1 < args.length && !args[i + 1].startsWith("--")) {
                value = args[++i].trim();
            }
            switch (key) {
                case "transport" -> {
                    if ("http".equalsIgnoreCase(value) || "streamable".equalsIgnoreCase(value)) {
                        opts.transport = Transport.HTTP;
                    } else {
                        opts.transport = Transport.STDIO;
                    }
                    opts.properties.put("toolkit.transport", value);
                }
                case "port" -> opts.properties.put("server.port", value);
                case "doctor" -> {
                    opts.doctor = true;
                    opts.properties.put("toolkit.doctor", "true");
                }
                case "actuator-url" -> opts.properties.put("toolkit.actuator.base-url", value);
                case "actuator-token" -> opts.properties.put("toolkit.actuator.bearer-token", value);
                case "actuator-username" -> opts.properties.put("toolkit.actuator.username", value);
                case "actuator-password" -> opts.properties.put("toolkit.actuator.password", value);
                case "actuator-headers" -> applyHeaders(opts, value);
                case "actuator-connect-timeout" -> opts.properties.put("toolkit.actuator.connect-timeout", value);
                case "actuator-read-timeout" -> opts.properties.put("toolkit.actuator.read-timeout", value);
                case "app-package" -> opts.properties.put("toolkit.actuator.app-package", value);
                case "audit-file" -> opts.properties.put("toolkit.audit.file", value);
                default -> { /* leave for Spring Boot arg parsing */ }
            }
        }
        applyEnvironmentFallbacks(opts);
        return opts;
    }

    private static boolean takesValue(String key) {
        return switch (key) {
            case "transport", "port", "actuator-url", "actuator-token", "actuator-username",
                 "actuator-password", "actuator-headers", "actuator-connect-timeout",
                 "actuator-read-timeout", "app-package", "audit-file" -> true;
            default -> false;
        };
    }

    /** Friendly env vars — only applied when the property isn't already set. */
    private static void applyEnvironmentFallbacks(CliOptions opts) {
        env(opts, "MCP_TRANSPORT", "toolkit.transport");
        env(opts, "MCP_PORT", "server.port");
        env(opts, "ACTUATOR_URL", "toolkit.actuator.base-url");
        env(opts, "ACTUATOR_TOKEN", "toolkit.actuator.bearer-token");
        env(opts, "ACTUATOR_USERNAME", "toolkit.actuator.username");
        env(opts, "ACTUATOR_PASSWORD", "toolkit.actuator.password");
        env(opts, "ACTUATOR_HEADERS", "toolkit.actuator.headers");
        env(opts, "ACTUATOR_CONNECT_TIMEOUT", "toolkit.actuator.connect-timeout");
        env(opts, "ACTUATOR_READ_TIMEOUT", "toolkit.actuator.read-timeout");
        env(opts, "APP_PACKAGE", "toolkit.actuator.app-package");
        env(opts, "TOOLKIT_AUDIT_FILE", "toolkit.audit.file");
        if ("true".equalsIgnoreCase(System.getenv("DOCTOR"))) {
            opts.doctor = true;
            opts.properties.putIfAbsent("toolkit.doctor", "true");
        }
    }

    private static void env(CliOptions opts, String envName, String property) {
        String v = System.getenv(envName);
        if (v != null && !v.isBlank() && !opts.properties.containsKey(property)) {
            if ("toolkit.actuator.headers".equals(property)) {
                applyHeaders(opts, v);
            } else {
                opts.properties.put(property, v);
            }
        }
    }

    /** Parses "Key:Value,Key2:Value2" into toolkit.actuator.headers.<key> entries. */
    private static void applyHeaders(CliOptions opts, String headersValue) {
        if (headersValue == null || headersValue.isBlank()) return;
        for (String pair : headersValue.split(",")) {
            int colon = pair.indexOf(':');
            if (colon <= 0) continue;
            String k = pair.substring(0, colon).trim();
            String v = pair.substring(colon + 1).trim();
            if (!k.isEmpty() && !v.isEmpty()) {
                // Map keys containing '.' would break binding; keep them verbatim —
                // relaxed binding treats [key] bracket syntax, but dotted keys are
                // acceptable for typical header names like X-Api-Key.
                opts.properties.put("toolkit.actuator.headers." + k, v);
            }
        }
    }

    /** Properties that switch the app into the selected transport mode. */
    public static Map<String, Object> transportProperties(ToolkitCli.CliOptions opts) {
        Map<String, Object> p = new HashMap<>();
        if (opts.transport == Transport.STDIO) {
            p.put("spring.main.web-application-type", "none");
            p.put("spring.ai.mcp.server.stdio", "true");
            p.put("spring.main.banner-mode", "off");
            p.put("spring.main.log-startup-info", "false");
            p.put("logging.config", "classpath:logback-stdio.xml");
        } else {
            p.put("spring.ai.mcp.server.stdio", "false");
            p.put("toolkit.transport", "http");
        }
        return p;
    }
}
