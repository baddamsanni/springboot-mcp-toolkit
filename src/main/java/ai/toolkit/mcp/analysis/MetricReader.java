package ai.toolkit.mcp.analysis;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Helpers for reading values out of {@code /actuator/metrics/{name}} payloads.
 *
 * Response shape:
 * <pre>{"name":"...","measurements":[{"statistic":"VALUE","value":1.0}],
 *        "availableTags":[{"tag":"pool","values":["HikariPool-1"]}]}</pre>
 */
public final class MetricReader {

    private MetricReader() {
    }

    /** First measurement value for the given statistic (e.g. "VALUE", "COUNT", "TOTAL_TIME", "MAX", "MEAN"). */
    public static Optional<Double> value(JsonNode metric, String statistic) {
        JsonNode measurements = metric != null ? metric.get("measurements") : null;
        if (measurements == null || !measurements.isArray()) {
            return Optional.empty();
        }
        for (JsonNode m : measurements) {
            if (statistic.equalsIgnoreCase(m.path("statistic").asText())) {
                JsonNode v = m.get("value");
                if (v != null && v.isNumber()) {
                    return Optional.of(v.asDouble());
                }
            }
        }
        return Optional.empty();
    }

    /** All measurement values for a statistic (multi-series edge cases). */
    public static List<Double> values(JsonNode metric, String statistic) {
        List<Double> out = new ArrayList<>();
        JsonNode measurements = metric != null ? metric.get("measurements") : null;
        if (measurements != null && measurements.isArray()) {
            for (JsonNode m : measurements) {
                if (statistic.equalsIgnoreCase(m.path("statistic").asText())) {
                    JsonNode v = m.get("value");
                    if (v != null && v.isNumber()) {
                        out.add(v.asDouble());
                    }
                }
            }
        }
        return out;
    }

    /** Distinct values offered by an availableTag, e.g. tag="pool". */
    public static List<String> tagValues(JsonNode metric, String tag) {
        List<String> out = new ArrayList<>();
        JsonNode tags = metric != null ? metric.get("availableTags") : null;
        if (tags != null && tags.isArray()) {
            for (JsonNode t : tags) {
                if (tag.equals(t.path("tag").asText())) {
                    JsonNode values = t.get("values");
                    if (values != null && values.isArray()) {
                        values.forEach(v -> out.add(v.asText()));
                    }
                }
            }
        }
        return out;
    }

    /** Convenience: VALUE statistic or empty. */
    public static Optional<Double> gauge(JsonNode metric) {
        return value(metric, "VALUE");
    }
}
