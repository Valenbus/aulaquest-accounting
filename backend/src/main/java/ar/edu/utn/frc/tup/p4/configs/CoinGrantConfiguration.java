package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Binds the configuration of coins moved by hand only while the feature is on. */
@Configuration
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
@EnableConfigurationProperties(CoinGrantProperties.class)
public class CoinGrantConfiguration {
}
