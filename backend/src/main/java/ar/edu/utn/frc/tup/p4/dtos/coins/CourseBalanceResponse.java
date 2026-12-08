package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

/**
 * Coins of one account of the cohort, for the panel that moves coins by hand: who can receive a
 * grant and how much may be debited.
 * @param studentId student of the account
 * @param status ACTIVE or INACTIVE
 * @param totalBalance coins of the account
 * @param availableBalance total minus reserved, computed when answering
 * @param reservedBalance coins held by pending holds
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CourseBalanceResponse(
        @JsonProperty("student_id") String studentId,
        CourseBalanceStatus status,
        @JsonProperty("total_balance") BigDecimal totalBalance,
        @JsonProperty("available_balance") BigDecimal availableBalance,
        @JsonProperty("reserved_balance") BigDecimal reservedBalance) {
}
