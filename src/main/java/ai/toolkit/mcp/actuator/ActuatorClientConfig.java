package ai.toolkit.mcp.actuator;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(ActuatorClientProperties.class)
public class ActuatorClientConfig {

    @Bean
    public SecretScrubber secretScrubber() {
        return new SecretScrubber();
    }

    @Bean
    public ActuatorClient actuatorClient(ActuatorClientProperties properties,
                                         SecretScrubber scrubber,
                                         ObjectMapper objectMapper) {
        return new ActuatorClient(properties, scrubber, objectMapper);
    }
}
