package ar.edu.utn.frc.tup.p4.coinholds;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Market's hold commands ship turned on for the direct purchase (N1.1). The test properties shadow
 * the main ones, so the real default has to be read from the main file.
 */
class HoldCommandsDefaultFlagTest {

    @Test
    void theCommandsAreOnByDefaultInTheApplicationProperties() throws IOException {
        Properties main = mainProperties();

        assertThat(main.getProperty("app.holds.commands.enabled"))
                .as("with the flag off, Market's direct purchases are never reserved nor debited")
                .isEqualTo("true");
    }

    @Test
    void theDirectPurchaseTtlIsSetBecauseTheCommandsNeedItToStart() throws IOException {
        assertThat(mainProperties().getProperty("app.holds.direct-purchase-ttl-seconds"))
                .as("with the commands on and no TTL, the application does not start")
                .isNotBlank();
    }

    // #278: 16 days. Without it the commands do not start either.
    @Test
    void theTtlCapIsSetToSixteenDays() throws IOException {
        assertThat(mainProperties().getProperty("app.holds.auction-max-ttl-seconds"))
                .as("the TTL cap decided in #278")
                .isEqualTo("1382400");
    }

    // #310: a collective goal lasts up to two months, so it has its own cap of 63 days.
    @Test
    void theCollectiveTtlCapIsSetToSixtyThreeDays() throws IOException {
        assertThat(mainProperties().getProperty("app.holds.collective-max-ttl-seconds"))
                .as("the collective goal TTL cap decided in #310")
                .isEqualTo("5443200");
    }

    private static Properties mainProperties() throws IOException {
        Properties main = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
            main.load(in);
        }
        return main;
    }
}
