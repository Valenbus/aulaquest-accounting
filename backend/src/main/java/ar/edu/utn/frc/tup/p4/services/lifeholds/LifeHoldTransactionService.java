package ar.edu.utn.frc.tup.p4.services.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;

import java.util.Optional;
import java.util.UUID;

/**
 * Life hold transitions. Every method joins the caller's transaction
 * (MANDATORY), has the account locked before the hold (createLifeHold
 * receives it already locked) and updates reservedLives in that same
 * transaction. Only resolveLifeHold with CHALLENGE_FAILED
 * writes to the lives ledger, through person 3. A hold never expires by time:
 * only a Motor event (CHALLENGE_COMPLETED or CHALLENGE_ABORTED) or the account
 * deactivation ends it (issue #97).
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public interface LifeHoldTransactionService {

    /**
     * Reserves one life of the student's account for a challenge, over an
     * account the caller already locked in this transaction: it does not lock
     * it again, so the transaction keeps a single account lock. The caller
     * locks before its own reads (see challenge reservations).
     * @param lockedAccount account locked by the caller with lockByKey or lockById
     * @param challengeId challenge the life is reserved for
     * @return the new PENDING hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account is inactive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldAlreadyExistsException
     *         when the challenge already had a hold, in any status
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException
     *         when currentLives - reservedLives is below one
     */
    LifeHoldEntity createLifeHold(StudentAccount lockedAccount, String challengeId);

    /**
     * Looks up the newest hold of a challenge, in any status, without locking it. Joins
     * the caller's transaction: the caller locks the account first, so the read
     * sees what another request of the same account just committed.
     * @param accountId account that owns the hold
     * @param challengeId challenge the life was reserved for
     * @return the hold, or empty when the challenge never had one
     */
    Optional<LifeHoldEntity> findLifeHold(UUID accountId, String challengeId);

    /**
     * Releases the PENDING hold of an attempt Motor closed with CHALLENGE_ABORTED,
     * whatever its closure_reason, returns its reserved items to their row and
     * writes LIFE_HOLD_RELEASED.
     * @param accountId account that owns the hold
     * @param challengeId aborted attempt
     * @return the RELEASED hold, with reason CHALLENGE_ABORTED
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when the account does not exist
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException
     *         when the challenge never had a hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException
     *         when the hold is no longer PENDING
     */
    LifeHoldEntity releaseForChallengeCancellation(UUID accountId, String challengeId);

    /**
     * Releases a PENDING hold of an attempt the engine confirmed ended, with
     * reason STALE_RESERVATION. Not a closure. The caller checks the account.
     * @param accountId account that owns the hold
     * @param challengeId attempt of the hold
     * @return the RELEASED hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException
     *         when the challenge never had a hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException
     *         when the hold is no longer PENDING
     */
    LifeHoldEntity releaseForStaleReservation(UUID accountId, String challengeId);

    /**
     * Applies the outcome Motor decided for the reserved life of a liquidated
     * challenge, inside the liquidation transaction of the caller. Locks the
     * account first and then the hold. CHALLENGE_APPROVED and SHIELD_APPLIED
     * release it at no cost; CHALLENGE_FAILED commits it, takes one life and
     * writes the CHALLENGE_DEDUCT entry. Writes no event of its own.
     * @param eventId liquidation event, only for logs and traces
     * @param accountId account resolved by the caller from the event
     * @param challengeId liquidated challenge
     * @param lifeResolution outcome decided by Motor
     * @return the hold, RELEASED or COMMITTED
     * @throws IllegalArgumentException when challengeId is null or blank, before any lock
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when the account does not exist
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account is inactive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException
     *         when the account never had a hold for the challenge (LIFE_HOLD_NOT_FOUND)
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException
     *         when the hold is already COMMITTED or RELEASED (LIFE_HOLD_INVALID_STATE)
     */
    LifeHoldEntity resolveLifeHold(String eventId, UUID accountId, String challengeId,
                                   LifeResolution lifeResolution);

    /**
     * Takes the life of a disapproved attempt whose hold the stale reservation job
     * already released (#588), inside the liquidation transaction of the caller. The
     * hold stays RELEASED: a terminal hold is never reopened. With no reserved life, a
     * free one is taken; if none is free (no lives, or all reserved by other
     * attempts) the entry is worth zero and the loss counts all the same, so the
     * lives never go below zero nor below the reserved ones. Writes the
     * CHALLENGE_DEDUCT entry and its event.
     * @param accountId account resolved by the caller from the event
     * @param challengeId liquidated attempt
     * @return the change of lives: -1, or 0 if no life was free
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account is inactive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException
     *         when the attempt never had a hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException
     *         when the hold was not released by the stale reservation job
     */
    int chargeLifeAfterStaleRelease(UUID accountId, String challengeId);
}
