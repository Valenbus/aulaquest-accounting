package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import java.math.BigDecimal;
import java.util.List;

/**
 * A CHALLENGE_RESULT_RECTIFIED as read by {@link ChallengeClosurePayloadReader}: the attempt, the
 * revision of its result and the coins it is worth now. A field that is invalid goes to
 * {@code invalidFields} and the event is refused with INVALID_PAYLOAD.
 * @param identity student, course and attempt of Motor
 * @param resultRevision revision of the result, null if it is invalid
 * @param status verdict after the rectification, null if invalid
 * @param targetCoins coins the attempt is worth now, null if invalid
 * @param invalidFields names of the invalid fields, in the order result_revision, status, target_coins
 */
@SuppressWarnings("PMD.CommentSize")
record ChallengeRectification(ChallengeClosurePayloadReader.Identity identity, Integer resultRevision,
                              AttemptStatus status, BigDecimal targetCoins, List<String> invalidFields) {

    // Defensive copy of the list of fields.
    ChallengeRectification {
        invalidFields = List.copyOf(invalidFields);
    }

    /**
     * Tells whether the event can be applied.
     * @return true when no field is invalid
     */
    boolean isValid() {
        return invalidFields.isEmpty();
    }
}
