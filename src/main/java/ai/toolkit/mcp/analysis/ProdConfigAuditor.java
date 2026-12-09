package ai.toolkit.mcp.analysis;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure rule engine that flags common Spring Boot production footguns from a
 * flattened {@code /actuator/env} property map (values already secret-scrubbed).
 *
 * Every rule emits a {@link Finding} with severity, the offending property,
 * its (scrubbed) value, and a remediation hint. Keeping this class free of
 * HTTP/JSON concerns makes it trivially unit-testable.
 */
public class ProdConfigAuditor {

    public static final String CRITICAL = "CRITICAL";
    public static final String HIGH = "HIGH";
    public static final String MEDIUM = "MEDIUM";
    public static final String LOW = "LOW";
    public static final String INFO = "INFO";

    public static final class Finding {
        public String severity;
        public String rule;
        public String property;
        public String value;
        public String message;
        public String recommendation;

        public Finding(String severity, String rule, String property, String value,
                       String message, String recommendation) {
            this.severity = severity;
            this.rule = rule;
            this.property = property;
            this.value = value;
            this.message = message;
            this.recommendation = recommendation;
        }
    }

    /**
     * Audits the flattened env properties.
     *
     * @param properties key → scrubbed value (any source precedence already applied)
     * @return findings ordered CRITICAL → INFO
     */
    public List<Finding> audit(Map<String, String> properties) {
        List<Finding> findings = new ArrayList<>();
        if (properties == null || properties.isEmpty()) {
            findings.add(new Finding(INFO, "env-unavailable", null, null,
                    "No environment properties could be read (endpoint missing or empty).",
                    "Expose /actuator/env to enable configuration auditing."));
            return findings;
        }

        // --- Schema management -------------------------------------------------
        String ddlAuto = get(properties, "spring.jpa.hibernate.ddl-auto");
        if (ddlAuto != null) {
            String v = ddlAuto.toLowerCase(Locale.ROOT);
            if (v.equals("create") || v.equals("create-drop") || v.equals("update")) {
                findings.add(new Finding(CRITICAL, "ddl-auto-dangerous",
                        "spring.jpa.hibernate.ddl-auto", ddlAuto,
                        "Hibernate ddl-auto is '" + ddlAuto + "' — Hibernate may drop or mutate "
                                + "production schema on startup.",
                        "Set spring.jpa.hibernate.ddl-auto=validate (or none) in production."));
            }
        }

        if (truthy(get(properties, "spring.jpa.show-sql"))) {
            findings.add(new Finding(HIGH, "jpa-show-sql",
                    "spring.jpa.show-sql", get(properties, "spring.jpa.show-sql"),
                    "JPA show-sql is enabled — every SQL statement is logged, leaking data "
                            + "and tanking throughput.",
                    "Set spring.jpa.show-sql=false in production."));
        }

        // --- Actuator exposure -------------------------------------------------
        String exposure = get(properties, "management.endpoints.web.exposure.include");
        if (exposure != null && (exposure.contains("*") || exposure.contains("env") || exposure.contains("heapdump"))) {
            findings.add(new Finding(HIGH, "actuator-overexposed",
                    "management.endpoints.web.exposure.include", exposure,
                    "Actuator exposure includes sensitive endpoints (env/heapdump/all). "
                            + "/env alone can leak credentials.",
                    "Restrict to health,info,metrics and protect with auth."));
        }
        if ("always".equalsIgnoreCase(get(properties, "management.endpoint.env.show-values"))) {
            findings.add(new Finding(MEDIUM, "env-values-always",
                    "management.endpoint.env.show-values", "ALWAYS",
                    "/actuator/env returns raw property values (not sanitized).",
                    "Use WHEN_AUTHORIZED or NEVER, and rely on key-level masking."));
        }

        // --- DevTools ------------------------------------------------------------
        boolean devtools = properties.keySet().stream().anyMatch(k -> k.startsWith("spring.devtools."))
                || truthy(get(properties, "spring.devtools.restart.enabled"))
                || truthy(get(properties, "spring.devtools.livereload.enabled"));
        if (devtools) {
            findings.add(new Finding(HIGH, "devtools-active",
                    "spring.devtools.*", "present",
                    "Spring Boot DevTools is active in a running environment — it disables "
                            + "caches and enables restart classloaders.",
                    "Ensure spring-boot-devtools is not on the production classpath."));
        }

        // --- Profiles ------------------------------------------------------------
        String profiles = get(properties, "spring.profiles.active");
        if (profiles == null || profiles.isBlank()) {
            findings.add(new Finding(MEDIUM, "no-active-profile",
                    "spring.profiles.active", null,
                    "No active Spring profile — the app runs with defaults, so prod-specific "
                            + "config (logging, timeouts, security) is likely not applied.",
                    "Launch with -Dspring.profiles.active=prod (or SPRING_PROFILES_ACTIVE)."));
        }

        // --- Caching -------------------------------------------------------------
        String cacheType = get(properties, "spring.cache.type");
        if (cacheType != null && cacheType.equalsIgnoreCase("simple")) {
            findings.add(new Finding(MEDIUM, "unbounded-cache",
                    "spring.cache.type", cacheType,
                    "Simple cache type has no size or TTL bounds — risk of unbounded "
                            + "memory growth.",
                    "Use Caffeine with maximumSize and expireAfterWrite."));
        }
        if (cacheType != null && cacheType.equalsIgnoreCase("caffeine")
                && get(properties, "spring.cache.caffeine.spec") == null) {
            findings.add(new Finding(LOW, "cache-spec-default",
                    "spring.cache.caffeine.spec", null,
                    "Caffeine cache with no explicit spec — relies on library defaults "
                            + "which may not bound size.",
                    "Set spring.cache.caffeine.spec with maximumSize and expireAfterWrite."));
        }
        String caffeineSpec = get(properties, "spring.cache.caffeine.spec");
        if (caffeineSpec != null && !caffeineSpec.toLowerCase(Locale.ROOT).contains("maximumsize")) {
            findings.add(new Finding(LOW, "cache-spec-unbounded",
                    "spring.cache.caffeine.spec", caffeineSpec,
                    "Caffeine spec does not set maximumSize — the cache can grow without bound.",
                    "Add maximumSize=N (and expireAfterWrite) to the cache spec."));
        }

        // --- Logging / error leakage ---------------------------------------------
        String rootLevel = get(properties, "logging.level.root");
        if (rootLevel != null && (rootLevel.equalsIgnoreCase("DEBUG") || rootLevel.equalsIgnoreCase("TRACE"))) {
            findings.add(new Finding(MEDIUM, "root-log-level",
                    "logging.level.root", rootLevel,
                    "Root log level is " + rootLevel + " — extremely noisy and can leak sensitive data.",
                    "Use INFO or WARN in production."));
        }
        String stacktrace = get(properties, "server.error.include-stacktrace");
        if ("always".equalsIgnoreCase(stacktrace) || "on_param".equalsIgnoreCase(stacktrace)) {
            findings.add(new Finding(LOW, "stacktrace-exposure",
                    "server.error.include-stacktrace", stacktrace,
                    "Error responses may include stack traces.",
                    "Set server.error.include-stacktrace=never in production."));
        }
        if (truthy(get(properties, "debug")) || truthy(get(properties, "spring.debug"))) {
            findings.add(new Finding(LOW, "debug-enabled",
                    "debug", "true",
                    "Spring debug mode is enabled.",
                    "Disable debug in production."));
        }

        // Sort by severity
        findings.sort((a, b) -> Integer.compare(severityRank(a.severity), severityRank(b.severity)));
        return findings;
    }

    private int severityRank(String s) {
        return switch (s) {
            case CRITICAL -> 0;
            case HIGH -> 1;
            case MEDIUM -> 2;
            case LOW -> 3;
            default -> 4;
        };
    }

    private String get(Map<String, String> props, String key) {
        for (Map.Entry<String, String> e : props.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private boolean truthy(String v) {
        return v != null && (v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("on") || v.equalsIgnoreCase("yes"));
    }
}
