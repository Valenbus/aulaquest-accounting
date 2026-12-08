package ar.edu.utn.frc.tup.p4.services.coins;

import java.math.BigDecimal;

/** The limit an administrator sets for coins moved by hand, read from Backoffice. */
@FunctionalInterface
public interface CoinGrantLimits {

    /**
     * Limit per student and adjustment, in the organization in progress.
     * @return the limit in force, inclusive
     */
    BigDecimal maxAmount();
}
