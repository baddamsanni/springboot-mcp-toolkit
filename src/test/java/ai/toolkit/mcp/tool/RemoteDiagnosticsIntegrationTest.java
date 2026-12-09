package ai.toolkit.mcp.tool;

import ai.toolkit.mcp.McpToolkitApplication;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Live integration test: the remote diagnostic tools run against THIS app's
 * own Actuator endpoint (all endpoints exposed in test config).
 */
@SpringBootTest(classes = McpToolkitApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RemoteDiagnosticsIntegrationTest {

    @LocalServerPort
    int port;

    @Autowired
    DiagnoseIncidentTool diagnoseIncidentTool;

    @Autowired
    DiagnoseDbPoolTool diagnoseDbPoolTool;

    @Autowired
    AuditProdConfigTool auditProdConfigTool;

    @Autowired
    AnalyzeStartupAndBeansTool analyzeStartupAndBeansTool;

    @Autowired
    AnalyzeThreadDumpTool analyzeThreadDumpTool;

    @Autowired
    CompareInstancesTool compareInstancesTool;

    private String actuator() {
        return "http://localhost:" + port + "/actuator";
    }

    @Test
    void diagnoseIncidentAgainstLiveActuator() {
        DiagnoseIncidentTool.IncidentReport r = diagnoseIncidentTool.diagnoseIncident(actuator());
        assertThat(r.target).isEqualTo(actuator());
        assertThat(r.healthStatus).isEqualTo("UP");
        assertThat(r.metrics).containsKey("heapUsedMb");
        assertThat(r.metrics).containsKey("hikari");
        assertThat(r.findings).isNotNull();
        // The test app exposes every endpoint — nothing should be "missing"
        assertThat(r.missingEndpoints).doesNotContain("health", "metrics", "threaddump", "env", "beans");
    }

    @Test
    void diagnoseDbPoolAgainstLiveActuator() {
        DiagnoseDbPoolTool.DbPoolReport r = diagnoseDbPoolTool.diagnoseDbPool(actuator());
        assertThat(r.pools).isNotEmpty();
        assertThat(r.pools.get(0).max).isNotNull();
    }

    @Test
    void auditProdConfigScrubsSecrets() throws Exception {
        AuditProdConfigTool.ProdConfigReport r = auditProdConfigTool.auditProdConfig(actuator());
        assertThat(r.propertyCount).isGreaterThan(0);
        // No secret value may appear anywhere in the serialized report
        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(r);
        assertThat(json).doesNotContain("test-secret-password");
        for (AuditProdConfigTool.Finding f : r.findings) {
            assertThat(String.valueOf(f.value)).doesNotContain("test-secret-password");
        }
    }

    @Test
    void analyzeStartupAndBeansAgainstLiveActuator() {
        AnalyzeStartupAndBeansTool.StartupBeansReport r = analyzeStartupAndBeansTool.analyzeStartupAndBeans(actuator());
        assertThat(r.totalBeans).isGreaterThan(0);
        assertThat(r.beansPerContext).isNotEmpty();
    }

    @Test
    void analyzeThreadDumpRemoteMode() {
        Object result = analyzeThreadDumpTool.analyzeThreadDump("remote", actuator(), "ai.toolkit.mcp", null);
        assertThat(result).isInstanceOf(ai.toolkit.mcp.analysis.ThreadDumpJsonAnalyzer.Report.class);
        ai.toolkit.mcp.analysis.ThreadDumpJsonAnalyzer.Report r =
                (ai.toolkit.mcp.analysis.ThreadDumpJsonAnalyzer.Report) result;
        assertThat(r.totalThreads).isGreaterThan(0);
        assertThat(r.detectedAppPackage).isEqualTo("ai.toolkit.mcp");
    }

    @Test
    void compareInstancesAgainstItself() {
        CompareInstancesTool.InstanceDiffReport r =
                compareInstancesTool.compareInstances(actuator(), actuator());
        assertThat(r.healthDiffers).isFalse();
        // Live counters (requests, cpu, threads) legitimately drift between two scrapes;
        // health and env must be identical.
        assertThat(r.metricDeltas).isNotNull();
        // ${random.uuid} in the test datasource URL re-resolves on every /env read,
        // so spring.datasource.url is the only env property allowed to differ.
        assertThat(r.envAdded).isEmpty();
        assertThat(r.envRemoved).isEmpty();
        assertThat(r.envChanged).allSatisfy(e ->
                assertThat(e.key).isEqualTo("spring.datasource.url"));
    }
}
