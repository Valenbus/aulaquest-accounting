package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Read projection of one coins ledger entry, with its reversal relationship
 * resolved in a single query (no per-row lookup).
 * @param id ledger entry identifier
 * @param amount signed amount; a reversal flips the original sign
 * @param balanceAfter account balance right after this entry
 * @param movementType type of the movement
 * @param sourceReferenceId business reference preserved by a reversal
 * @param description optional note, mandatory reason for reversals
 * @param createdDatetime instant when the entry was persisted
 * @param reversionOfId original entry of a reversal, null otherwise
 * @param reversedByEntryId entry that reversed this one, null otherwise
 */
@SuppressWarnings("PMD.CommentSize") // required @param tags exceed 6 lines
public record LedgerEntryView(
        UUID id,
        BigDecimal amount,
        @JsonProperty("balance_after") BigDecimal balanceAfter,
        @JsonProperty("movement_type") CoinMovementType movementType,
        @JsonProperty("source_reference_id") String sourceReferenceId,
        String description,
        @JsonProperty("created_datetime") Instant createdDatetime,
        @JsonProperty("reversion_of_id") UUID reversionOfId,
        @JsonProperty("reversed_by_entry_id") UUID reversedByEntryId) {
}
