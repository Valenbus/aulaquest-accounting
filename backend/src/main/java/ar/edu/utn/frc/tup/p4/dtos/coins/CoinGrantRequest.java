package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Body of {@code POST .../coin-grants}. The person decides the amount; Accounting only validates
 * and records it.
 * @param grantId client-generated id of the operation, the same on every retry
 * @param operation CREDIT when absent, DEBIT only if the configuration turns it on
 * @param amount positive amount per student, within the DECIMAL(12,2) of the ledger
 * @param concept predefined reason, or OTHER
 * @param reason text of the person, only with a concept that asks for it; in the ledger and in the
 *        event as written, never truncated
 * @param target how the recipients are chosen
 * @param studentIds recipients of SINGLE and SELECTED, absent with ALL_ACTIVE; at most
 *        {@link #MAX_STUDENT_IDS}, whatever app.coins.grant.max-students says
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CoinGrantRequest(
        @NotNull @JsonProperty("grant_id") UUID grantId,
        CoinGrantOperation operation,
        @NotNull @Positive @Digits(integer = CoinGrantRequest.AMOUNT_INTEGER_DIGITS, fraction = 2) BigDecimal amount,
        @NotNull CoinGrantConcept concept,
        @Size(max = CoinGrantRequest.REASON_MAX_LENGTH) String reason,
        @NotNull CoinGrantTarget target,
        @Size(max = CoinGrantRequest.MAX_STUDENT_IDS) @JsonProperty("student_ids") List<String> studentIds) {

    /** Integer digits of the DECIMAL(12,2) of the ledger. */
    public static final int AMOUNT_INTEGER_DIGITS = 10;
    /** Width of coins_ledgers.description. */
    public static final int REASON_MAX_LENGTH = 100;
    /**
     * Longest list one request can carry. It only bounds the body, since every listed student
     * locks an account inside one transaction: the business limit is app.coins.grant.max-students,
     * empty by default, and stays the one that answers TOO_MANY_STUDENTS below this size.
     */
    public static final int MAX_STUDENT_IDS = 1000;

    /** Fills in what a request may leave out. */
    public CoinGrantRequest {
        if (operation == null) {
            operation = CoinGrantOperation.CREDIT;
        }
        if (studentIds == null) {
            studentIds = List.of();
        }
    }
}
