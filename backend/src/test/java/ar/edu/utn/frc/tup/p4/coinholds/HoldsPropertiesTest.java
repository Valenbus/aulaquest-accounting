package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.validation.autoconfigure.ValidationAutoConfiguration;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/** The direct purchase TTL and the TTL cap (#278) are mandatory configuration: no value in code. */
class HoldsPropertiesTest {

    /** The collective cap, so each test fails only for the value it is about. */
    private static final String COLLECTIVE_CAP = "app.holds.collective-max-ttl-seconds=5443200";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class,
                    ValidationAutoConfiguration.class))
            .withUserConfiguration(PropertiesOnly.class);

    @Test
    void missingTtlStopsTheStartup() {
        runner.run(context -> assertThat(context).hasFailed());
    }

    @Test
    void nonPositiveTtlStopsTheStartup() {
        runner.withPropertyValues("app.holds.direct-purchase-ttl-seconds=0", "app.holds.auction-max-ttl-seconds=1382400",
                        COLLECTIVE_CAP)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void configuredTtlIsBound() {
        runner.withPropertyValues("app.holds.direct-purchase-ttl-seconds=300", "app.holds.auction-max-ttl-seconds=1382400",
                        COLLECTIVE_CAP)
                .run(context -> {
                    assertThat(context.getBean(HoldsProperties.class).directPurchaseTtlSeconds()).isEqualTo(300L);
                    assertThat(context.getBean(HoldsProperties.class).auctionMaxTtlSeconds()).isEqualTo(1_382_400L);
                    assertThat(context.getBean(HoldsProperties.class).collectiveMaxTtlSeconds())
                            .isEqualTo(5_443_200L);
                });
    }

    // #310: the collective cap is mandatory too, like the auction one.
    @Test
    void missingCollectiveTtlCapStopsTheStartup() {
        runner.withPropertyValues("app.holds.direct-purchase-ttl-seconds=300", "app.holds.auction-max-ttl-seconds=1382400")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void nonPositiveCollectiveTtlCapStopsTheStartup() {
        runner.withPropertyValues("app.holds.direct-purchase-ttl-seconds=300", "app.holds.auction-max-ttl-seconds=1382400",
                        "app.holds.collective-max-ttl-seconds=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void missingTtlCapStopsTheStartup() {
        runner.withPropertyValues("app.holds.direct-purchase-ttl-seconds=300", COLLECTIVE_CAP)
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void nonPositiveTtlCapStopsTheStartup() {
        runner.withPropertyValues("app.holds.direct-purchase-ttl-seconds=300", "app.holds.auction-max-ttl-seconds=0",
                        COLLECTIVE_CAP)
                .run(context -> assertThat(context).hasFailed());
    }

    @Configuration
    @EnableConfigurationProperties(HoldsProperties.class)
    static class PropertiesOnly {
    }
}
