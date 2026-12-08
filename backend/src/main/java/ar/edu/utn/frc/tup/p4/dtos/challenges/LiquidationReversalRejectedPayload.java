package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Payload of LIQUIDATION_REVERSAL_REJECTED: the reversal of a settled attempt was refused and
 * nothing changed.
 * @param correlationId eventId of the CHALLENGE_REVERSED
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param attemptId id_attempt of Motor
 * @param reason why it was refused, 64 characters or less
 */
@SuppressWarnings("PMD.CommentSize")
public record LiquidationReversalRejectedPayload(String correlationId, String studentId, String courseId,
                                                 String attemptId, String reason) {
}
