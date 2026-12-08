package ar.edu.utn.frc.tup.p4.dtos.challenges;

import java.util.List;

/**
 * A CHALLENGE_RESULT_RECTIFIED whose revision or total of coins is invalid, refused before
 * touching the database with the reason INVALID_PAYLOAD. Only a broken identity goes to the DLT.
 * @param eventId identifier of the event, used for idempotency and as correlationId
 * @param producer service that sent it, registered with the idempotency
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param challengeId id_attempt of Motor
 * @param resultRevision the revision, or null if it could not be read
 * @param invalidFields names of the invalid fields, as Motor sends them
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeRectificationRejectionCommand(String eventId, String producer, String studentId,
                                                    String courseId, String challengeId, Integer resultRevision,
                                                    List<String> invalidFields) implements ClosureIdentity {

    /** Defensive copy of the list of fields. */
    public ChallengeRectificationRejectionCommand {
        invalidFields = List.copyOf(invalidFields);
    }
}
