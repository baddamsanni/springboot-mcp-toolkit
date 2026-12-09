package ai.toolkit.mcp.actuator;

/**
 * Thrown when code attempts to issue a non-GET request through the toolkit's
 * Actuator HTTP client. This should be unreachable in normal operation — it
 * exists as a hard fail-safe proving the client cannot mutate remote state.
 */
public class ReadOnlyViolationException extends RuntimeException {

    public ReadOnlyViolationException(String message) {
        super(message);
    }
}
