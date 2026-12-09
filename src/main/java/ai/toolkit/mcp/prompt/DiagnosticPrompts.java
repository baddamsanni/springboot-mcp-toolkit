package ai.toolkit.mcp.prompt;

import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.server.McpServerFeatures.SyncPromptSpecification;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.function.BiFunction;

/**
 * Built-in MCP prompts — reusable diagnostic playbooks the agent can invoke
 * like slash commands. Each returns a ready-made instruction message telling
 * the agent exactly which tools to call, in which order.
 */
@Configuration
public class DiagnosticPrompts {

    private static final List<McpSchema.PromptArgument> COMMON_ARGS = List.of(
            new McpSchema.PromptArgument("target",
                    "Optional Actuator base URL override, e.g. http://pod:8080/actuator",
                    false),
            new McpSchema.PromptArgument("symptom",
                    "Optional free-text description of what the user observed",
                    false));

    @Bean
    public List<SyncPromptSpecification> diagnosticPromptSpecs() {
        return List.of(
                prompt("triage-latency",
                        "Triage a latency incident",
                        "Step-by-step playbook for diagnosing high latency on a remote Spring Boot app.",
                        """
                        The user reports high latency. Run this diagnostic sequence against the \
                        configured Actuator target (use the 'target' argument if provided):

                        1. Call diagnose_incident first — it correlates health, JVM heap/GC, \
                        HikariCP pool pressure, HTTP 5xx and thread state into a ranked summary.
                        2. If findings mention blocked threads or deadlocks, call \
                        analyze_thread_dump with mode=remote to identify lock chains and the \
                        exact code paths involved.
                        3. If findings mention the DB pool, call diagnose_db_pool for \
                        acquisition latency and leak signals.
                        4. Synthesize: state the most likely root cause, the evidence, and the \
                        single most impactful fix. Keep it under 200 words.
                        """),
                prompt("hunt-memory-leak",
                        "Hunt a memory leak",
                        "Playbook for confirming a suspected memory leak via heap metrics, GC pauses and thread analysis.",
                        """
                        Investigate a suspected memory leak on the remote Spring Boot app:

                        1. Call diagnose_incident — focus on heapUsedPct, gcPauseMaxMs and any \
                        memory findings.
                        2. Call analyze_thread_dump mode=remote — look for threads stuck in \
                        application code holding large object graphs, and check appHotspots.
                        3. Call audit_prod_config — unbounded caches are a common leak source.
                        4. If heap is >85% and rising, recommend capturing a heap dump \
                        (jmap /actuator/heapdump) and analyzing dominator trees. Report the \
                        top suspects with evidence.
                        """),
                prompt("find-deadlock",
                        "Find thread deadlocks",
                        "Playbook for detecting and explaining thread deadlocks from a remote threaddump.",
                        """
                        Hunt for deadlocks on the remote Spring Boot app:

                        1. Call analyze_thread_dump with mode=remote (pass 'target' if given). \
                        Report every deadlock cycle: the threads involved, the locks they hold \
                        and wait for, and the application frames at the top of each stack.
                        2. For each cycle, explain the lock-ordering inversion and name the \
                        classes/methods responsible.
                        3. Recommend the fix: consistent lock ordering, java.util.concurrent \
                        locks, or narrowing synchronized scope.
                        """),
                prompt("pre-prod-security-audit",
                        "Pre-production security audit",
                        "Playbook for auditing a Spring Boot app's configuration for production security footguns.",
                        """
                        Perform a pre-production security audit of the remote Spring Boot app:

                        1. Call audit_prod_config — it flags dangerous ddl-auto, show-sql, \
                        overexposed Actuator endpoints, DevTools, missing profiles, unbounded \
                        caches and noisy logging.
                        2. Call diagnose_incident — note which Actuator endpoints are exposed \
                        (missingEndpoints vs available) and whether secrets could leak.
                        3. Produce a prioritized checklist: CRITICAL first, then HIGH, with a \
                        concrete remediation for each finding.
                        """)
        );
    }

    private SyncPromptSpecification prompt(String name, String title, String description, String instructions) {
        McpSchema.Prompt prompt = new McpSchema.Prompt(name, title, description, COMMON_ARGS);
        BiFunction<McpSyncServerExchange, McpSchema.GetPromptRequest, McpSchema.GetPromptResult> handler =
                (exchange, request) -> {
                    String target = arg(request, "target");
                    String symptom = arg(request, "symptom");
                    StringBuilder sb = new StringBuilder(instructions);
                    if (target != null) {
                        sb.append("\n\nTarget override: ").append(target)
                                .append(" — pass it as the actuatorUrl parameter to every tool call.");
                    }
                    if (symptom != null) {
                        sb.append("\n\nUser symptom: ").append(symptom);
                    }
                    return new McpSchema.GetPromptResult(description, List.of(
                            new McpSchema.PromptMessage(McpSchema.Role.USER,
                                    new McpSchema.TextContent(sb.toString()))));
                };
        return new SyncPromptSpecification(prompt, handler);
    }

    private String arg(McpSchema.GetPromptRequest request, String name) {
        if (request.arguments() == null) return null;
        Object v = request.arguments().get(name);
        return v == null ? null : v.toString();
    }
}
