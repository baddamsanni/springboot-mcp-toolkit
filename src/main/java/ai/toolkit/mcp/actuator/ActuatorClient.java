package ai.toolkit.mcp.actuator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Optional;

/**
 * Read-only HTTP client for a remote Spring Boot Actuator endpoint.
 *
 * <p>By construction this class exposes only GET operations. Every request is
 * additionally validated by {@link ReadOnlyHttpGuard} immediately before
 * dispatch, so a POST/PUT/PATCH/DELETE can never reach the wire — not even
 * through reflection into the underlying {@link HttpClient}.
 *
 * <p>Every response body is passed through {@link SecretScrubber} before it is
 * parsed or returned, so secrets can never leak into an LLM context even if
 * the target application misconfigured Actuator masking.
 */
public class ActuatorClient {

    private final ActuatorClientProperties props;
    private final SecretScrubber scrubber;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;

    public ActuatorClient(ActuatorClientProperties props, SecretScrubber scrubber, ObjectMapper mapper) {
        this.props = props;
        this.scrubber = scrubber;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(props.getConnectTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    // ------------------------------------------------------------------
    // Public read API — GET only
    // ------------------------------------------------------------------

    /** GET {@code baseUrl + path} and return the scrubbed JSON body. */
    public JsonNode getJson(String path) {
        return getJson(resolve(props.getBaseUrl(), path), props.getBaseUrl());
    }

    /** GET an explicit Actuator base URL + path (used by compare_instances). */
    public JsonNode getJson(String baseUrl, String path) {
        String url = resolve(baseUrl, path);
        String body = get(url);
        if (body == null || body.isBlank()) {
            return mapper.createObjectNode();
        }
        try {
            JsonNode parsed = mapper.readTree(body);
            return scrubber.scrub(parsed);
        } catch (Exception e) {
            // Non-JSON payloads (e.g. plain-text endpoints) are still scrubbed
            return mapper.getNodeFactory().textNode(scrubber.scrubText(body));
        }
    }

    /**
     * GET and return {@link Optional#empty()} on 404 (endpoint not exposed)
     * instead of throwing. Other failures still propagate.
     */
    public Optional<JsonNode> getJsonIfPresent(String path) {
        try {
            return Optional.of(getJson(path));
        } catch (ActuatorFetchException e) {
            if (e.isNotFound()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    public Optional<JsonNode> getJsonIfPresent(String baseUrl, String path) {
        try {
            return Optional.of(getJson(baseUrl, path));
        } catch (ActuatorFetchException e) {
            if (e.isNotFound()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    /** GET and return the scrubbed raw response body (for non-JSON endpoints). */
    public String getText(String path) {
        String url = resolve(props.getBaseUrl(), path);
        String body = get(url);
        return body == null ? null : scrubber.scrubText(body);
    }

    /**
     * GET that parses the body regardless of HTTP status. Used for endpoints
     * like {@code /actuator/health} which return 503 WITH a valid JSON body
     * when the app is DOWN — the status payload is exactly what we need.
     * Transport errors still throw; empty bodies return {@link Optional#empty()}.
     */
    public Optional<JsonNode> getJsonLenient(String baseUrl, String path) {
        String url = resolve(baseUrl, path);
        HttpResponse<String> response = send(buildRequest(url));
        String body = response.body();
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        String scrubbed = scrubber.scrubText(body);
        try {
            return Optional.of(scrubber.scrub(mapper.readTree(scrubbed)));
        } catch (Exception e) {
            return Optional.of(mapper.getNodeFactory().textNode(scrubbed));
        }
    }

    /**
     * Low-level GET used by the doctor. Returns the raw (unscrubbed) response
     * body — callers that forward content to an LLM must scrub it first.
     *
     * @throws ActuatorFetchException on transport errors or non-2xx status
     */
    public HttpResponse<String> getRaw(String url) {
        HttpRequest request = buildRequest(url);
        return send(request);
    }

    /**
     * Performs the HTTP exchange. {@link ReadOnlyHttpGuard} runs here so that
     * EVERY request — including ones built through {@link #buildRequest} — is
     * verified as GET before hitting the network.
     */
    public HttpResponse<String> send(HttpRequest request) {
        ReadOnlyHttpGuard.requireReadOnly(request);
        try {
            return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (ReadOnlyViolationException e) {
            throw e;
        } catch (Exception e) {
            throw new ActuatorFetchException("Actuator request failed: " + request.uri(), e);
        }
    }

    /** Builds an authenticated GET request for {@code url}. */
    public HttpRequest buildRequest(String url) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(props.getReadTimeout())
                .GET()
                .header("Accept", "application/json, */*");
        applyAuth(builder);
        props.getHeaders().forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null) {
                builder.header(k.trim(), v);
            }
        });
        return builder.build();
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private String get(String url) {
        HttpResponse<String> response = send(buildRequest(url));
        int status = response.statusCode();
        if (status < 200 || status >= 300) {
            String snippet = response.body() != null && response.body().length() > 300
                    ? response.body().substring(0, 300) : response.body();
            throw new ActuatorFetchException(
                    "Actuator GET " + url + " returned HTTP " + status + ": " + snippet,
                    status, url, null);
        }
        String body = response.body();
        // Scrub at the raw-text level first so no unsanitized bytes are retained
        return scrubber.scrubText(body);
    }

    private void applyAuth(HttpRequest.Builder builder) {
        if (props.getBearerToken() != null && !props.getBearerToken().isBlank()) {
            builder.header("Authorization", "Bearer " + props.getBearerToken().trim());
        } else if (props.getUsername() != null && !props.getUsername().isBlank()) {
            String user = props.getUsername();
            String pass = props.getPassword() == null ? "" : props.getPassword();
            String encoded = Base64.getEncoder()
                    .encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8));
            builder.header("Authorization", "Basic " + encoded);
        }
    }

    /**
     * Joins a base Actuator URL with a relative path. Absolute http(s) paths
     * are used as-is; {@code baseUrl} may already end in {@code /actuator}.
     */
    static String resolve(String baseUrl, String path) {
        String trimmed = path == null ? "" : path.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimmed;
        }
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        if (trimmed.isEmpty()) {
            return base;
        }
        return base + (trimmed.startsWith("/") ? trimmed : "/" + trimmed);
    }

    /** Configured default base URL (may be the unconfigured default). */
    public String getBaseUrl() {
        return props.getBaseUrl();
    }

    public Duration getReadTimeout() {
        return props.getReadTimeout();
    }

    public ActuatorClientProperties getProperties() {
        return props;
    }
}
