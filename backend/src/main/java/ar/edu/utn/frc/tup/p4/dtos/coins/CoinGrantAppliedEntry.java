package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One student who received the movement.
 * @param studentId the student
 * @param ledgerEntryId entry written for the student
 * @param totalBalance balance right after that entry
 */
public record CoinGrantAppliedEntry(
        @JsonProperty("student_id") String studentId,
        @JsonProperty("ledger_entry_id") UUID ledgerEntryId,
        @JsonProperty("total_balance") BigDecimal totalBalance) {
}
