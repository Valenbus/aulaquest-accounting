package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldDeactivationAdapter;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldEventWriter;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Coin-hold pieces that person 1's account deactivation needs, always on.
 * Deliberately independent of app.holds.commands.enabled (CoinHoldsConfiguration):
 * deactivating an account must release its coin holds even while Market's
 * commands are still off.
 */
@Configuration
public class CoinHoldReservationsConfiguration {

    /** UTC time source for the release instant. */
    private final Clock clock = Clock.systemUTC();

    /**
     * Outbox writer of the coin hold events that do not answer a command.
     * @param outbox person 8's outbox
     * @param mapper JSON serializer
     * @return the event writer
     */
    @Bean
    public CoinHoldEventWriter coinHoldEventWriter(OutboxEventPort outbox, ObjectMapper mapper) {
        return new CoinHoldEventWriter(outbox, mapper);
    }

    /**
     * Person 1's port to release the coin holds of an account being deactivated.
     * @param holds coin_holds persistence
     * @param events outbox writer of the coin hold events
     * @param auditLogger common audit writer
     * @return the port implementation
     */
    @Bean
    public AccountCoinReservationsPort accountCoinReservationsPort(CoinHoldRepository holds,
                                                                   CoinHoldEventWriter events,
                                                                   AuditLogger auditLogger) {
        return new CoinHoldDeactivationAdapter(holds, events, clock, auditLogger);
    }
}
