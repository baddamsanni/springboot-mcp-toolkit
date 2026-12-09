package ai.toolkit.mcp.cli;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Runs the {@code --doctor} diagnostic when {@code toolkit.doctor=true}.
 * Prints the report to stdout and exits with the report's exit code
 * (0 = healthy, 1 = reachable but problems, 2 = unreachable).
 */
@Component
@Order(Integer.MIN_VALUE)
public class DoctorRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DoctorRunner.class);

    private final DoctorService doctorService;
    private final ApplicationContext context;

    @Value("${toolkit.doctor:false}")
    private boolean doctorEnabled;

    public DoctorRunner(DoctorService doctorService, ApplicationContext context) {
        this.doctorService = doctorService;
        this.context = context;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!doctorEnabled) {
            return;
        }
        DoctorService.DoctorReport report;
        try {
            report = doctorService.run();
        } catch (Exception e) {
            log.error("Doctor check failed", e);
            System.out.println("springboot-mcp-toolkit --doctor\n================================\n"
                    + "Doctor check failed: " + e.getMessage());
            System.exit(2);
            return;
        }
        System.out.println(DoctorService.render(report));
        int code = report.exitCode;
        // Shut down the context cleanly, then exit — doctor never serves MCP.
        int exitCode = SpringApplication.exit(context, () -> code);
        System.exit(exitCode);
    }
}
