package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldQueryServiceImpl;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Coin-hold reads, on with app.holds.queries.enabled. Independent of
 * app.holds.commands.enabled, so Market can reconcile even if the commands
 * are turned off.
 */
@Configuration
@ConditionalOnProperty(name = "app.holds.queries.enabled", havingValue = "true")
public class CoinHoldQueryConfiguration {

    /**
     * Coin-hold reads.
     * @param holds coin_holds persistence
     * @param identity verified identity built from the gateway headers
     * @param accounts account access, to resolve the accountId
     * @param audit writer of the audit line
     * @return the query service
     */
    @Bean
    public CoinHoldQueryService coinHoldQueryService(CoinHoldRepository holds, CoinsIdentityProvider identity,
                                                     AccountAccessService accounts, AuditLogger audit) {
        return new CoinHoldQueryServiceImpl(holds, identity, accounts, audit);
    }
}
