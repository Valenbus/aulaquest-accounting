package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Totals of one student in one cohort, for the history panel of the staff economy screen
 * (docs/plan-paginacion-servidor.md, P3): the panel reads them here and pages the movements, instead
 * of reading every movement of the course to add them up. The ledger sums follow the cohort
 * summary: a reversal counts on the side of the entry it reverses. Balances and lives are now,
 * whatever the window.
 * @param courseId external cohort identifier
 * @param studentId external student identifier
 * @param generatedAt when the totals were read
 * @param from inclusive window lower bound, null when open
 * @param to exclusive window upper bound, null when open
 * @param active whether the account is active
 * @param totalBalance coins of the account now
 * @param reservedBalance coins held by pending holds now
 * @param availableBalance total minus reserved
 * @param coinsEarned coins earned inside the window
 * @param coinsSpent coins spent inside the window, as a positive number
 * @param livesLost lives lost inside the window, net of the losses given back
 * @param currentLives lives now
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record StudentEconomySummaryResponse(
        @JsonProperty("course_id") String courseId,
        @JsonProperty("student_id") String studentId,
        @JsonProperty("generated_at") Instant generatedAt,
        Instant from,
        Instant to,
        boolean active,
        @JsonProperty("total_balance") BigDecimal totalBalance,
        @JsonProperty("reserved_balance") BigDecimal reservedBalance,
        @JsonProperty("available_balance") BigDecimal availableBalance,
        @JsonProperty("coins_earned") BigDecimal coinsEarned,
        @JsonProperty("coins_spent") BigDecimal coinsSpent,
        @JsonProperty("lives_lost") long livesLost,
        @JsonProperty("current_lives") int currentLives) {
}
