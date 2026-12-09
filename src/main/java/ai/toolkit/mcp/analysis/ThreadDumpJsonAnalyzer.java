package ai.toolkit.mcp.analysis;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Parses the JSON produced by {@code GET /actuator/threaddump} and produces a
 * compact, token-efficient analysis: deadlock cycles, BLOCKED lock chains,
 * identical-stack grouping, and application-package hotspots.
 *
 * <p>Pure logic — no I/O — so it is fully unit-testable against canned
 * Actuator payloads.
 */
public class ThreadDumpJsonAnalyzer {

    private static final Set<String> FRAMEWORK_PREFIXES = Set.of(
            "java.", "javax.", "jdk.", "sun.", "com.sun.", "org.springframework.",
            "io.netty.", "org.apache.", "org.slf4j.", "ch.qos.logback.",
            "io.micrometer.", "reactor.", "org.reactivestreams.",
            "com.fasterxml.", "org.hibernate.validator.", "jakarta.",
            "org.tomcat.", "org.eclipse.", "io.swagger.", "org.springdoc.",
            "ai.toolkit.", "jdk.internal.", "sun.nio.", "sun.net.",
            "java.util.concurrent.", "java.lang.", "java.io.", "java.net.",
            "java.util.", "java.time.", "java.math.");

    public static final class Options {
        public String appPackage;
        public int maxGroups = 10;
        public int maxThreads = 15;

        public Options appPackage(String appPackage) {
            this.appPackage = appPackage;
            return this;
        }
    }

    public static final class ThreadFrame {
        public String className;
        public String methodName;
        public String fileName;
        public int lineNumber;

        public String signature() {
            return className + "." + methodName;
        }
    }

    public static final class ThreadEntry {
        public long threadId;
        public String threadName;
        public String state;
        public String lockClass;
        public String lockOwnerName;
        public long lockOwnerId;
        public long blockedTime;
        public long waitedTime;
        public boolean daemon;
        public List<ThreadFrame> stack = new ArrayList<>();

        public boolean isApplicationFrame(ThreadFrame f, String appPackage) {
            return appPackage != null && !appPackage.isBlank() && f.className != null
                    && f.className.startsWith(appPackage);
        }
    }

    public static final class DeadlockCycle {
        public List<String> threadNames = new ArrayList<>();
        public List<String> lockClasses = new ArrayList<>();
        public String description;
    }

    public static final class BlockedThread {
        public String name;
        public String state;
        public String blockedOnLock;
        public String blockedOnOwner;
        public long blockedTimeMs;
        public List<String> appFrames = new ArrayList<>();
    }

    public static final class StackGroup {
        public String signature;
        public int count;
        public List<String> sampleThreadNames = new ArrayList<>();
        public List<String> appFrames = new ArrayList<>();
    }

    public static final class Hotspot {
        public String frame;
        public int count;
    }

    public static final class Report {
        public int totalThreads;
        public Map<String, Integer> stateCounts = new LinkedHashMap<>();
        public List<DeadlockCycle> deadlocks = new ArrayList<>();
        public List<BlockedThread> blockedThreads = new ArrayList<>();
        public List<StackGroup> stackGroups = new ArrayList<>();
        public List<Hotspot> appHotspots = new ArrayList<>();
        public String detectedAppPackage;
        public String notes;
    }

    // ------------------------------------------------------------------

    public Report analyze(JsonNode threaddump, Options options) {
        Options opts = options == null ? new Options() : options;
        Report report = new Report();

        JsonNode threadsNode = threaddump != null ? threaddump.get("threads") : null;
        if (threadsNode == null || !threadsNode.isArray()) {
            report.notes = "No 'threads' array found in threaddump payload";
            return report;
        }

        List<ThreadEntry> threads = new ArrayList<>();
        for (JsonNode t : threadsNode) {
            threads.add(parseThread(t));
        }
        report.totalThreads = threads.size();

        Map<String, Integer> states = new LinkedHashMap<>();
        for (ThreadEntry t : threads) {
            states.merge(t.state == null ? "UNKNOWN" : t.state, 1, Integer::sum);
        }
        report.stateCounts = states;

        String appPackage = resolveAppPackage(threads, opts.appPackage);
        report.detectedAppPackage = appPackage;

        // Deadlock detection via wait-for graph (lockOwnerId edges)
        report.deadlocks = detectDeadlocks(threads);

        // BLOCKED threads with owner info
        for (ThreadEntry t : threads) {
            if ("BLOCKED".equals(t.state)) {
                BlockedThread b = new BlockedThread();
                b.name = t.threadName;
                b.state = t.state;
                b.blockedOnLock = t.lockClass;
                b.blockedOnOwner = t.lockOwnerName;
                b.blockedTimeMs = t.blockedTime;
                for (ThreadFrame f : t.stack) {
                    if (isAppFrame(f, appPackage)) {
                        b.appFrames.add(f.signature());
                        if (b.appFrames.size() >= 5) break;
                    }
                }
                report.blockedThreads.add(b);
            }
        }
        report.blockedThreads.sort(Comparator.comparingLong((BlockedThread b) -> b.blockedTimeMs).reversed());
        if (report.blockedThreads.size() > opts.maxThreads) {
            report.blockedThreads = new ArrayList<>(report.blockedThreads.subList(0, opts.maxThreads));
        }

        // Group identical stack signatures (top application-relevant frames)
        Map<String, StackGroup> groups = new LinkedHashMap<>();
        Map<String, Integer> hotspotCounts = new HashMap<>();
        for (ThreadEntry t : threads) {
            String sig = stackSignature(t, appPackage);
            StackGroup g = groups.computeIfAbsent(sig, k -> {
                StackGroup ng = new StackGroup();
                ng.signature = sig;
                return ng;
            });
            g.count++;
            if (g.sampleThreadNames.size() < 3) {
                g.sampleThreadNames.add(t.threadName);
            }
            for (ThreadFrame f : t.stack) {
                if (isAppFrame(f, appPackage)) {
                    hotspotCounts.merge(f.signature(), 1, Integer::sum);
                    if (g.appFrames.size() < 5) {
                        g.appFrames.add(f.signature());
                    }
                }
            }
        }
        List<StackGroup> groupList = new ArrayList<>(groups.values());
        groupList.sort(Comparator.comparingInt((StackGroup g) -> g.count).reversed());
        report.stackGroups = groupList.subList(0, Math.min(opts.maxGroups, groupList.size()));

        hotspotCounts.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(5)
                .forEach(e -> {
                    Hotspot h = new Hotspot();
                    h.frame = e.getKey();
                    h.count = e.getValue();
                    report.appHotspots.add(h);
                });

        return report;
    }

    // ------------------------------------------------------------------

    private ThreadEntry parseThread(JsonNode t) {
        ThreadEntry e = new ThreadEntry();
        e.threadId = t.path("threadId").asLong(-1);
        e.threadName = t.path("threadName").asText("unknown");
        e.state = t.path("threadState").asText("UNKNOWN");
        e.lockOwnerId = t.path("lockOwnerId").asLong(-1);
        e.lockOwnerName = t.path("lockOwnerName").isNull() ? null : t.path("lockOwnerName").asText();
        e.blockedTime = t.path("blockedTime").asLong(0);
        e.waitedTime = t.path("waitedTime").asLong(0);
        e.daemon = t.path("daemon").asBoolean(false);
        JsonNode lockInfo = t.get("lockInfo");
        if (lockInfo != null && lockInfo.isObject()) {
            e.lockClass = lockInfo.path("className").asText(null);
        }
        JsonNode stack = t.get("stackTrace");
        if (stack != null && stack.isArray()) {
            for (JsonNode frame : stack) {
                ThreadFrame f = new ThreadFrame();
                f.className = frame.path("className").asText("");
                f.methodName = frame.path("methodName").asText("");
                f.fileName = frame.path("fileName").isNull() ? null : frame.path("fileName").asText();
                f.lineNumber = frame.path("lineNumber").asInt(-1);
                e.stack.add(f);
            }
        }
        return e;
    }

    /**
     * Finds cycles in the wait-for graph: thread → lockOwnerId. A cycle means
     * a set of threads each holding a monitor the next one needs — a real
     * deadlock (or a lock convoy forming).
     */
    private List<DeadlockCycle> detectDeadlocks(List<ThreadEntry> threads) {
        Map<Long, ThreadEntry> byId = new HashMap<>();
        Map<String, ThreadEntry> byName = new HashMap<>();
        for (ThreadEntry t : threads) {
            byId.put(t.threadId, t);
            byName.put(t.threadName, t);
        }

        // adjacency: waiting thread -> owner thread
        Map<ThreadEntry, ThreadEntry> waitsFor = new HashMap<>();
        for (ThreadEntry t : threads) {
            ThreadEntry owner = t.lockOwnerId >= 0 ? byId.get(t.lockOwnerId) : byName.get(t.lockOwnerName == null ? "" : t.lockOwnerName);
            if (owner != null && owner != t) {
                waitsFor.put(t, owner);
            }
        }

        // Tarjan-lite: iterative DFS cycle detection on the waits-for graph
        Set<ThreadEntry> visited = new HashSet<>();
        Set<ThreadEntry> inStack = new HashSet<>();
        List<DeadlockCycle> cycles = new ArrayList<>();
        Set<String> seenCycleKeys = new HashSet<>();

        for (ThreadEntry start : threads) {
            if (visited.contains(start) || !waitsFor.containsKey(start)) continue;
            List<ThreadEntry> path = new ArrayList<>();
            ThreadEntry cur = start;
            while (cur != null && !visited.contains(cur)) {
                if (inStack.contains(cur)) {
                    // Found a cycle: extract from first occurrence of cur in path
                    int idx = path.indexOf(cur);
                    if (idx >= 0) {
                        List<ThreadEntry> cycle = path.subList(idx, path.size());
                        String key = cycleKey(cycle);
                        if (seenCycleKeys.add(key)) {
                            cycles.add(buildCycle(cycle));
                        }
                    }
                    break;
                }
                inStack.add(cur);
                path.add(cur);
                cur = waitsFor.get(cur);
            }
            // mark path nodes visited
            for (ThreadEntry p : path) {
                visited.add(p);
                inStack.remove(p);
            }
        }
        return cycles;
    }

    private String cycleKey(List<ThreadEntry> cycle) {
        List<String> names = new ArrayList<>();
        for (ThreadEntry t : cycle) names.add(String.valueOf(t.threadId));
        names.sort(String::compareTo);
        return String.join(",", names);
    }

    private DeadlockCycle buildCycle(List<ThreadEntry> cycle) {
        DeadlockCycle dc = new DeadlockCycle();
        for (ThreadEntry t : cycle) {
            dc.threadNames.add(t.threadName + " (id=" + t.threadId + ", " + t.state + ")");
            if (t.lockClass != null) dc.lockClasses.add(t.lockClass);
        }
        dc.description = "Circular lock wait among " + cycle.size() + " thread(s): "
                + String.join(" -> ", dc.threadNames);
        return dc;
    }

    /**
     * Signature used to group identical stacks: the first application-package
     * frame if present, otherwise the top two frames.
     */
    private String stackSignature(ThreadEntry t, String appPackage) {
        for (ThreadFrame f : t.stack) {
            if (isAppFrame(f, appPackage)) {
                return "app:" + f.signature();
            }
        }
        StringBuilder sb = new StringBuilder("top:");
        int limit = Math.min(2, t.stack.size());
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append(" <- ");
            sb.append(t.stack.get(i).signature());
        }
        return sb.toString();
    }

    private boolean isAppFrame(ThreadFrame f, String appPackage) {
        if (f.className == null) return false;
        if (appPackage != null && !appPackage.isBlank()) {
            return f.className.startsWith(appPackage);
        }
        // auto-detected mode: not a known framework prefix
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (f.className.startsWith(prefix)) return false;
        }
        return f.className.contains(".");
    }

    private String resolveAppPackage(List<ThreadEntry> threads, String explicit) {
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        // Auto-detect: most frequent package prefix (2 segments) among
        // non-framework frames.
        Map<String, Integer> counts = new HashMap<>();
        for (ThreadEntry t : threads) {
            Set<String> seen = new HashSet<>();
            for (ThreadFrame f : t.stack) {
                if (f.className == null) continue;
                if (isFrameworkClass(f.className)) continue;
                String pkg = packagePrefix(f.className);
                if (pkg != null && seen.add(pkg)) {
                    counts.merge(pkg, 1, Integer::sum);
                }
            }
        }
        return counts.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(null);
    }

    private boolean isFrameworkClass(String className) {
        for (String prefix : FRAMEWORK_PREFIXES) {
            if (className.startsWith(prefix)) return true;
        }
        return !className.contains(".");
    }

    /** First two package segments, e.g. com.example.app → com.example */
    private String packagePrefix(String className) {
        int first = className.indexOf('.');
        if (first < 0) return null;
        int second = className.indexOf('.', first + 1);
        return second < 0 ? className.substring(0, first) : className.substring(0, second);
    }
}
