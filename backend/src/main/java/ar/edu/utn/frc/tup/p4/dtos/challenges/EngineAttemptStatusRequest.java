package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * Body of the batch query of attempt status sent to the Challenge Engine.
 * @param attemptIds attempt ids to ask about, between 1 and 100
 */
public record EngineAttemptStatusRequest(@JsonProperty("attempt_ids") List<String> attemptIds) {
}
