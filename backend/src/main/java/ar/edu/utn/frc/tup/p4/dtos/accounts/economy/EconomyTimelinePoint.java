package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

/**
 * Ledger movements of one period, with the same rules as the summary.
 * @param period {@code 2026-10-21}, {@code 2026-W43} or {@code 2026-10}
 * @param coinsEarned challenge credits minus the credits reversed in the period
 * @param coinsSpent debits minus the debits reversed in the period, as a positive amount
 * @param livesLost challenge losses minus the losses reversed in the period
 */
public record EconomyTimelinePoint(
        String period,
        @JsonProperty("coins_earned") BigDecimal coinsEarned,
        @JsonProperty("coins_spent") BigDecimal coinsSpent,
        @JsonProperty("lives_lost") long livesLost) {
}
