package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Payload of LIQUIDATION_ADJUSTMENT_REJECTED: the rectification of an attempt was refused and
 * nothing changed.
 * @param correlationId eventId of the CHALLENGE_RESULT_RECTIFIED
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param attemptId id_attempt of Motor
 * @param resultRevision revision of the event, absent if it could not be read
 * @param reason why it was refused, 64 characters or less
 * @param invalidFields only with INVALID_PAYLOAD
 */
@SuppressWarnings("PMD.CommentSize")
public record LiquidationAdjustmentRejectedPayload(String correlationId, String studentId, String courseId,
                                                   String attemptId,
                                                   @JsonInclude(JsonInclude.Include.NON_NULL)
                                                   Integer resultRevision, String reason,
                                                   @JsonInclude(JsonInclude.Include.NON_EMPTY)
                                                   List<String> invalidFields) {
}
