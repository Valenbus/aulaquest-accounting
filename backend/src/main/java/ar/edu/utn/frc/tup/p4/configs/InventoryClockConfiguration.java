package ar.edu.utn.frc.tup.p4.configs;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Time source of the inventory writers (tpi-accounting#447): the validity of a
 * time based item is judged against it. A bean, so a test can fix the time.
 * The other configurations keep their own private clock; none asks for this
 * bean, and it steps aside if the context already defines one.
 */
@Configuration
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true")
public class InventoryClockConfiguration {

    /**
     * UTC system clock.
     * @return the clock the inventory services read "now" from
     */
    @Bean
    @ConditionalOnMissingBean(Clock.class)
    public Clock inventoryClock() {
        return Clock.systemUTC();
    }
}
