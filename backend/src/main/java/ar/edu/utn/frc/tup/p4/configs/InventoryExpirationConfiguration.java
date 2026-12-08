package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryExpirationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryExpirationService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

/**
 * Expiry of time based items (tpi-accounting#447), on with
 * app.inventory.expiration.enabled=true inside app.inventory.writer.enabled=true,
 * like the rest of the inventory writers. It reads the clock of the inventory.
 */
@Configuration
@ConditionalOnProperty(name = {"app.inventory.writer.enabled", "app.inventory.expiration.enabled"},
        havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class InventoryExpirationConfiguration {

    /**
     * Expiry of one item.
     * @param accounts person 1's account access
     * @param items inventory persistence
     * @param transitions item ledger
     * @param outbox outbox of the inventory events
     * @param objectMapper common mapper, it writes snake_case
     * @param auditLogger common audit writer
     * @param clock time source of the inventory
     * @return the expiry service
     */
    @Bean
    public InventoryExpirationService inventoryExpirationService(AccountAccessService accounts,
                                                                 InventoryItemRepository items,
                                                                 InventoryItemTransitionService transitions,
                                                                 OutboxEventPort outbox,
                                                                 ObjectMapper objectMapper,
                                                                 AuditLogger auditLogger, Clock clock) {
        return new InventoryExpirationServiceImpl(accounts, items, transitions, outbox, objectMapper,
                auditLogger, clock);
    }

    /**
     * Job that ends the items whose time passed, every app.inventory.expiration-delay
     * milliseconds.
     * @param transactionManager platform transaction manager
     * @param expiration expiry of one item
     * @param items inventory persistence
     * @param clock time source of the inventory
     * @param batchSize items per run
     * @param metrics inventory metrics
     * @return the job
     */
    @Bean
    public InventoryExpirationScheduler inventoryExpirationScheduler(
            PlatformTransactionManager transactionManager, InventoryExpirationService expiration,
            InventoryItemRepository items, Clock clock,
            @Value("${app.inventory.expiration-batch-size:100}") int batchSize, InventoryMetrics metrics) {
        TransactionTemplate perItem = new TransactionTemplate(transactionManager);
        // Each item in its own transaction, even inside another one.
        perItem.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // The item is read before its FOR UPDATE: in REPEATABLE READ it could miss a
        // commit made while waiting for the lock of the account.
        perItem.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return new InventoryExpirationScheduler(perItem, expiration, items, clock, batchSize, metrics);
    }
}
