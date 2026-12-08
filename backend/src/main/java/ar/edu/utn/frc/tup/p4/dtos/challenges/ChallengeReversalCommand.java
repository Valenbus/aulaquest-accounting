package ar.edu.utn.frc.tup.p4.dtos.challenges;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import java.util.UUID;

/**
 * A CHALLENGE_REVERSED ready to be applied: the closure that Motor repeats (the one of the
 * original CHALLENGE_COMPLETED) and who asked for the reversal. It exists to keep the
 * parameters under the limit of Checkstyle; it adds no behavior.
 * @param closure the closure repeated by Motor; its eventId is the one of the CHALLENGE_REVERSED
 * @param reason why it was reversed; not blank and at most 100 characters
 * @param requestedBy teacher or administrator that asked, as Motor informs it
 * @param requestedByRole PROFESSOR or ADMIN
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeReversalCommand(ChallengeAttemptCommand closure, String reason, UUID requestedBy,
                                       ActorRole requestedByRole) {
}
