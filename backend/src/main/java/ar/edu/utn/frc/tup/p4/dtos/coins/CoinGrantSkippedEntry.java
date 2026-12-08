package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * One student who stayed out of the operation.
 * @param studentId the student
 * @param reason why
 */
public record CoinGrantSkippedEntry(
        @JsonProperty("student_id") String studentId,
        CoinGrantSkipReason reason) {
}
