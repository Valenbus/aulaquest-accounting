package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;

/**
 * What the Challenge Engine says about one attempt. Wrappers on purpose:
 * a missing field is null, never a false that could release a hold.
 * @param attemptId id of the attempt, as asked
 * @param found whether the engine knows the attempt
 * @param status engine status as text
 * @param closed true only for COMPLETED and FAILED
 * @param closureReason why it closed, may be null
 * @param completedAt when it closed, may be null
 * @param closureEventPublished Kafka confirmed the closure event, or null
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
@JsonIgnoreProperties(ignoreUnknown = true)
public record EngineAttemptStatus(
        @JsonProperty("attempt_id") String attemptId,
        Boolean found,
        String status,
        Boolean closed,
        @JsonProperty("closure_reason") String closureReason,
        @JsonProperty("completed_at") Instant completedAt,
        @JsonProperty("closure_event_published") Boolean closureEventPublished) {
}
