package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldDeactivationAdapter;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldQueryServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.lifeholds.LifeHoldTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Life holds (person 6), off until app.lifeholds.enabled=true.
 * Turning it on requires a real bean for every collaborator; a missing one
 * stops the application at startup, so no double is ever silently active.
 */
@Configuration
@ConditionalOnProperty(name = "app.lifeholds.enabled", havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class LifeHoldsConfiguration {

    /** Single UTC time source shared by every life hold component. */
    private final Clock clock = Clock.systemUTC();

    /**
     * Life hold transitions.
     * @param accounts person 1's account access
     * @param holds life_holds persistence
     * @param inventory person 5's inventory (app.inventory.writer.enabled)
     * @param events outbox writer of the life hold events
     * @param livesLedger person 3's lives ledger writer (app.lives.writer.enabled)
     * @return the transaction service
     */
    @Bean
    public LifeHoldTransactionService lifeHoldTransactionService(AccountAccessService accounts,
                                                                 LifeHoldRepository holds,
                                                                 InventoryItemService inventory,
                                                                 LifeHoldEventWriter events,
                                                                 LivesLedgerWriteService livesLedger) {
        return new LifeHoldTransactionServiceImpl(accounts, holds, inventory, events, livesLedger, clock);
    }

    /**
     * Life hold reads, for the contingency lookup.
     * @param holds life_holds persistence
     * @param accounts account access of the current organization
     * @return the query service
     */
    @Bean
    public LifeHoldQueryService lifeHoldQueryService(LifeHoldRepository holds, AccountAccessService accounts) {
        return new LifeHoldQueryServiceImpl(holds, accounts);
    }

    /**
     * Outbox writer of the life hold events.
     * @param outbox person 8's outbox
     * @param mapper JSON serializer
     * @return the event writer
     */
    @Bean
    public LifeHoldEventWriter lifeHoldEventWriter(OutboxEventPort outbox, ObjectMapper mapper) {
        return new LifeHoldEventWriter(outbox, mapper);
    }

    /**
     * Person 1's port to release the life holds of an account being deactivated.
     * @param holds life_holds persistence
     * @param events outbox writer of the life hold events
     * @param auditLogger common audit writer
     * @return the port implementation
     */
    @Bean
    public AccountLifeReservationsPort accountLifeReservationsPort(LifeHoldRepository holds,
                                                                   LifeHoldEventWriter events,
                                                                   AuditLogger auditLogger) {
        return new LifeHoldDeactivationAdapter(holds, events, clock, auditLogger);
    }
}
