package ar.edu.utn.frc.tup.p4.dtos.accounts;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;

/**
 * The row of another student, expanded in the ranking (acta Roadmap 3.6). No
 * identifier in the body: the caller already knows whose row it opened.
 * @param totalBalance exact total coins, not the available ones; may be negative
 * @param currentLives lives the student has now
 * @param totalLivesLost historical lost lives, which never goes down
 * @param neverLostALife true exactly when totalLivesLost is zero
 */
public record AccountPublicDetail(
        @JsonProperty("total_balance") BigDecimal totalBalance,
        @JsonProperty("current_lives") int currentLives,
        @JsonProperty("total_lives_lost") int totalLivesLost,
        @JsonProperty("never_lost_a_life") boolean neverLostALife) {
}
