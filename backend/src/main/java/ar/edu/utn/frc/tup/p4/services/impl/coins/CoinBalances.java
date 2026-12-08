package ar.edu.utn.frc.tup.p4.services.impl.coins;

import java.math.BigDecimal;

/** Limits of a coin balance shared by the coins services that credit an account. */
final class CoinBalances {

    /** Largest balance the DECIMAL(12,2) of the ledger and the account can hold. */
    static final BigDecimal MAX = new BigDecimal("9999999999.99");

    private CoinBalances() {
    }
}
