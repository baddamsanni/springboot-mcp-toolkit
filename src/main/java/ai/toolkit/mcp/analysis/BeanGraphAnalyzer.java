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
 * Analyzes the {@code /actuator/beans} payload: bean counts per context,
 * dependency-graph cycles, and dependency-heavy ("bloated") beans.
 */
public class BeanGraphAnalyzer {

    public static final class BeanInfo {
        public String context;
        public String name;
        public String type;
        public int dependencyCount;
    }

    public static final class Cycle {
        public String context;
        public List<String> beans = new ArrayList<>();
    }

    public static final class Report {
        public Map<String, Integer> beansPerContext = new LinkedHashMap<>();
        public int totalBeans;
        public List<Cycle> circularDependencies = new ArrayList<>();
        public List<BeanInfo> mostConnectedBeans = new ArrayList<>();
        public List<String> notes = new ArrayList<>();
    }

    private static final int MAX_CYCLE_NODES = 10_000;
    private static final int MAX_DFS_DEPTH = 2_000;

    public Report analyze(JsonNode beansPayload) {
        Report report = new Report();
        JsonNode contexts = beansPayload != null ? beansPayload.get("contexts") : null;
        if (contexts == null || !contexts.isObject()) {
            report.notes.add("No 'contexts' object found in beans payload");
            return report;
        }

        contexts.fields().forEachRemaining(contextEntry -> {
            String contextName = contextEntry.getKey();
            JsonNode beans = contextEntry.getValue().get("beans");
            if (beans == null || !beans.isObject()) return;

            int[] count = {0};
            Map<String, List<String>> graph = new HashMap<>();
            List<BeanInfo> infos = new ArrayList<>();

            beans.fields().forEachRemaining(beanEntry -> {
                String beanName = beanEntry.getKey();
                JsonNode bean = beanEntry.getValue();
                count[0]++;
                List<String> deps = new ArrayList<>();
                JsonNode depNode = bean.get("dependencies");
                if (depNode != null && depNode.isArray()) {
                    depNode.forEach(d -> deps.add(d.asText()));
                }
                graph.put(beanName, deps);

                BeanInfo info = new BeanInfo();
                info.context = contextName;
                info.name = beanName;
                info.type = bean.path("type").asText("");
                info.dependencyCount = deps.size();
                infos.add(info);
            });

            report.beansPerContext.put(contextName, count[0]);
            report.totalBeans += count[0];
            report.mostConnectedBeans.addAll(infos);

            if (graph.size() <= MAX_CYCLE_NODES) {
                report.circularDependencies.addAll(findCycles(contextName, graph));
            } else {
                report.notes.add("Context '" + contextName + "' exceeds cycle-analysis limit ("
                        + graph.size() + " beans)");
            }
        });

        report.mostConnectedBeans.sort(Comparator.comparingInt((BeanInfo b) -> b.dependencyCount).reversed());
        if (report.mostConnectedBeans.size() > 10) {
            report.mostConnectedBeans = new ArrayList<>(report.mostConnectedBeans.subList(0, 10));
        }
        return report;
    }

    /**
     * Standard three-color DFS cycle detection over the dependency graph.
     * Gray = on current path, black = fully explored. A gray neighbor means a
     * dependency cycle. Only the first edge into each gray node reports a cycle.
     */
    private List<Cycle> findCycles(String context, Map<String, List<String>> graph) {
        List<Cycle> cycles = new ArrayList<>();
        Set<String> reported = new HashSet<>();
        Map<String, Integer> color = new HashMap<>(); // 0=white(absent),1=gray,2=black
        List<String> path = new ArrayList<>();

        for (String start : graph.keySet()) {
            if (!color.containsKey(start)) {
                dfs(start, context, graph, color, path, cycles, reported, 0);
            }
        }
        return cycles;
    }

    private void dfs(String node, String context, Map<String, List<String>> graph,
                     Map<String, Integer> color, List<String> path,
                     List<Cycle> cycles, Set<String> reported, int depth) {
        if (depth > MAX_DFS_DEPTH) return;
        color.put(node, 1);
        path.add(node);
        for (String dep : graph.getOrDefault(node, List.of())) {
            Integer c = color.get(dep);
            if (c == null) {
                dfs(dep, context, graph, color, path, cycles, reported, depth + 1);
            } else if (c == 1) {
                int idx = path.indexOf(dep);
                if (idx >= 0) {
                    List<String> cycleBeans = new ArrayList<>(path.subList(idx, path.size()));
                    if (reported.add(cycleKey(cycleBeans))) {
                        Cycle cyc = new Cycle();
                        cyc.context = context;
                        cyc.beans = cycleBeans;
                        cycles.add(cyc);
                    }
                }
            }
        }
        path.remove(path.size() - 1);
        color.put(node, 2);
    }

    private String cycleKey(List<String> beans) {
        List<String> sorted = new ArrayList<>(beans);
        sorted.sort(String::compareTo);
        return String.join(",", sorted);
    }
}
