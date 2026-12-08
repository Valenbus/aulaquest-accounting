package ar.edu.utn.frc.tup.p4.configs;

import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Stops a production start whose platform addresses resolved to blank (#252).
 * A missing variable already fails its placeholder, but one present and empty
 * resolves to "" and would leave the service alive but isolated.
 */
@Component
@Profile("prod")
@RequiredArgsConstructor
public class ProductionEnvironmentGuard implements InitializingBean {

    /** Addresses that production must take from a non-blank variable. */
    static final List<String> REQUIRED_ADDRESSES = List.of(
            "eureka.client.service-url.defaultZone",
            "spring.kafka.bootstrap-servers",
            "spring.datasource.url");

    /** Resolved configuration of the running profile. */
    private final Environment environment;

    /**
     * Fails the start when a required address resolved to blank.
     * @throws IllegalStateException naming the first blank property
     */
    @Override
    public void afterPropertiesSet() {
        for (String key : REQUIRED_ADDRESSES) {
            String value = environment.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalStateException(key + " is blank in the prod profile: its environment "
                        + "variable is set but empty, so the service would start unreachable.");
            }
        }
    }
}
