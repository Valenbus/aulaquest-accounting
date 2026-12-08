package ar.edu.utn.frc.tup.p4.dtos.challenges;

import java.math.BigDecimal;

/**
 * A CHALLENGE_RESULT_RECTIFIED ready to be applied: a professor corrected the grade of an
 * attempt that was already settled, and Motor reports how many coins the attempt is worth now.
 * @param eventId identifier of the event, used for idempotency and as correlationId
 * @param producer service that sent it, registered with the idempotency
 * @param studentId student that owns the attempt (external id of Cursos)
 * @param courseId course of the attempt (external id of Cursos)
 * @param challengeId attempt of Motor (its id_attempt)
 * @param resultRevision revision of the result, at least 1
 * @param targetCoins total coins the attempt is worth now, not negative
 * @param status verdict of the attempt after the rectification
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeRectificationCommand(String eventId, String producer, String studentId, String courseId,
                                            String challengeId, int resultRevision, BigDecimal targetCoins,
                                            AttemptStatus status) implements ClosureIdentity {
}
