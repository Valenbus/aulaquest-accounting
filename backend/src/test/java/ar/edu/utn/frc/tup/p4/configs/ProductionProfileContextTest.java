package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.controllers.accounts.AccountController;
import ar.edu.utn.frc.tup.p4.controllers.audit.AuditTrailController;
import ar.edu.utn.frc.tup.p4.controllers.coinholds.CoinHoldCommandController;
import ar.edu.utn.frc.tup.p4.controllers.coins.CoinGrantController;
import ar.edu.utn.frc.tup.p4.controllers.inventory.InventoryQueryController;
import ar.edu.utn.frc.tup.p4.controllers.lives.LivesHistoryController;
import ar.edu.utn.frc.tup.p4.listeners.messaging.InboundEventsListener;
import ar.edu.utn.frc.tup.p4.services.impl.audit.AuditRetentionJob;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Levanta el contexto completo con la configuracion de produccion: el
 * application.properties y el application-prod.properties de src/main/resources, no
 * el application.properties de los tests, que los tapa en el classpath (#530, ARQ-06).
 *
 * <p>Ocho flags valen distinto en prod que en la base, asi que el resto de la suite
 * prueba otro grafo de beans. Este test confirma que el de prod arranca y que estan
 * los beans que solo existen en prod.</p>
 *
 * <p>Lo unico que difiere de prod es la infraestructura que el test no tiene: la base
 * es el MySQL de Testcontainers, Eureka queda apagado, los listeners de Kafka existen
 * pero no arrancan (no hay broker) y los jobs no se programan, para que no corran
 * contra la base compartida. DirtiesContext cierra el contexto al terminar.</p>
 */
@ActiveProfiles("prod")
@TestPropertySource(properties = {
        "spring.config.location=file:src/main/resources/",
        "SPRING_DATASOURCE_URL=jdbc:mysql://overridden-by-testcontainers/accounting",
        "SPRING_DATASOURCE_USERNAME=overridden-by-testcontainers",
        "SPRING_DATASOURCE_PASSWORD=overridden-by-testcontainers",
        "EUREKA_URL=http://localhost:8761/eureka/",
        "KAFKA_SERVERS=localhost:9094",
        "eureka.client.enabled=false",
        "spring.kafka.listener.auto-startup=false",
        "accounting.messaging.scheduling-enabled=false",
        "spring.flyway.enabled=false"
})
@DirtiesContext
class ProductionProfileContextTest extends AbstractMySqlIntegrationTest {

    @Autowired
    private ApplicationContext context;

    @Test
    void theProductionContextStartsWithTheBeansOnlyProductionHas() {
        List<Class<?>> productionOnly = List.of(AccountController.class, LivesHistoryController.class,
                AuditTrailController.class, AuditRetentionJob.class, InventoryQueryController.class,
                CoinGrantController.class, InboundEventsListener.class, CoinHoldCommandController.class);

        for (Class<?> type : productionOnly) {
            assertEquals(1, context.getBeanNamesForType(type).length, type.getSimpleName() + " in prod");
        }
    }
}
