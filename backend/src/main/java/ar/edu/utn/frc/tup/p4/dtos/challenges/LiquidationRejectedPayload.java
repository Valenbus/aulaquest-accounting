package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Payload of LIQUIDATION_REJECTED: Motor's closure was refused.
 * @param correlationId eventId of the Motor closure
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param attemptId id_attempt of Motor
 * @param reason why it was refused
 * @param invalidFields only with INVALID_PAYLOAD
 */
@SuppressWarnings("PMD.CommentSize")
public record LiquidationRejectedPayload(String correlationId, String studentId, String courseId,
                                         String attemptId, String reason,
                                         @JsonInclude(JsonInclude.Include.NON_EMPTY)
                                         List<String> invalidFields) {
}
