package ai.toolkit.mcp.actuator;

import java.net.http.HttpRequest;

/**
 * Hard read-only enforcement at the HTTP layer.
 *
 * Every request issued by the toolkit passes through {@link #requireReadOnly}
 * immediately before dispatch. Anything that is not a GET is rejected with a
 * {@link ReadOnlyViolationException} — there is no code path that can issue a
 * POST/PUT/PATCH/DELETE against an Actuator endpoint.
 */
public final class ReadOnlyHttpGuard {

    private ReadOnlyHttpGuard() {
    }

    public static final String METHOD_GET = "GET";

    public static void requireReadOnly(HttpRequest request) {
        String method = request.method();
        if (!METHOD_GET.equals(method)) {
            throw new ReadOnlyViolationException(
                    "Read-only violation: method " + method + " is not permitted against "
                            + request.uri() + ". Only GET requests are allowed.");
        }
    }
}
