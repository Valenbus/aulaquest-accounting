package ar.edu.utn.frc.tup.p4.dtos.lives;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Lives of one student in one cohort, for the Roadmap gate (acta 3.1). Both
 * values are stored in the account and reported as they are. freeLives does
 * not travel: the subtraction belongs to whoever decides with it.
 * @param currentLives lives the student has now, never negative
 * @param reservedLives lives held by pending life holds, never negative
 */
public record LivesAvailabilityResponse(
        @JsonProperty("current_lives") int currentLives,
        @JsonProperty("reserved_lives") int reservedLives) {
}
