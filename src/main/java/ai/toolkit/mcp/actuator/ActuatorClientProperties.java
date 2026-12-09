package ai.toolkit.mcp.actuator;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Configuration for the remote Spring Boot Actuator target.
 *
 * Bindable via Spring relaxed binding, e.g. environment variables
 * {@code TOOLKIT_ACTUATOR_BEARER_TOKEN=...}, {@code APP_PACKAGE=com.example},
 * or CLI flags translated by {@code ToolkitCli}.
 */
@ConfigurationProperties(prefix = "toolkit.actuator")
public class ActuatorClientProperties {

    /** Base URL of the target Actuator endpoint, e.g. http://localhost:8080/actuator */
    private String baseUrl = "http://localhost:8080/actuator";

    /** Bearer token sent as {@code Authorization: Bearer <token>} when set. */
    private String bearerToken;

    /** Basic auth username; used together with {@link #password}. */
    private String username;

    /** Basic auth password. */
    private String password;

    /** Extra headers (for API gateways, mTLS proxies, etc.). Keys/values are case-preserved. */
    private Map<String, String> headers = new LinkedHashMap<>();

    /** HTTP connect timeout. Default 5s. */
    private Duration connectTimeout = Duration.ofSeconds(5);

    /** HTTP request (read) timeout. Default 15s. */
    private Duration readTimeout = Duration.ofSeconds(15);

    /**
     * Application package prefix used to highlight application frames in thread
     * dumps. When blank, the base package is auto-detected from the dump itself.
     */
    private String appPackage;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getBearerToken() {
        return bearerToken;
    }

    public void setBearerToken(String bearerToken) {
        this.bearerToken = bearerToken;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public Map<String, String> getHeaders() {
        return headers;
    }

    public void setHeaders(Map<String, String> headers) {
        this.headers = headers;
    }

    public Duration getConnectTimeout() {
        return connectTimeout;
    }

    public void setConnectTimeout(Duration connectTimeout) {
        this.connectTimeout = connectTimeout;
    }

    public Duration getReadTimeout() {
        return readTimeout;
    }

    public void setReadTimeout(Duration readTimeout) {
        this.readTimeout = readTimeout;
    }

    public String getAppPackage() {
        return appPackage;
    }

    public void setAppPackage(String appPackage) {
        this.appPackage = appPackage;
    }

    /** Whether any explicit target URL was configured (vs. the default). */
    public boolean hasExplicitTarget() {
        return baseUrl != null && !baseUrl.isBlank() && !"http://localhost:8080/actuator".equals(baseUrl);
    }
}
