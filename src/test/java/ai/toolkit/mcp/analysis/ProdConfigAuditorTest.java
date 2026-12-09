package ai.toolkit.mcp.analysis;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProdConfigAuditorTest {

    private final ProdConfigAuditor auditor = new ProdConfigAuditor();

    private Map<String, String> props(String... kv) {
        Map<String, String> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    @Test
    void flagsDangerousDdlAuto() {
        List<ProdConfigAuditor.Finding> f = auditor.audit(props(
                "spring.jpa.hibernate.ddl-auto", "create-drop",
                "spring.profiles.active", "prod"));
        assertThat(f).anySatisfy(x -> {
            assertThat(x.rule).isEqualTo("ddl-auto-dangerous");
            assertThat(x.severity).isEqualTo("CRITICAL");
        });
    }

    @Test
    void safeDdlAutoNotFlagged() {
        List<ProdConfigAuditor.Finding> f = auditor.audit(props(
                "spring.jpa.hibernate.ddl-auto", "validate",
                "spring.profiles.active", "prod",
                "management.endpoints.web.exposure.include", "health,info,metrics"));
        assertThat(f).noneMatch(x -> x.rule.equals("ddl-auto-dangerous"));
        assertThat(f).noneMatch(x -> x.rule.equals("actuator-overexposed"));
    }

    @Test
    void flagsShowSqlAndWildcardExposure() {
        List<ProdConfigAuditor.Finding> f = auditor.audit(props(
                "spring.jpa.show-sql", "true",
                "management.endpoints.web.exposure.include", "*",
                "spring.profiles.active", "prod"));
        assertThat(f).anySatisfy(x -> assertThat(x.rule).isEqualTo("jpa-show-sql"));
        assertThat(f).anySatisfy(x -> assertThat(x.rule).isEqualTo("actuator-overexposed"));
    }

    @Test
    void flagsDevtoolsMissingProfileUnboundedCache() {
        List<ProdConfigAuditor.Finding> f = auditor.audit(props(
                "spring.devtools.restart.enabled", "true",
                "spring.cache.type", "simple"));
        assertThat(f).anySatisfy(x -> assertThat(x.rule).isEqualTo("devtools-active"));
        assertThat(f).anySatisfy(x -> assertThat(x.rule).isEqualTo("no-active-profile"));
        assertThat(f).anySatisfy(x -> assertThat(x.rule).isEqualTo("unbounded-cache"));
    }

    @Test
    void findingsSortedBySeverity() {
        List<ProdConfigAuditor.Finding> f = auditor.audit(props(
                "spring.jpa.show-sql", "true",
                "spring.jpa.hibernate.ddl-auto", "update",
                "debug", "true"));
        assertThat(f.get(0).severity).isEqualTo("CRITICAL");
        assertThat(f.get(f.size() - 1).severity).isIn("LOW", "INFO");
    }

    @Test
    void emptyPropertiesProduceInfoFinding() {
        List<ProdConfigAuditor.Finding> f = auditor.audit(Map.of());
        assertThat(f).hasSize(1);
        assertThat(f.get(0).rule).isEqualTo("env-unavailable");
    }
}
