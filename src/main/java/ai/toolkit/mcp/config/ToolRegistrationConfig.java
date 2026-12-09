package ai.toolkit.mcp.config;

import ai.toolkit.mcp.tool.AnalyzeCachePerformanceTool;
import ai.toolkit.mcp.tool.AnalyzeRecentLogsTool;
import ai.toolkit.mcp.tool.AnalyzeStartupAndBeansTool;
import ai.toolkit.mcp.tool.AnalyzeThreadDumpTool;
import ai.toolkit.mcp.tool.AuditProdConfigTool;
import ai.toolkit.mcp.tool.CompareInstancesTool;
import ai.toolkit.mcp.tool.DatabaseSchemaTool;
import ai.toolkit.mcp.tool.DetectConfigDriftTool;
import ai.toolkit.mcp.tool.DiagnoseDbPoolTool;
import ai.toolkit.mcp.tool.DiagnoseIncidentTool;
import ai.toolkit.mcp.tool.EndpointMetricsTool;
import ai.toolkit.mcp.tool.ExplainQueryPlanTool;
import ai.toolkit.mcp.tool.GetTraceByIdTool;
import ai.toolkit.mcp.tool.RunDiagnosticWorkflowTool;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers every {@code @Tool}-annotated diagnostic bean as an MCP tool via
 * {@link MethodToolCallbackProvider}. Without this provider the MCP server
 * exposes an empty tools/list — the annotations alone are not enough.
 */
@Configuration
public class ToolRegistrationConfig {

    @Bean
    public ToolCallbackProvider diagnosticToolProvider(
            AnalyzeRecentLogsTool analyzeRecentLogsTool,
            AnalyzeThreadDumpTool analyzeThreadDumpTool,
            AnalyzeCachePerformanceTool analyzeCachePerformanceTool,
            DatabaseSchemaTool databaseSchemaTool,
            DetectConfigDriftTool detectConfigDriftTool,
            EndpointMetricsTool endpointMetricsTool,
            ExplainQueryPlanTool explainQueryPlanTool,
            GetTraceByIdTool getTraceByIdTool,
            RunDiagnosticWorkflowTool runDiagnosticWorkflowTool,
            DiagnoseIncidentTool diagnoseIncidentTool,
            DiagnoseDbPoolTool diagnoseDbPoolTool,
            AuditProdConfigTool auditProdConfigTool,
            AnalyzeStartupAndBeansTool analyzeStartupAndBeansTool,
            CompareInstancesTool compareInstancesTool) {

        return MethodToolCallbackProvider.builder()
                .toolObjects(
                        analyzeRecentLogsTool,
                        analyzeThreadDumpTool,
                        analyzeCachePerformanceTool,
                        databaseSchemaTool,
                        detectConfigDriftTool,
                        endpointMetricsTool,
                        explainQueryPlanTool,
                        getTraceByIdTool,
                        runDiagnosticWorkflowTool,
                        diagnoseIncidentTool,
                        diagnoseDbPoolTool,
                        auditProdConfigTool,
                        analyzeStartupAndBeansTool,
                        compareInstancesTool)
                .build();
    }
}
