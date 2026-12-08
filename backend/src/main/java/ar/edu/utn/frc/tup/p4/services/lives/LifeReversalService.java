package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ReversalLifeOutcome;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import java.util.Optional;
import java.util.UUID;

/**
 * Reverses the life movement that a settled attempt left in an account (CHALLENGE_REVERSED):
 * the life lost by a disapproval, or the life given by an approved recovery. It joins the
 * transaction of the caller (MANDATORY) and never opens its own; the caller already locked the
 * account and wrote the idempotency.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface LifeReversalService {

    /**
     * Finds the entry that the attempt left in the lives ledger of the account.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return the CHALLENGE_DEDUCT or CHALLENGE_RECOVERY_CREDIT entry, or empty if the attempt
     *         moved no lives
     */
    Optional<LivesLedgerEntryEntity> findAttemptEntry(UUID accountId, String challengeId);

    /**
     * Tells whether the entry already has a compensating entry, with a locking read. Read only:
     * the rectification of an attempt uses it to refuse an attempt that was reversed.
     * @param original entry of the attempt, from {@link #findAttemptEntry}
     * @return true if it was reversed
     */
    boolean isReversed(LivesLedgerEntryEntity original);

    /**
     * Reverses the entry with a compensating LIFE_REVERSAL. A lost life comes back as long as
     * the maximum of PAR-12 allows it: the entry is truncated there and may be zero, because
     * lives have a hard cap that coins do not. totalLivesLost goes down by one anyway, so the
     * tie-break of the ranking forgets the loss. A recovered life is taken back in full, unless
     * that would leave currentLives below reservedLives.
     * @param accountId account of the attempt, already locked and active
     * @param original entry to reverse, from {@link #findAttemptEntry}
     * @param actorId who asked for the reversal
     * @param actorRole role with which they asked
     * @param reason mandatory reason, at most 100 characters
     * @return the compensating entry
     * @throws ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException when
     *         the entry was already reversed
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lives.LivesReversalBlockedByPendingHoldsException
     *         when taking a life back would leave a pending hold uncovered
     */
    LivesLedgerEntryEntity reverseAttemptEntry(UUID accountId, LivesLedgerEntryEntity original, UUID actorId,
                                               ActorRole actorRole, String reason);

    /**
     * Tells whether the attempt already has a life reversal, with or without an original entry.
     * Read only: the rectification of an attempt uses it to refuse an attempt that was reversed.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return true if the attempt was reversed in lives
     */
    boolean isAttemptReversed(UUID accountId, String challengeId);

    /**
     * Reverses the net life movement of the attempt, as its state says. A recovery that
     * left no entry gets a LIFE_REVERSAL without original.
     * @param accountId locked, active account of the attempt
     * @param challengeId id_attempt of Motor
     * @param state life state of the attempt now
     * @param actorId who asked
     * @param actorRole role of the actor
     * @param reason mandatory reason
     * @return true if a life was reversed
     */
    boolean reverseAttemptLife(UUID accountId, String challengeId, AttemptState state, UUID actorId,
                               ActorRole actorRole, String reason);

    /**
     * Inspects the reversal ledger entry written for the attempt to report the exact signed
     * life delta and reversal reason.
     * @param accountId account of the attempt
     * @param challengeId id_attempt of Motor
     * @param state life state of the attempt before the reversal
     * @return the reversal life outcome if available
     */
    default Optional<ReversalLifeOutcome> findReversalLifeOutcome(
            UUID accountId, String challengeId, AttemptState state) {
        return Optional.empty();
    }
}
