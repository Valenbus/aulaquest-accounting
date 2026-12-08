package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

/**
 * Coins of the cohort. {@code earned} and {@code spent} come from the ledger, inside the
 * window and net of their reversals; without a window, {@code earned - spent} equals
 * {@code inCirculation}. Reserved coins are not spent: a hold can still be released.
 * @param earned challenge credits minus the credits reversed
 * @param spent purchase and collective debits minus the debits reversed, as a positive amount
 * @param inCirculation sum of totalBalance of every account, now
 * @param reserved sum of reservedBalance (PENDING holds), now
 * @param averagePerStudent totalBalance average of the active accounts, null without any
 */
public record EconomyCoinsSummary(
        BigDecimal earned,
        BigDecimal spent,
        @JsonProperty("in_circulation") BigDecimal inCirculation,
        BigDecimal reserved,
        @JsonProperty("average_per_student") BigDecimal averagePerStudent) {
}
