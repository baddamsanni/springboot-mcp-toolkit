package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.actuator.ActuatorClientProperties;
import ai.toolkit.mcp.actuator.ActuatorFetchException;
import ai.toolkit.mcp.analysis.ThreadDumpJsonAnalyzer;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.*;

/**
 * Analyzes thread dumps. Two modes:
 * <ul>
 *   <li><b>remote</b> (default when an Actuator target is configured or
 *       {@code actuatorUrl} is passed): fetches {@code /actuator/threaddump}
 *       from the remote app and detects deadlock cycles, BLOCKED lock chains,
 *       and groups identical stacks.</li>
 *   <li><b>local</b> ({@code mode="local"}): introspects this JVM via
 *       ThreadMXBean (original behavior).</li>
 * </ul>
 */
@Component
public class AnalyzeThreadDumpTool {

    private final RemoteActuatorSupport remote;
    private final ActuatorClientProperties props;
    private final ThreadDumpJsonAnalyzer remoteAnalyzer = new ThreadDumpJsonAnalyzer();

    public AnalyzeThreadDumpTool(RemoteActuatorSupport remote, ActuatorClientProperties props) {
        this.remote = remote;
        this.props = props;
    }

    @Tool(name = "analyze_thread_dump",
            description = "Analyzes thread dump data. mode=auto (default): remote /actuator/threaddump when a target is configured or actuatorUrl is given, otherwise local JVM. mode=remote forces remote fetch; mode=local forces local JVM ThreadMXBean. Detects deadlocks, blocked threads, lock chains, groups identical stacks and highlights application-package frames (appPackage param or auto-detected). minCpuTimeMs applies to local mode only.")
    public Object analyzeThreadDump(String mode, String actuatorUrl, String appPackage, Long minCpuTimeMs) {
        String effectiveMode = (mode == null || mode.isBlank()) ? "auto" : mode.trim().toLowerCase(Locale.ROOT);
        boolean useRemote = switch (effectiveMode) {
            case "remote" -> true;
            case "local" -> false;
            default -> (actuatorUrl != null && !actuatorUrl.isBlank()) || props.hasExplicitTarget();
        };
        if (useRemote) {
            return analyzeRemote(actuatorUrl, appPackage);
        }
        return analyzeLocal(minCpuTimeMs);
    }

    // ------------------------------------------------------------------
    // Remote mode — parse /actuator/threaddump JSON
    // ------------------------------------------------------------------

    private Object analyzeRemote(String actuatorUrl, String appPackage) {
        String base = remote.resolveBase(actuatorUrl);
        JsonNode dump = remote.get(base, "/threaddump")
                .orElseThrow(() -> new ActuatorFetchException(
                        "Could not fetch /actuator/threaddump from " + base
                                + " (endpoint missing or unreachable)", null));
        ThreadDumpJsonAnalyzer.Options opts = new ThreadDumpJsonAnalyzer.Options()
                .appPackage(appPackage != null && !appPackage.isBlank() ? appPackage : props.getAppPackage());
        return remoteAnalyzer.analyze(dump, opts);
    }

    // ------------------------------------------------------------------
    // Local mode — original ThreadMXBean introspection
    // ------------------------------------------------------------------

    private ThreadDumpAnalysis analyzeLocal(Long minCpuTimeMs) {
        if (minCpuTimeMs == null || minCpuTimeMs <= 0) {
            minCpuTimeMs = 100L;
        }

        ThreadDumpAnalysis result = new ThreadDumpAnalysis();
        result.deadlockedThreads = new ArrayList<>();
        result.blockedThreads = new ArrayList<>();
        result.suspiciousThreads = new ArrayList<>();

        ThreadMXBean threadBean = ManagementFactory.getThreadMXBean();

        long[] deadlockedIds = threadBean.findDeadlockedThreads();
        if (deadlockedIds != null && deadlockedIds.length > 0) {
            ThreadInfo[] deadlockedInfos = threadBean.getThreadInfo(deadlockedIds, Integer.MAX_VALUE);
            for (ThreadInfo ti : deadlockedInfos) {
                if (ti != null) {
                    result.deadlockedThreads.add(ti.getThreadName() + " (ID: " + ti.getThreadId() + ")");
                }
            }
        }

        long[] allIds = threadBean.getAllThreadIds();
        ThreadInfo[] allInfos = threadBean.getThreadInfo(allIds, Integer.MAX_VALUE);

        int blockedCount = 0;
        int waitingCount = 0;
        int runnableCount = 0;

        for (ThreadInfo ti : allInfos) {
            if (ti == null) continue;

            result.totalThreadCount++;

            if (ti.getThreadState() == Thread.State.BLOCKED || ti.getThreadState() == Thread.State.WAITING) {
                blockedCount++;
                ThreadDetail detail = new ThreadDetail();
                detail.name = ti.getThreadName();
                detail.state = ti.getThreadState().toString();
                detail.blockedTime = ti.getBlockedTime();
                detail.waitedTime = ti.getWaitedTime();
                result.blockedThreads.add(detail);
            }

            if (ti.getThreadState() == Thread.State.RUNNABLE) {
                runnableCount++;
            }
            if (ti.getThreadState() == Thread.State.WAITING) {
                waitingCount++;
            }

            long cpuTime = threadBean.getThreadCpuTime(ti.getThreadId());
            if (cpuTime > minCpuTimeMs * 1_000_000) {
                ThreadDetail detail = new ThreadDetail();
                detail.name = ti.getThreadName();
                detail.state = ti.getThreadState().toString();
                detail.cpuTimeMs = cpuTime / 1_000_000;
                result.suspiciousThreads.add(detail);
            }
        }

        result.threadPoolStatus = String.format("Total: %d, Runnable: %d, Blocked: %d, Waiting: %d",
            result.totalThreadCount, runnableCount, blockedCount, waitingCount);

        if (result.blockedThreads.size() > 10) {
            result.blockedThreads = result.blockedThreads.subList(0, 10);
        }
        if (result.suspiciousThreads.size() > 10) {
            result.suspiciousThreads = result.suspiciousThreads.subList(0, 10);
        }

        return result;
    }

    public static class ThreadDumpAnalysis {
        public List<String> deadlockedThreads;
        public List<ThreadDetail> blockedThreads;
        public List<ThreadDetail> suspiciousThreads;
        public Integer totalThreadCount = 0;
        public String threadPoolStatus;
    }

    public static class ThreadDetail {
        public String name;
        public String state;
        public Long blockedTime;
        public Long waitedTime;
        public Long cpuTimeMs;
    }
}
