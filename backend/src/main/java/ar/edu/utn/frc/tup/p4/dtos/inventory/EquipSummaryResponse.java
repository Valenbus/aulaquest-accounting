package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

/**
 * Lives, available coins and items of a student, for Roadmap. Lives and balance
 * are read from the account at query time, never recalculated or cached here.
 * @param currentLives lives the student has now
 * @param reservedLives lives held by pending life holds
 * @param availableBalance total coins minus the reserved ones; derived on the
 *                         spot, never stored, and not clamped (zero or negative)
 * @param items the items of the account, in any state
 */
@SuppressWarnings("PMD.CommentSize")
public record EquipSummaryResponse(
        @JsonProperty("current_lives") int currentLives,
        @JsonProperty("reserved_lives") int reservedLives,
        @JsonProperty("available_balance") BigDecimal availableBalance,
        List<EquipSummaryItem> items) {
}
