package ar.edu.utn.frc.tup.p4.repositories.accounts;

import java.math.BigDecimal;

/**
 * Account-only state projection; no ledger or inventory queries.
 * @param totalBalance exact total coins
 * @param reservedBalance reserved coins
 * @param currentLives current lives
 * @param reservedLives reserved lives
 * @param totalLivesLost lost lives
 * @param active activity flag
 */
public record AccountValues(BigDecimal totalBalance, BigDecimal reservedBalance, int currentLives,
                            int reservedLives, int totalLivesLost, boolean active) {
}
