package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * A closure of Motor (CHALLENGE_COMPLETED, CHALLENGE_ABORTED or CHALLENGE_RESULT_RECTIFIED)
 * that ran out of retries on a technical failure and is answered with TECHNICAL_FAILURE. Nothing
 * was written: the transaction of the attempt was rolled back each time.
 * <p>The answer does not register the eventId: Motor sends a closure again with the same one.
 * @param eventId eventId of the closure, which goes out as correlationId
 * @param producer service that sent it
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param challengeId id_attempt of Motor
 * @param resultRevision revision of a rectification, or null if it is not one or could not be read
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeTechnicalFailureCommand(String eventId, String producer, String studentId,
                                               String courseId, String challengeId,
                                               Integer resultRevision) implements ClosureIdentity {
}
