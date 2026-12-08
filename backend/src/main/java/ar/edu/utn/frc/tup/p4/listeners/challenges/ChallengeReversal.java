package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import java.util.UUID;

/**
 * A CHALLENGE_REVERSED as read by {@link ChallengeClosurePayloadReader}: the closure that Motor
 * repeats, the reason and who asked for it. When {@code rejection} is not null it is refused
 * before touching the database, with that reason.
 * @param closure the closure of the original CHALLENGE_COMPLETED, possibly with invalid fields
 * @param reason reason of the reversal as sent, null when it is not a text
 * @param requestedBy who asked, null when it is not a valid id
 * @param requestedByRole PROFESSOR or ADMIN, null when it is anything else
 * @param rejection reason of LIQUIDATION_REVERSAL_REJECTED when it cannot be applied, else null
 */
@SuppressWarnings("PMD.CommentSize")
record ChallengeReversal(ChallengeClosure closure, String reason, UUID requestedBy, ActorRole requestedByRole,
                         String rejection) {
}
