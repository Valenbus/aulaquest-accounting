package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import java.time.Duration;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SCALE-06 against a real MySQL: a second instance on the same database does not start. */
class InstanceLockMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    @Autowired
    private DataSource dataSource;

    @Test
    @DisplayName("Con una instancia viva, la segunda no arranca; cuando la primera se apaga, la segunda si")
    void aSecondInstanceWaitsForTheFirst() throws Exception {
        InstanceLock first = new InstanceLock(dataSource, Duration.ofSeconds(6), new SimpleMeterRegistry());
        InstanceLock second = new InstanceLock(dataSource, Duration.ofSeconds(6), new SimpleMeterRegistry());
        try {
            first.afterPropertiesSet();
            assertTrue(first.held());

            assertThrows(IllegalStateException.class, second::afterPropertiesSet);

            first.destroy();
            InstanceLock third = new InstanceLock(dataSource, Duration.ofSeconds(6), new SimpleMeterRegistry());
            try {
                third.afterPropertiesSet();
                assertTrue(third.held());
            } finally {
                third.destroy();
            }
        } finally {
            first.destroy();
            second.destroy();
        }
    }
}
