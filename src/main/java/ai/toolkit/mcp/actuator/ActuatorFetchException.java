package ai.toolkit.mcp.actuator;

/**
 * Thrown when an Actuator request fails (network error, non-2xx response, or
 * timeout). Carries the path and HTTP status for diagnostic reporting.
 */
public class ActuatorFetchException extends RuntimeException {

    private final int statusCode;
    private final String path;

    public ActuatorFetchException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = -1;
        this.path = null;
    }

    public ActuatorFetchException(String message, int statusCode, String path, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.path = path;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getPath() {
        return path;
    }

    public boolean isAuthFailure() {
        return statusCode == 401 || statusCode == 403;
    }

    public boolean isNotFound() {
        return statusCode == 404;
    }
}
