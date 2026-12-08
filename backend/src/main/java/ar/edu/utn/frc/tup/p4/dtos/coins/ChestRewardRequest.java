package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Body of {@code POST .../chest-rewards}. The chest backend already validated
 * the win and resolved the amount; Accounting only records it.
 * @param studentId student who won (external id, CHAR(36) column)
 * @param attemptId unique chest attempt: it credits once
 * @param amount positive amount, within the DECIMAL(12,2) of the ledger
 */
public record ChestRewardRequest(
        @NotBlank @Size(max = ChestRewardRequest.ID_MAX_LENGTH) @JsonProperty("student_id") String studentId,
        @NotNull @JsonProperty("attempt_id") UUID attemptId,
        @NotNull @Positive @Digits(integer = ChestRewardRequest.AMOUNT_INTEGER_DIGITS, fraction = 2) BigDecimal amount) {

    /** Width of the CHAR(36) column of the student id. */
    public static final int ID_MAX_LENGTH = 36;
    /** Integer digits of the DECIMAL(12,2) of the ledger. */
    public static final int AMOUNT_INTEGER_DIGITS = 10;
}
