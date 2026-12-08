package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Challenge reservations for Motor, off until
 * app.challenges.reservations.enabled=true. The orchestrator runs over life
 * holds and the inventory writer, each behind its own flag: turning this one
 * on without them stops the startup with a message naming the missing flag.
 */
@Configuration
@ConditionalOnProperty(name = "app.challenges.reservations.enabled", havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // one @param per argument of the bean
public class ChallengeReservationsConfiguration {

    /**
     * Reservation orchestrator.
     * @param accounts person 1's account access
     * @param settlements registry of closures, read before the hold
     * @param lifeHolds person 6's life holds (app.lifeholds.enabled)
     * @param inventory person 5's inventory writer (app.inventory.writer.enabled)
     * @param metrics count of each reservation (accounting.challenges.reservations)
     * @return the reservation service
     */
    @Bean
    public ChallengeReservationService challengeReservationService(AccountAccessService accounts,
                                                                   ChallengeSettlementService settlements,
                                                                   ObjectProvider<LifeHoldTransactionService> lifeHolds,
                                                                   ObjectProvider<InventoryItemService> inventory,
                                                                   ChallengeReservationMetrics metrics) {
        LifeHoldTransactionService holds = required(lifeHolds, "app.lifeholds.enabled");
        InventoryItemService items = required(inventory, "app.inventory.writer.enabled");
        return new ChallengeReservationServiceImpl(accounts, settlements, holds, items, metrics);
    }

    private static <T> T required(ObjectProvider<T> provider, String flag) {
        T bean = provider.getIfAvailable();
        if (bean == null) {
            throw new IllegalStateException("app.challenges.reservations.enabled=true requires " + flag + "=true");
        }
        return bean;
    }
}
