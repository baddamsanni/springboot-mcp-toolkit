package ai.toolkit.mcp;

import ai.toolkit.mcp.cli.ToolkitCli;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.EnableAspectJAutoProxy;

import java.util.HashMap;
import java.util.Map;

@SpringBootApplication
@EnableAspectJAutoProxy
public class McpToolkitApplication {

    public static void main(String[] args) {
        ToolkitCli.CliOptions cli = ToolkitCli.parse(args);

        SpringApplication app = new SpringApplication(McpToolkitApplication.class);

        // CLI/env-derived properties (lowest precedence — explicit --spring.* args win)
        Map<String, Object> defaults = new HashMap<>(cli.toProperties());
        // Transport mode properties
        defaults.putAll(ToolkitCli.transportProperties(cli));
        // HTTP transport keeps the historical default port unless --port/MCP_PORT/--server.port says otherwise
        if (cli.transport == ToolkitCli.Transport.HTTP) {
            defaults.putIfAbsent("server.port", "8081");
        }
        // Server identity
        defaults.putIfAbsent("spring.ai.mcp.server.name", "springboot-mcp-toolkit");
        app.setDefaultProperties(defaults);

        app.run(args);
    }
}
