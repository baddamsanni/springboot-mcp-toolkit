package ai.toolkit.mcp.actuator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Mandatory sanitizer applied to every payload fetched from a remote Actuator
 * endpoint before it reaches the LLM.
 *
 * Two layers:
 * 1. Key-based redaction — any JSON field whose name looks sensitive
 *    (password, secret, token, apikey, credential, ...) is replaced wholesale,
 *    even if the target app disabled Actuator masking.
 * 2. Value-based regex redaction — Bearer tokens, JWTs, Basic auth material,
 *    JDBC credentials and {@code key=value} secret patterns inside arbitrary
 *    strings are masked wherever they appear.
 */
public class SecretScrubber {

    public static final String REDACTED = "[REDACTED]";

    /**
     * {@code key=value} or {@code key:value} secret assignments inside free
     * text. The key name is preserved so operators can still see WHICH
     * property leaked; only the value is masked.
     */
    private static final Pattern KV_SECRET = Pattern.compile(
            "(?i)\\b(password|passwd|pwd|secret|token|api[-_]?key|apikey|access[-_]?key|"
                    + "private[-_]?key|client[-_]?secret|credential|authorization|"
                    + "auth[-_]?token|jwt|session[-_]?id|signing[-_]?key|"
                    + "encryption[-_]?key)\\s*[=:]\\s*([^&;\\s,\"']+)");

    /** credentials embedded in URLs: scheme://user:pass@host */
    private static final Pattern URL_CREDENTIAL = Pattern.compile(
            "(?i)([a-z][a-z0-9+.-]*://)[^/@\\s:]+:[^/@\\s]+@");

    /** Whole-token patterns replaced entirely. */
    private static final List<Pattern> TOKEN_PATTERNS = List.of(
            // JWT: three base64url segments, first always starts with eyJ
            Pattern.compile("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]*"),
            // Bearer <token>
            Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._~+/=-]{8,}"),
            // Basic <base64>
            Pattern.compile("(?i)basic\\s+[A-Za-z0-9+/=]{8,}"),
            // PEM private key blocks
            Pattern.compile("-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----"),
            // AWS access key id
            Pattern.compile("\\bAKIA[0-9A-Z]{16}\\b")
    );

    public boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String n = key.toLowerCase(Locale.ROOT).replace("-", "").replace("_", "");
        return n.contains("password") || n.contains("passwd") || n.contains("pwd")
                || n.contains("secret") || n.contains("token") || n.contains("apikey")
                || n.contains("credential") || n.contains("authorization")
                || n.contains("jwt") || n.contains("cookie") || n.contains("sessionid")
                || n.contains("privatekey") || n.contains("accesskey")
                || n.contains("signingkey") || n.contains("encryptionkey")
                || n.contains("sasl") || n.contains("vcap");
    }

    /**
     * Returns a deep copy of {@code node} with every sensitive value redacted.
     * Non-container/non-text nodes are returned as-is.
     */
    public JsonNode scrub(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isObject()) {
            ObjectNode copy = JsonNodeFactory.instance.objectNode();
            node.fields().forEachRemaining(entry -> {
                if (isSensitiveKey(entry.getKey())) {
                    copy.set(entry.getKey(), TextNode.valueOf(REDACTED));
                } else {
                    copy.set(entry.getKey(), scrub(entry.getValue()));
                }
            });
            return copy;
        }
        if (node.isArray()) {
            ArrayNode copy = JsonNodeFactory.instance.arrayNode();
            for (JsonNode child : node) {
                copy.add(scrub(child));
            }
            return copy;
        }
        if (node.isTextual()) {
            return TextNode.valueOf(scrubText(node.asText()));
        }
        return node;
    }

    /**
     * Regex-level scrubbing for arbitrary text payloads (JSON strings, log
     * excerpts, headers). Safe to apply on top of already-scrubbed JSON.
     */
    public String scrubText(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        // 1. key=value / key:value secrets — preserve the key, mask the value
        String out = KV_SECRET.matcher(text).replaceAll(m -> m.group(1) + "=[REDACTED]");
        // 2. scheme://user:pass@host — keep scheme, mask credentials
        out = URL_CREDENTIAL.matcher(out).replaceAll(m -> m.group(1) + REDACTED + "@");
        // 3. whole-token patterns (JWT, Bearer, Basic, PEM, AWS keys)
        for (Pattern pattern : TOKEN_PATTERNS) {
            out = pattern.matcher(out).replaceAll(REDACTED);
        }
        return out;
    }

    /** Convenience: scrubs a JSON string payload and returns the scrubbed JSON string. */
    public String scrubJsonPayload(String rawJson, com.fasterxml.jackson.databind.ObjectMapper mapper) {
        try {
            JsonNode parsed = mapper.readTree(rawJson);
            return mapper.writeValueAsString(scrub(parsed));
        } catch (Exception e) {
            // Not valid JSON — fall back to regex-only scrubbing
            return scrubText(rawJson);
        }
    }
}
