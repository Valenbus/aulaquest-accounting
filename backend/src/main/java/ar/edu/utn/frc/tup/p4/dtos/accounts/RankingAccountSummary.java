package ar.edu.utn.frc.tup.p4.dtos.accounts;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Ranking input, without positions, balances or inventory.
 * @param studentId external student identifier
 * @param totalLivesLost historical lost lives
 * @param neverLostALife true exactly when totalLivesLost is zero
 */
public record RankingAccountSummary(
        @JsonProperty("student_id") String studentId,
        @JsonProperty("total_lives_lost") int totalLivesLost,
        @JsonProperty("never_lost_a_life") boolean neverLostALife) {
}
