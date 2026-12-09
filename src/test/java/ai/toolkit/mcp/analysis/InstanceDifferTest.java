package ai.toolkit.mcp.analysis;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class InstanceDifferTest {

    private InstanceDiffer.Snapshot snap(String label, String health,
                                         Map<String, Double> metrics,
                                         Map<String, String> env,
                                         Map<String, Integer> threads) {
        InstanceDiffer.Snapshot s = new InstanceDiffer.Snapshot();
        s.label = label;
        s.healthStatus = health;
        s.metrics.putAll(metrics);
        s.env.putAll(env);
        s.threadStates.putAll(threads);
        return s;
    }

    @Test
    void detectsHealthAndMetricDifferences() {
        InstanceDiffer.Snapshot healthy = snap("pod-a", "UP",
                Map.of("heapUsedPct", 40.0, "hikariPending", 0.0),
                Map.of("spring.profiles.active", "prod"),
                Map.of("RUNNABLE", 20, "BLOCKED", 0));
        InstanceDiffer.Snapshot degraded = snap("pod-b", "DOWN",
                Map.of("heapUsedPct", 92.0, "hikariPending", 3.0),
                Map.of("spring.profiles.active", "prod"),
                Map.of("RUNNABLE", 10, "BLOCKED", 8));

        InstanceDiffer.Report r = new InstanceDiffer().diff(healthy, degraded);

        assertThat(r.healthDiffers).isTrue();
        assertThat(r.healthA.get("status")).isEqualTo("UP");
        assertThat(r.healthB.get("status")).isEqualTo("DOWN");

        assertThat(r.metricDeltas).anySatisfy(md -> {
            assertThat(md.name).isEqualTo("heapUsedPct");
            assertThat(md.a).isEqualTo(40.0);
            assertThat(md.b).isEqualTo(92.0);
        });
        assertThat(r.metricDeltas).anySatisfy(md -> assertThat(md.name).isEqualTo("hikariPending"));

        assertThat(r.threadStateDiffs).containsEntry("BLOCKED", 8);
        assertThat(r.threadStateDiffs).containsEntry("RUNNABLE", -10);
    }

    @Test
    void envDiffClassifiesAddedRemovedChanged() {
        InstanceDiffer.Snapshot a = snap("a", "UP", Map.of(),
                Map.of("k1", "v1", "k2", "same", "k3", "old"), Map.of());
        InstanceDiffer.Snapshot b = snap("b", "UP", Map.of(),
                Map.of("k2", "same", "k3", "new", "k4", "added"), Map.of());

        InstanceDiffer.Report r = new InstanceDiffer().diff(a, b);
        assertThat(r.envRemoved).anySatisfy(d -> assertThat(d.key).isEqualTo("k1"));
        assertThat(r.envChanged).anySatisfy(d -> {
            assertThat(d.key).isEqualTo("k3");
            assertThat(d.valueA).isEqualTo("old");
            assertThat(d.valueB).isEqualTo("new");
        });
        assertThat(r.envAdded).anySatisfy(d -> assertThat(d.key).isEqualTo("k4"));
    }

    @Test
    void identicalInstancesProduceEmptyDiff() {
        InstanceDiffer.Snapshot a = snap("a", "UP", Map.of("m", 1.0), Map.of("k", "v"), Map.of("RUNNABLE", 5));
        InstanceDiffer.Snapshot b = snap("b", "UP", Map.of("m", 1.0), Map.of("k", "v"), Map.of("RUNNABLE", 5));
        InstanceDiffer.Report r = new InstanceDiffer().diff(a, b);
        assertThat(r.healthDiffers).isFalse();
        assertThat(r.metricDeltas).isEmpty();
        assertThat(r.envAdded).isEmpty();
        assertThat(r.envRemoved).isEmpty();
        assertThat(r.envChanged).isEmpty();
        assertThat(r.threadStateDiffs).isEmpty();
    }
}
