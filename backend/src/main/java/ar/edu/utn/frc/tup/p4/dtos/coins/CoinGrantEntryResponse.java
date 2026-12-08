package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.UUID;

/**
 * One student of a manual grant: one ledger entry of {@code MANUAL_GRANT_CREDIT} or
 * {@code MANUAL_GRANT_DEBIT}. Whether it was voided is not stored on the entry, which is
 * immutable: it is the reversal entry that points at it, if any.
 * @param ledgerEntryId the entry
 * @param grantId the operation; the same for every student of it
 * @param courseId cohort of the account
 * @param studentId student of the account
 * @param operation CREDIT or DEBIT
 * @param amount signed: positive credits, negative debits
 * @param concept the predefined concept, or OTHER for a text of the person
 * @param conceptLabel the text the student sees
 * @param reason the text of the person, only with OTHER
 * @param requestedBy person who made the grant
 * @param requestedByRole role it was made with
 * @param createdDatetime when it was made
 * @param voided whether a reversal entry points at it
 * @param voidedDatetime when it was voided, null while in force
 * @param voidedBy who voided it, null while in force
 * @param voidEntryId the reversal entry, null while in force
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CoinGrantEntryResponse(
        @JsonProperty("ledger_entry_id") UUID ledgerEntryId,
        @JsonProperty("grant_id") String grantId,
        @JsonProperty("course_id") String courseId,
        @JsonProperty("student_id") String studentId,
        CoinGrantOperation operation,
        BigDecimal amount,
        CoinGrantConcept concept,
        @JsonProperty("concept_label") String conceptLabel,
        String reason,
        @JsonProperty("requested_by") UUID requestedBy,
        @JsonProperty("requested_by_role") ActorRole requestedByRole,
        @JsonProperty("created_datetime") Instant createdDatetime,
        boolean voided,
        @JsonProperty("voided_datetime") Instant voidedDatetime,
        @JsonProperty("voided_by") UUID voidedBy,
        @JsonProperty("void_entry_id") UUID voidEntryId) {

    /** Decimals of a coin amount, as in the ledger column. */
    private static final int AMOUNT_SCALE = 2;

    /**
     * Keeps the amount with the two decimals of the ledger: the answer kept for a retry is read back
     * as a double and would otherwise answer 50.0 where the first answer said 50.00.
     */
    @SuppressWarnings("PMD.UnusedAssignment") // the compact constructor assigns the component
    public CoinGrantEntryResponse {
        amount = withLedgerScale(amount);
    }

    private static BigDecimal withLedgerScale(BigDecimal value) {
        return value == null ? value : value.setScale(AMOUNT_SCALE, RoundingMode.UNNECESSARY);
    }
}
