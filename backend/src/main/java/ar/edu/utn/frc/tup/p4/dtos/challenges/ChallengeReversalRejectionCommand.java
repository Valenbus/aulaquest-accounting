package ar.edu.utn.frc.tup.p4.dtos.challenges;

import java.util.List;

/**
 * A CHALLENGE_REVERSED that cannot be applied and is refused before touching the database: the
 * actor, the reason or a field of the closure is wrong. Only a broken identity goes to the DLT.
 * @param eventId eventId of the CHALLENGE_REVERSED, used for idempotency and as correlationId
 * @param producer service that sent it, registered with the idempotency
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param challengeId id_attempt of Motor
 * @param reason why it is refused, one of the reasons of LIQUIDATION_REVERSAL_REJECTED
 * @param invalidFields names of the invalid fields of the closure, only for the audit line
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeReversalRejectionCommand(String eventId, String producer, String studentId,
                                                String courseId, String challengeId, String reason,
                                                List<String> invalidFields) implements ClosureIdentity {

    /** Defensive copy of the list of fields. */
    public ChallengeReversalRejectionCommand {
        invalidFields = List.copyOf(invalidFields);
    }
}
