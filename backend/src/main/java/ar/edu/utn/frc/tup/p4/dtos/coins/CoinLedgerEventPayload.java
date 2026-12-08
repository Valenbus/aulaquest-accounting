package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Coins ledger entry payload, serialized as JSON into the outbox. Mirrors
 * the persisted entry plus the account identity consumers need. JSON names
 * follow accounting-modelo.md: courseId and totalBalance.
 * @param accountId internal account identifier
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier, published as courseId
 * @param ledgerEntryId persisted entry identifier
 * @param amount signed amount of the entry
 * @param balanceAfter total balance right after the entry, published as totalBalance
 * @param movementType movement type of the entry
 * @param sourceReferenceId business reference of the entry
 * @param description audit note or reversal reason
 * @param createdDatetime instant when the entry was persisted
 */
@SuppressWarnings("PMD.CommentSize") // required @param tags exceed 6 lines
public record CoinLedgerEventPayload(UUID accountId, String studentId,
                                     @JsonProperty("course_id") String courseCohortId, UUID ledgerEntryId,
                                     BigDecimal amount, @JsonProperty("total_balance") BigDecimal balanceAfter,
                                     CoinMovementType movementType, String sourceReferenceId, String description,
                                     Instant createdDatetime) {
}
