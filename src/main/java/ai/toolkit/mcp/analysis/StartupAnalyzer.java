package ai.toolkit.mcp.analysis;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Analyzes the {@code /actuator/startup} timeline payload and produces the
 * slowest startup steps. Pure logic, unit-testable.
 *
 * Payload shape (Spring Boot 3.x):
 * <pre>{"springBootVersion":"...","timeline":{"events":[
 *   {"startTime":1,"endTime":5,"startupStep":{"id":"...","name":"spring.beans.instantiated","tags":[...]}}]}}</pre>
 */
public class StartupAnalyzer {

    public static final class Step {
        public String name;
        public long totalDurationMs;
        public int count;
        public long maxDurationMs;
    }

    public static final class Event {
        public String name;
        public long startTime;
        public long endTime;
        public long durationMs;
    }

    public static final class Report {
        public long totalStartupMs = -1;
        public int eventCount;
        public List<Step> slowestSteps = new ArrayList<>();
        public List<Event> slowestEvents = new ArrayList<>();
        public List<String> notes = new ArrayList<>();
    }

    private static final int MAX_EVENTS = 15;

    public Report analyze(JsonNode startupPayload) {
        Report report = new Report();
        JsonNode timeline = startupPayload != null ? startupPayload.get("timeline") : null;
        JsonNode events = timeline != null ? timeline.get("events") : null;
        if (events == null || !events.isArray() || events.isEmpty()) {
            report.notes.add("No startup timeline events (endpoint not exposed or no buffering)");
            return report;
        }

        List<Event> parsed = new ArrayList<>();
        Map<String, Step> byName = new LinkedHashMap<>();
        long minStart = Long.MAX_VALUE;
        long maxEnd = Long.MIN_VALUE;

        for (JsonNode e : events) {
            long start = e.path("startTime").asLong(-1);
            long end = e.path("endTime").asLong(-1);
            String name = e.path("startupStep").path("name").asText("unknown");
            if (start < 0 || end < 0) continue;
            long duration = Math.max(0, end - start);

            Event ev = new Event();
            ev.name = name;
            ev.startTime = start;
            ev.endTime = end;
            ev.durationMs = duration;
            parsed.add(ev);

            Step step = byName.computeIfAbsent(name, k -> {
                Step s = new Step();
                s.name = k;
                return s;
            });
            step.totalDurationMs += duration;
            step.count++;
            step.maxDurationMs = Math.max(step.maxDurationMs, duration);

            minStart = Math.min(minStart, start);
            maxEnd = Math.max(maxEnd, end);
        }

        report.eventCount = parsed.size();
        report.totalStartupMs = maxEnd - minStart;

        List<Step> steps = new ArrayList<>(byName.values());
        steps.sort(Comparator.comparingLong((Step s) -> s.totalDurationMs).reversed());
        report.slowestSteps = steps.subList(0, Math.min(10, steps.size()));

        parsed.sort(Comparator.comparingLong((Event e) -> e.durationMs).reversed());
        report.slowestEvents = parsed.subList(0, Math.min(MAX_EVENTS, parsed.size()));
        return report;
    }
}
