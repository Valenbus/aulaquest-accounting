package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.NothingToReverseException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.RevisionConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.StaleRevisionException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.ReversalDataMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidChallengeCreditAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.NoLifeToTakeException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesReversalBlockedByPendingHoldsException;

/**
 * Translates a business exception to the reason of LIQUIDATION_REJECTED
 * (section 11 of the model). A null reason means a technical failure: it
 * is not caught, so the retries and the DLT act.
 */
final class LiquidationRejectionReasons {

    private LiquidationRejectionReasons() {
    }

    /**
     * Reason for an exception of a liquidation.
     * @param e exception to translate
     * @return the reason, or null if it is not mapped
     */
    static String forLiquidation(RuntimeException e) {
        if (e instanceof LifeHoldNotFoundException) {
            return "LIFE_HOLD_NOT_FOUND";
        }
        if (e instanceof LifeHoldInvalidStateException) {
            return "LIFE_HOLD_INVALID_STATE";
        }
        if (e instanceof AccountNotFoundException) {
            return "ACCOUNT_NOT_FOUND";
        }
        if (e instanceof AccountInactiveException) {
            return "ACCOUNT_INACTIVE";
        }
        if (e instanceof InvalidChallengeCreditAmountException) {
            return "INVALID_COINS_AWARDED";
        }
        if (e instanceof ChallengeCreditAlreadyAppliedException || e instanceof AttemptAlreadySettledException) {
            return "ATTEMPT_ALREADY_SETTLED";
        }
        if (e instanceof AttemptAlreadyAbortedException) {
            return "ATTEMPT_ALREADY_ABORTED";
        }
        return null;
    }

    /**
     * Reason for an exception of the reversal of a settled attempt
     * (LIQUIDATION_REVERSAL_REJECTED). Not here: the reasons the reader detects
     * first (REASON_REQUIRED, REASON_TOO_LONG) and the invalid-reason and
     * reversal-of-reversal exceptions, which a closure cannot throw.
     * @param e exception to translate
     * @return the reason, or null if it is not mapped
     */
    static String forReversal(RuntimeException e) {
        if (e instanceof AccountNotFoundException || e instanceof AccountInactiveException) {
            return forLiquidation(e);
        }
        if (e instanceof AttemptNotSettledException) {
            return "ATTEMPT_NOT_SETTLED";
        }
        if (e instanceof AttemptAlreadyReversedException || e instanceof DuplicateReversalException) {
            return "ATTEMPT_ALREADY_REVERSED";
        }
        if (e instanceof ReversalDataMismatchException || e instanceof ExpectedAmountMismatchException) {
            return "REVERSAL_DATA_MISMATCH";
        }
        if (e instanceof NothingToReverseException) {
            return "NOTHING_TO_REVERSE";
        }
        if (e instanceof ReversalBlockedByPendingHoldsException
                || e instanceof LivesReversalBlockedByPendingHoldsException) {
            return "REVERSAL_BLOCKED_BY_PENDING_HOLDS";
        }
        if (e instanceof UnauthorizedReversalActorException) {
            return "UNAUTHORIZED_ACTOR";
        }
        return null;
    }

    /**
     * Reason for an exception of the rectification of a settled attempt
     * (LIQUIDATION_ADJUSTMENT_REJECTED). INVALID_PAYLOAD is not here: the reader
     * detects it before the database and it never comes from an exception.
     * @param e exception to translate
     * @return the reason, or null if it is not mapped
     */
    static String forAdjustment(RuntimeException e) {
        if (e instanceof AccountNotFoundException || e instanceof AccountInactiveException) {
            return forLiquidation(e);
        }
        if (e instanceof AttemptNotSettledException) {
            return "ATTEMPT_NOT_SETTLED";
        }
        if (e instanceof AttemptAlreadyReversedException) {
            return "ATTEMPT_ALREADY_REVERSED";
        }
        if (e instanceof AdjustmentBlockedByPendingHoldsException
                || e instanceof LivesAdjustmentBlockedByPendingHoldsException) {
            return "ADJUSTMENT_BLOCKED_BY_PENDING_HOLDS";
        }
        if (e instanceof NoLifeToTakeException) {
            return "NO_LIFE_TO_TAKE";
        }
        if (e instanceof RevisionConflictException) {
            return "REVISION_CONFLICT";
        }
        if (e instanceof StaleRevisionException) {
            return "STALE_REVISION";
        }
        return null;
    }

    /**
     * Reason for an exception of an abort: a missing or inactive account,
     * or an attempt that was already closed (settled or aborted). The
     * other reasons do not apply to an abort.
     * @param e exception to translate
     * @return the reason, or null if it is not mapped
     */
    static String forAbort(RuntimeException e) {
        if (e instanceof AccountNotFoundException || e instanceof AccountInactiveException
                || e instanceof AttemptAlreadySettledException || e instanceof AttemptAlreadyAbortedException) {
            return forLiquidation(e);
        }
        return null;
    }
}
