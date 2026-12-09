package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.actuator.ActuatorClient;
import ai.toolkit.mcp.actuator.ActuatorClientProperties;
import ai.toolkit.mcp.actuator.ActuatorFetchException;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Component;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/**
 * Shared helpers for tools that probe a remote Actuator endpoint.
 * Resolves the effective base URL (per-call override → configured default)
 * and provides tolerant fetch helpers that never throw on 404.
 */
@Component
public class RemoteActuatorSupport {

    private final ActuatorClient client;
    private final ActuatorClientProperties props;

    public RemoteActuatorSupport(ActuatorClient client, ActuatorClientProperties props) {
        this.client = client;
        this.props = props;
    }

    public ActuatorClient client() {
        return client;
    }

    /** Effective base URL: explicit per-call value wins over configuration. */
    public String resolveBase(String actuatorUrl) {
        if (actuatorUrl != null && !actuatorUrl.isBlank()) {
            return actuatorUrl.trim();
        }
        return props.getBaseUrl();
    }

    /**
     * Tolerant GET: 404 and transport failures (timeouts, connection resets)
     * yield {@link Optional#empty()}; auth failures still propagate so callers
     * can surface credential problems instead of silently reporting "missing".
     */
    public Optional<JsonNode> get(String base, String path) {
        try {
            return client.getJsonIfPresent(base, path);
        } catch (ActuatorFetchException e) {
            if (e.isAuthFailure()) {
                throw e;
            }
            return Optional.empty();
        }
    }

    /** GET a metric endpoint with an optional tag filter, e.g. tag=area:heap. */
    public Optional<JsonNode> metric(String base, String name, String tagKey, String tagValue) {
        String path = "/metrics/" + name;
        if (tagKey != null && !tagKey.isBlank() && tagValue != null) {
            String encoded = URLEncoder.encode(tagKey, StandardCharsets.UTF_8) + ":"
                    + URLEncoder.encode(tagValue, StandardCharsets.UTF_8);
            path += "?tag=" + encoded;
        }
        return get(base, path);
    }

    /**
     * Fetches a JSON endpoint tolerating 404s. Returns empty on 404, rethrows
     * auth failures and transport errors so callers can report them clearly.
     */
    public Optional<JsonNode> tolerantGet(String base, String path) {
        try {
            return client.getJsonIfPresent(base, path);
        } catch (ActuatorFetchException e) {
            if (e.isAuthFailure()) {
                throw e;
            }
            return Optional.empty();
        }
    }

    public boolean isAuthFailure(Throwable t) {
        return t instanceof ActuatorFetchException e && e.isAuthFailure();
    }
}
