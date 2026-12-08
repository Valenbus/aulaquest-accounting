package ar.edu.utn.frc.tup.p4.services.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeResponse;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;

import java.util.UUID;

/**
 * Authoritative service for recording and querying the effective life outcome
 * attributable to a challenge attempt.
 */
@SuppressWarnings("PMD.CommentSize")
public interface ChallengeLifeOutcomeService {

    /**
     * Records the initial life outcome of a settled or aborted attempt atomically
     * within the settlement transaction.
     * @param accountId locked account identifier
     * @param challengeId attempt identifier (id_attempt of Motor)
     * @param closureType COMPLETED or ABORTED
     * @param lifeDelta signed initial life delta (-1, 0, or 1)
     * @param lifeReason reliable life outcome reason
     * @param eventId correlation event_id of the closure
     * @return recorded snapshot at outcome_version = 1 and result_revision = 0
     */
    ChallengeLifeOutcomeSnapshot recordSettledOutcome(
            UUID accountId,
            String challengeId,
            ChallengeClosureType closureType,
            int lifeDelta,
            ChallengeLifeOutcomeReason lifeReason,
            String eventId);

    /**
     * Records the updated life outcome of an attempt when a rectification revision is applied.
     * @param accountId locked account identifier
     * @param challengeId attempt identifier
     * @param resultRevision applied result_revision (>= 1)
     * @param appliedLifeDelta incremental signed life delta of this revision (-1, 0, or 1)
     * @param effectiveReason resulting life outcome reason after this revision
     * @param eventId correlation event_id of the rectification
     * @return updated versioned snapshot
     */
    ChallengeLifeOutcomeSnapshot recordRectifiedOutcome(
            UUID accountId,
            String challengeId,
            int resultRevision,
            int appliedLifeDelta,
            ChallengeLifeOutcomeReason effectiveReason,
            String eventId);

    /**
     * Records the updated life outcome of an attempt when its settlement is reversed.
     * @param accountId locked account identifier
     * @param challengeId attempt identifier
     * @param reversalLifeDelta incremental signed life delta applied by the reversal (-1, 0, or 1)
     * @param reversalReason reason describing the reversal's life effect
     * @param eventId correlation event_id of the reversal
     * @return updated versioned snapshot
     */
    ChallengeLifeOutcomeSnapshot recordReversedOutcome(
            UUID accountId,
            String challengeId,
            int reversalLifeDelta,
            ChallengeLifeOutcomeReason reversalReason,
            String eventId);

    /**
     * Persists the baseline of an attempt settled before the outcome table existed. It must run before a
     * rectification or a reversal writes anything, so the historical evidence is still untouched.
     * Does nothing when the row already exists.
     * @param accountId locked account identifier
     * @param challengeId attempt identifier
     * @param eventId correlation event_id of the operation that triggers the capture
     */
    void ensureBaseline(UUID accountId, String challengeId, String eventId);

    /**
     * Reads the current snapshot inside a write transaction (e.g. for an idempotent resend of the same revision).
     * @param accountId locked account identifier
     * @param challengeId attempt identifier
     * @return current snapshot
     */
    ChallengeLifeOutcomeSnapshot findCurrentSnapshot(UUID accountId, String challengeId);

    /**
     * Tells whether the attempt's life outcome is already marked as reversed.
     * @param accountId account identifier
     * @param challengeId attempt identifier
     * @return true if already reversed
     */
    boolean isReversed(UUID accountId, String challengeId);

    /**
     * Reads the snapshot of the attempt inside the caller's read transaction, without locks.
     * @param accountId account of the attempt
     * @param attemptId challenge attempt identifier
     * @return current snapshot, NOT_SETTLED or UNKNOWN when there is no verifiable outcome
     */
    ChallengeLifeOutcomeSnapshot readSnapshot(UUID accountId, String attemptId);

    /**
     * Tells whether the attempt has its own outcome row, without locks.
     * A snapshot built from historical evidence has none.
     * @param accountId account of the attempt
     * @param attemptId challenge attempt identifier
     * @return true if Accounting wrote the outcome row of the attempt
     */
    boolean hasOutcomeRow(UUID accountId, String attemptId);

    /**
     * Reads a consistent snapshot of the attempt's life outcome for internal reconciliation.
     * Validates organization, course, and account identity before reading.
     * @param key student and course cohort key
     * @param attemptId challenge attempt identifier
     * @return authoritative life outcome response
     */
    ChallengeLifeOutcomeResponse getAttemptLifeOutcome(AccountKey key, String attemptId);
}
