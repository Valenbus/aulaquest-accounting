package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;

/**
 * TTL expiration of coin holds, on with app.holds.expiration.enabled=true.
 * Deliberately independent of app.holds.commands.enabled (CoinHoldsConfiguration):
 * it only needs the accounts, coin_holds and the CoinHoldEventWriter that
 * CoinHoldReservationsConfiguration always registers.
 */
@Configuration
@ConditionalOnProperty(name = "app.holds.expiration.enabled", havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class CoinHoldExpirationConfiguration {

    /** UTC time source of the expiration cut and instant. */
    private final Clock clock = Clock.systemUTC();

    /**
     * Expiration of one coin hold.
     * @param accounts person 1's account access
     * @param holds coin_holds persistence
     * @param events outbox writer of the coin hold events
     * @param auditLogger common audit writer
     * @return the expiration service
     */
    @Bean
    public CoinHoldExpirationService coinHoldExpirationService(AccountAccessService accounts,
                                                               CoinHoldRepository holds,
                                                               CoinHoldEventWriter events,
                                                               AuditLogger auditLogger) {
        return new CoinHoldExpirationServiceImpl(accounts, holds, events, clock, auditLogger);
    }

    /**
     * Job that releases the holds whose TTL passed, every
     * app.holds.expiration-delay milliseconds.
     * @param transactionManager platform transaction manager
     * @param coinHolds expiration of one coin hold
     * @param holds coin_holds persistence
     * @param batchSize holds per run
     * @param metrics coin hold metrics
     * @return the job
     */
    @Bean
    public CoinHoldExpirationScheduler coinHoldExpirationScheduler(
            PlatformTransactionManager transactionManager, CoinHoldExpirationService coinHolds,
            CoinHoldRepository holds, @Value("${app.holds.expiration-batch-size:100}") int batchSize,
            CoinHoldMetrics metrics) {
        TransactionTemplate perHold = new TransactionTemplate(transactionManager);
        // Each hold in its own transaction, even inside another one.
        perHold.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // lockById reads before FOR UPDATE: in REPEATABLE READ it
        // could miss a commit made while waiting (false CRITICAL, PR #55).
        perHold.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return new CoinHoldExpirationScheduler(perHold, coinHolds, holds, clock, batchSize, metrics);
    }
}
