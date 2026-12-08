package ar.edu.utn.frc.tup.p4.repositories.accounts;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Ledger movements of a cohort, net of their reversals, for a whole window or for one day.
 * @param day day of the movements, null for a whole window
 * @param coinsEarned challenge credits minus the credits reversed
 * @param coinsSpent debits minus the debits reversed, as a positive amount
 * @param livesLost challenge losses minus the losses reversed
 */
public record CohortLedgerTotals(LocalDate day, BigDecimal coinsEarned, BigDecimal coinsSpent, long livesLost) {
}
