package ar.edu.utn.frc.tup.p4.repositories.accounts;

import java.math.BigDecimal;

/**
 * Stored counters of every account of one cohort, summed in one query.
 * @param total every account, active and inactive
 * @param active active accounts
 * @param totalBalance sum of totalBalance of every account
 * @param reservedBalance sum of reservedBalance of every account (zero in inactive ones)
 * @param activeTotalBalance sum of totalBalance of the active accounts
 * @param activeWithoutLives active accounts with currentLives = 0
 * @param activeCurrentLives sum of currentLives of the active accounts
 */
public record CohortAccountTotals(long total, long active, BigDecimal totalBalance, BigDecimal reservedBalance,
                                  BigDecimal activeTotalBalance, long activeWithoutLives,
                                  long activeCurrentLives) {
}
