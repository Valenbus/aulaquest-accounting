package ar.edu.utn.frc.tup.p4.dtos.accounts;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

/**
 * Full account state projection. Zero balances and inactive accounts remain readable.
 * @param availableBalance derived totalBalance minus reservedBalance, without clamping
 * @param totalBalance exact balance, possibly negative after reversal
 * @param reservedBalance reserved coins
 * @param currentLives current lives
 * @param maxLives effective PAR-12 maximum, read from configuration and never stored per account
 * @param reservedLives reserved lives
 * @param totalLivesLost historical lost lives
 * @param isActive activity flag
 */
public record AccountStateResponse(
        @JsonProperty("available_balance") BigDecimal availableBalance,
        @JsonProperty("total_balance") BigDecimal totalBalance,
        @JsonProperty("reserved_balance") BigDecimal reservedBalance,
        @JsonProperty("current_lives") int currentLives,
        @JsonProperty("max_lives") int maxLives,
        @JsonProperty("reserved_lives") int reservedLives,
        @JsonProperty("total_lives_lost") int totalLivesLost,
        @JsonProperty("is_active") boolean isActive) {
}
