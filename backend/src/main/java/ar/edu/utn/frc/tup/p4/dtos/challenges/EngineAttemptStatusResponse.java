package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

/**
 * Answer of the batch query: one row per requested id, in the same order.
 * @param attempts the rows
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record EngineAttemptStatusResponse(List<EngineAttemptStatus> attempts) {
}
