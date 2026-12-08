package ar.edu.utn.frc.tup.p4.services.lives;

import java.util.UUID;

/**
 * Moves the lives of an attempt whose verdict changed. Joins the transaction of the
 * orchestrator, which holds the lock of the account. Each method writes the ledger
 * entry, updates the counters and returns the effective change of currentLives.
 */
// Checkstyle requires the fully qualified @throws, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface LifeAdjustmentService {

    /**
     * The attempt now costs a life (approved to disapproved, no shield). Writes a
     * CHALLENGE_LOSS_ADJUSTMENT_DEBIT and raises totalLivesLost by one. At zero lives
     * the entry is zero but the loss counts.
     * @param accountId locked account of the attempt
     * @param challengeId id_attempt of Motor
     * @param resultRevision revision of the rectification, stored with the entry
     * @return the change of currentLives: -1, or 0 at zero lives
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException
     *         when the life taken would uncover a pending life hold
     */
    int loseLife(UUID accountId, String challengeId, int resultRevision);

    /**
     * Tells whether the attempt cost the student a life today, as the ledger says: the latest
     * entry of its loss family is a debit. It is the starting state of the first rectification
     * of an attempt closed as disapproved.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return true if the loss is in force
     */
    boolean hasLostLife(UUID accountId, String challengeId);

    /**
     * Tells whether the recovery won a life, as the ledger says: the latest entry of its
     * recovery family credits one. Approved at the maximum leaves no such entry and won
     * nothing. It is the starting state of the first rectification or reversal.
     * @param accountId account of the attempt
     * @param challengeId id_attempt of Motor
     * @return true if a life was credited and is still in force
     */
    boolean hasWonRecoveredLife(UUID accountId, String challengeId);

    /**
     * The lost life comes back (disapproved to approved). Writes a
     * CHALLENGE_LOSS_ADJUSTMENT_CREDIT that gives back at most what the loss took and never goes
     * above the PAR-12 maximum, so it may be zero, and lowers totalLivesLost by one anyway, as
     * the reversal does. PAR-12 is read with {@code prefetched}, before the transaction.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param resultRevision revision of the rectification, stored with the entry
     * @return the change of currentLives: 0 or +1
     */
    int returnLostLife(UUID accountId, String challengeId, int resultRevision);

    /**
     * The recovery no longer counts (recovery attempt, approved to disapproved). Writes a
     * CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT of one life. It does not touch totalLivesLost.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param resultRevision revision of the rectification, stored with the entry
     * @return the change of currentLives: -1
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lives.NoLifeToTakeException
     *         when the account has no lives
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException
     *         when taking the life would leave currentLives below reservedLives
     */
    int takeRecoveredLife(UUID accountId, String challengeId, int resultRevision);

    /**
     * The recovery counts (recovery attempt, disapproved to approved). Writes a
     * CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT truncated at the PAR-12 maximum, which may be zero.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param resultRevision revision of the rectification, stored with the entry
     * @return the change of currentLives: 0 or +1
     */
    int grantRecoveredLife(UUID accountId, String challengeId, int resultRevision);
}
