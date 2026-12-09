package ai.toolkit.mcp.actuator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class SecretScrubberTest {

    private final SecretScrubber scrubber = new SecretScrubber();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void sensitiveKeysAreRedacted() throws Exception {
        String json = """
                {
                  "password": "hunter2",
                  "spring.datasource.password": "jdbc-secret",
                  "nested": {"apiKey": "sk-123", "safe": "visible"},
                  "list": [{"token": "abc"}, {"ok": 1}]
                }
                """;
        JsonNode out = scrubber.scrub(mapper.readTree(json));
        assertThat(out.get("password").asText()).isEqualTo(SecretScrubber.REDACTED);
        assertThat(out.get("spring.datasource.password").asText()).isEqualTo(SecretScrubber.REDACTED);
        assertThat(out.get("nested").get("apiKey").asText()).isEqualTo(SecretScrubber.REDACTED);
        assertThat(out.get("nested").get("safe").asText()).isEqualTo("visible");
        assertThat(out.get("list").get(0).get("token").asText()).isEqualTo(SecretScrubber.REDACTED);
        assertThat(out.get("list").get(1).get("ok").asInt()).isEqualTo(1);
    }

    @Test
    void jwtBearerAndBasicTokensAreRedactedInValues() {
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJVadQssw5c";
        String text = "auth header was Bearer abcdef1234567890 and token=" + jwt;
        String out = scrubber.scrubText(text);
        assertThat(out).doesNotContain("abcdef1234567890").doesNotContain(jwt);
        assertThat(out).contains("token=[REDACTED]");
    }

    @Test
    void jdbcAndUrlCredentialsAreRedacted() {
        String jdbc = "jdbc:postgresql://db.internal:5432/app?user=admin&password=s3cr3t&ssl=true";
        String out = scrubber.scrubText(jdbc);
        assertThat(out).doesNotContain("s3cr3t").doesNotContain("password=s3cr3t");
        assertThat(out).contains("password=[REDACTED]");

        String urlCreds = "https://user:p4ssw0rd@example.com/api";
        String out2 = scrubber.scrubText(urlCreds);
        assertThat(out2).doesNotContain("p4ssw0rd");
        assertThat(out2).contains("https://");
    }

    @Test
    void envPropertyValuesWithSecretsAreRedacted() throws Exception {
        // Simulates /actuator/env propertySources payload
        String json = """
                {"propertySources":[{"name":"applicationConfig","properties":{
                  "spring.datasource.password":{"value":"Sup3rSecret!"},
                  "spring.datasource.url":{"value":"jdbc:h2:mem:x"},
                  "app.jwt-secret":{"value":"eyJhbGciOiJIUzI1NiJ9.payload.sig"},
                  "app.api-key":{"value":"bk_live_secret"}
                }}]}
                """;
        JsonNode out = scrubber.scrub(mapper.readTree(json));
        JsonNode props = out.get("propertySources").get(0).get("properties");
        // Sensitive keys are replaced wholesale (the {"value": ...} object becomes "[REDACTED]")
        assertThat(props.get("spring.datasource.password").asText()).isEqualTo(SecretScrubber.REDACTED);
        assertThat(props.get("app.jwt-secret").asText()).isEqualTo(SecretScrubber.REDACTED);
        assertThat(props.get("app.api-key").asText()).isEqualTo(SecretScrubber.REDACTED);
        // Non-sensitive properties keep their structure
        assertThat(props.get("spring.datasource.url").get("value").asText()).contains("jdbc:h2");
    }

    @Test
    void nonJsonFallsBackToRegexScrubbing() {
        String raw = "password=foo123 Bearer tok_abc123XYZ";
        String out = scrubber.scrubJsonPayload(raw, mapper);
        assertThat(out).doesNotContain("foo123").doesNotContain("tok_abc123XYZ");
    }
}
