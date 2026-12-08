package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Adjusts the coins of an attempt whose result a professor rectified. Joins the
 * transaction of the orchestrator, which owns idempotency and the lock of the
 * account, and never opens or commits one of its own.
 */
// Checkstyle requires the fully qualified @throws, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface ChallengeAdjustmentService {

    /**
     * Moves totalBalance by the delta and records CHALLENGE_ADJUSTMENT_CREDIT
     * (positive) or CHALLENGE_ADJUSTMENT_DEBIT (negative). A debit may leave the
     * balance negative, but never below a positive reservedBalance.
     * @param accountId owner account, resolved by the orchestrator
     * @param challengeId attempt identifier stored as sourceReferenceId
     * @param delta signed difference between what the attempt is worth and what it was credited,
     *              never zero
     * @param resultRevision revision of the rectification, stored with the entry so each
     *                       rectification of the attempt is a transaction of its own
     * @return the persisted entry
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException
     *         when a debit would uncover PENDING holds; nothing is written
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException
     *         when the account is inactive
     */
    CoinsLedgerEntryEntity applyAdjustment(UUID accountId, String challengeId, BigDecimal delta, int resultRevision);
}
