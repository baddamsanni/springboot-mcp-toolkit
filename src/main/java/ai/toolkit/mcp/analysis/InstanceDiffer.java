package ai.toolkit.mcp.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Structured diff between two Actuator instances (e.g. healthy vs degraded pod).
 * Pure logic — the caller supplies two normalized {@link Snapshot}s.
 */
public class InstanceDiffer {

    /** Normalized per-instance view used for comparison. */
    public static final class Snapshot {
        public String label;
        public String healthStatus = "UNKNOWN";
        public Map<String, String> healthComponents = new LinkedHashMap<>();
        public Map<String, Double> metrics = new LinkedHashMap<>();
        /** flattened env properties (already secret-scrubbed) */
        public Map<String, String> env = new LinkedHashMap<>();
        /** thread state → count */
        public Map<String, Integer> threadStates = new LinkedHashMap<>();
        public int totalThreads;
        public List<String> notes = new ArrayList<>();
    }

    public static final class MetricDelta {
        public String name;
        public Double a;
        public Double b;
        public Double delta;
        public Double deltaPct;
    }

    public static final class EnvDiff {
        public String key;
        public String valueA;
        public String valueB;
    }

    public static final class Report {
        public String labelA;
        public String labelB;
        public boolean healthDiffers;
        public Map<String, String> healthA = new LinkedHashMap<>();
        public Map<String, String> healthB = new LinkedHashMap<>();
        public List<MetricDelta> metricDeltas = new ArrayList<>();
        public List<EnvDiff> envAdded = new ArrayList<>();
        public List<EnvDiff> envRemoved = new ArrayList<>();
        public List<EnvDiff> envChanged = new ArrayList<>();
        public Map<String, Integer> threadStateDiffs = new LinkedHashMap<>();
        public List<String> notes = new ArrayList<>();
    }

    private static final double SIGNIFICANT_PCT = 10.0;

    public Report diff(Snapshot a, Snapshot b) {
        Report r = new Report();
        r.labelA = a.label;
        r.labelB = b.label;
        r.healthA.put("status", a.healthStatus);
        r.healthA.putAll(a.healthComponents);
        r.healthB.put("status", b.healthStatus);
        r.healthB.putAll(b.healthComponents);
        r.healthDiffers = !a.healthStatus.equalsIgnoreCase(b.healthStatus);

        // Metrics
        for (String name : union(a.metrics.keySet(), b.metrics.keySet())) {
            Double va = a.metrics.get(name);
            Double vb = b.metrics.get(name);
            if (va == null || vb == null) continue;
            double delta = vb - va;
            double pct = va != 0 ? (delta / Math.abs(va)) * 100.0 : (delta != 0 ? Double.POSITIVE_INFINITY : 0);
            if (Math.abs(pct) >= SIGNIFICANT_PCT || Math.abs(delta) >= 1.0) {
                MetricDelta md = new MetricDelta();
                md.name = name;
                md.a = va;
                md.b = vb;
                md.delta = delta;
                md.deltaPct = Double.isInfinite(pct) ? null : pct;
                r.metricDeltas.add(md);
            }
        }

        // Env diff — values already scrubbed; sensitive keys compare as [REDACTED]==[REDACTED]
        for (String key : union(a.env.keySet(), b.env.keySet())) {
            String va = a.env.get(key);
            String vb = b.env.get(key);
            EnvDiff d = new EnvDiff();
            d.key = key;
            d.valueA = va;
            d.valueB = vb;
            if (va == null) {
                r.envAdded.add(d);
            } else if (vb == null) {
                r.envRemoved.add(d);
            } else if (!va.equals(vb)) {
                r.envChanged.add(d);
            }
        }
        // cap noise
        cap(r.envAdded, 50);
        cap(r.envRemoved, 50);
        cap(r.envChanged, 50);

        // Thread state diffs
        for (String state : union(a.threadStates.keySet(), b.threadStates.keySet())) {
            int da = a.threadStates.getOrDefault(state, 0);
            int db = b.threadStates.getOrDefault(state, 0);
            if (da != db) {
                r.threadStateDiffs.put(state, db - da);
            }
        }

        r.notes.addAll(a.notes);
        r.notes.addAll(b.notes);
        return r;
    }

    private List<String> union(java.util.Set<String> a, java.util.Set<String> b) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>(a);
        out.addAll(b);
        return new ArrayList<>(out);
    }

    private void cap(List<?> list, int max) {
        if (list.size() > max) {
            list.subList(max, list.size()).clear();
        }
    }
}
