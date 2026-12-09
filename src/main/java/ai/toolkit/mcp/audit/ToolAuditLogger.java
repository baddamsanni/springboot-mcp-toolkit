package ai.toolkit.mcp.audit;

import ai.toolkit.mcp.actuator.ActuatorClientProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * SRE audit trail: emits one JSON line per {@link Tool} invocation on the
 * dedicated {@code ai.toolkit.mcp.audit} logger:
 *
 * <pre>{"timestamp":"...","toolName":"...","targetUrl":"...","durationMs":12,"status":"SUCCESS"}</pre>
 *
 * The logger is routed to stderr (and optionally a file via
 * {@code toolkit.audit.file}) by the Logback configuration. Audit failures
 * never affect the tool response.
 */
@Aspect
@Component
public class ToolAuditLogger {

    public static final String AUDIT_LOGGER_NAME = "ai.toolkit.mcp.audit";

    /**
     * Tools that operate against the configured remote Actuator target even
     * when no URL is passed explicitly.
     */
    private static final Set<String> REMOTE_TARGET_TOOLS = Set.of(
            "diagnose_incident", "diagnose_db_pool", "audit_prod_config",
            "analyze_startup_and_beans", "analyze_thread_dump");

    private static final Logger auditLog = LoggerFactory.getLogger(AUDIT_LOGGER_NAME);

    private final ObjectMapper objectMapper;
    private final ActuatorClientProperties actuatorProps;

    public ToolAuditLogger(ObjectMapper objectMapper, ActuatorClientProperties actuatorProps) {
        this.objectMapper = objectMapper;
        this.actuatorProps = actuatorProps;
    }

    @Around("@annotation(org.springframework.ai.tool.annotation.Tool)")
    public Object audit(ProceedingJoinPoint joinPoint) throws Throwable {
        long startNanos = System.nanoTime();
        String toolName = resolveToolName(joinPoint);
        String targetUrl = resolveTargetUrl(joinPoint, toolName);
        try {
            Object result = joinPoint.proceed();
            emit(toolName, targetUrl, elapsedMs(startNanos), "SUCCESS");
            return result;
        } catch (Throwable t) {
            emit(toolName, targetUrl, elapsedMs(startNanos), "ERROR");
            throw t;
        }
    }

    private String resolveToolName(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        Tool tool = method.getAnnotation(Tool.class);
        if (tool == null) {
            try {
                Method target = joinPoint.getTarget().getClass()
                        .getMethod(method.getName(), method.getParameterTypes());
                tool = target.getAnnotation(Tool.class);
            } catch (NoSuchMethodException ignored) {
                // fall through
            }
        }
        if (tool != null && tool.name() != null && !tool.name().isBlank()) {
            return tool.name();
        }
        return method.getName();
    }

    private String resolveTargetUrl(ProceedingJoinPoint joinPoint, String toolName) {
        // URLs passed explicitly as tool arguments (e.g. compare_instances, analyze_thread_dump)
        List<String> urls = new ArrayList<>();
        for (Object arg : joinPoint.getArgs()) {
            if (arg instanceof String s && s.startsWith("http")) {
                urls.add(s);
            }
        }
        if (!urls.isEmpty()) {
            return String.join(",", urls);
        }
        if (REMOTE_TARGET_TOOLS.contains(toolName) && actuatorProps.getBaseUrl() != null
                && !actuatorProps.getBaseUrl().isBlank()) {
            return actuatorProps.getBaseUrl();
        }
        return "local";
    }

    private long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }

    private void emit(String toolName, String targetUrl, long durationMs, String status) {
        try {
            auditLog.info("{}", objectMapper.writeValueAsString(new AuditRecord(
                    Instant.now().toString(), toolName, targetUrl, durationMs, status)));
        } catch (Exception e) {
            // Never let audit logging break a tool invocation
            auditLog.warn("failed to serialize audit record", e);
        }
    }

    /** JSON-serializable audit record (public fields for Jackson). */
    public static class AuditRecord {
        public String timestamp;
        public String toolName;
        public String targetUrl;
        public long durationMs;
        public String status;

        public AuditRecord() {
        }

        public AuditRecord(String timestamp, String toolName, String targetUrl, long durationMs, String status) {
            this.timestamp = timestamp;
            this.toolName = toolName;
            this.targetUrl = targetUrl;
            this.durationMs = durationMs;
            this.status = status;
        }
    }
}
