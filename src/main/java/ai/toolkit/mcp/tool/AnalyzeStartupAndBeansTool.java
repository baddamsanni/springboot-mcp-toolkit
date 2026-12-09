package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.analysis.BeanGraphAnalyzer;
import ai.toolkit.mcp.analysis.StartupAnalyzer;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Combines {@code /actuator/startup} (slowest startup steps) and
 * {@code /actuator/beans} (circular dependencies, bloated beans) into one
 * token-efficient report.
 */
@Component
public class AnalyzeStartupAndBeansTool {

    private final RemoteActuatorSupport remote;
    private final StartupAnalyzer startupAnalyzer = new StartupAnalyzer();
    private final BeanGraphAnalyzer beanAnalyzer = new BeanGraphAnalyzer();

    public AnalyzeStartupAndBeansTool(RemoteActuatorSupport remote) {
        this.remote = remote;
    }

    @Tool(name = "analyze_startup_and_beans",
            description = "Analyzes a remote Spring Boot app's startup timeline (/actuator/startup) for the slowest startup steps, and /actuator/beans for circular dependencies and dependency-heavy beans. Optional param actuatorUrl overrides the configured target.")
    public StartupBeansReport analyzeStartupAndBeans(String actuatorUrl) {
        String base = remote.resolveBase(actuatorUrl);
        StartupBeansReport report = new StartupBeansReport();
        report.target = base;
        report.analyzedAt = java.time.Instant.now().toString();
        report.missingEndpoints = new ArrayList<>();

        // ---- /startup -------------------------------------------------------
        remote.get(base, "/startup").ifPresentOrElse(
                startup -> {
                    StartupAnalyzer.Report s = startupAnalyzer.analyze(startup);
                    report.startupTotalMs = s.totalStartupMs;
                    report.startupEventCount = s.eventCount;
                    for (StartupAnalyzer.Step step : s.slowestSteps) {
                        StepRow row = new StepRow();
                        row.name = step.name;
                        row.totalDurationMs = step.totalDurationMs;
                        row.count = step.count;
                        row.maxDurationMs = step.maxDurationMs;
                        report.slowestSteps.add(row);
                    }
                    report.startupNotes.addAll(s.notes);
                },
                () -> report.missingEndpoints.add("startup")
        );

        // ---- /beans ----------------------------------------------------------
        remote.get(base, "/beans").ifPresentOrElse(
                beans -> {
                    BeanGraphAnalyzer.Report b = beanAnalyzer.analyze(beans);
                    report.beansPerContext = new LinkedHashMap<>(b.beansPerContext);
                    report.totalBeans = b.totalBeans;
                    for (BeanGraphAnalyzer.Cycle c : b.circularDependencies) {
                        CycleRow row = new CycleRow();
                        row.context = c.context;
                        row.beans = c.beans;
                        report.circularDependencies.add(row);
                    }
                    for (BeanGraphAnalyzer.BeanInfo info : b.mostConnectedBeans) {
                        BeanRow row = new BeanRow();
                        row.context = info.context;
                        row.name = info.name;
                        row.type = info.type;
                        row.dependencyCount = info.dependencyCount;
                        report.mostConnectedBeans.add(row);
                    }
                    report.beanNotes.addAll(b.notes);
                },
                () -> report.missingEndpoints.add("beans")
        );

        // ---- Summary -----------------------------------------------------------
        List<String> highlights = new ArrayList<>();
        if (report.startupTotalMs > 0) {
            highlights.add("startup took " + report.startupTotalMs + "ms across "
                    + report.startupEventCount + " events");
        }
        if (!report.circularDependencies.isEmpty()) {
            highlights.add(report.circularDependencies.size() + " bean dependency cycle(s)");
        }
        if (!report.slowestSteps.isEmpty()) {
            highlights.add("slowest step: " + report.slowestSteps.get(0).name + " ("
                    + report.slowestSteps.get(0).totalDurationMs + "ms)");
        }
        report.summary = highlights.isEmpty()
                ? "Startup/beans endpoints not exposed — nothing to analyze."
                : String.join("; ", highlights) + ".";
        return report;
    }

    public static class StartupBeansReport {
        public String target;
        public String analyzedAt;
        public long startupTotalMs = -1;
        public int startupEventCount;
        public List<StepRow> slowestSteps = new ArrayList<>();
        public List<String> startupNotes = new ArrayList<>();
        public Map<String, Integer> beansPerContext = new LinkedHashMap<>();
        public int totalBeans;
        public List<CycleRow> circularDependencies = new ArrayList<>();
        public List<BeanRow> mostConnectedBeans = new ArrayList<>();
        public List<String> beanNotes = new ArrayList<>();
        public List<String> missingEndpoints = new ArrayList<>();
        public String summary;
    }

    public static class StepRow {
        public String name;
        public long totalDurationMs;
        public int count;
        public long maxDurationMs;
    }

    public static class CycleRow {
        public String context;
        public List<String> beans;
    }

    public static class BeanRow {
        public String context;
        public String name;
        public String type;
        public int dependencyCount;
    }
}
