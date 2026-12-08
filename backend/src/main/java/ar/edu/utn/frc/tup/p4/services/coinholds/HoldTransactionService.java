package ar.edu.utn.frc.tup.p4.services.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The four coin-hold transitions requested by Market. Every method joins the caller's
 * writable transaction (MANDATORY) and never opens or commits its own, so the hold,
 * the account balances, the ledger entry, the idempotency row and the outbox row
 * commit or roll back together. Locks are always taken account first, hold second.
 * Business failures are thrown as domain exceptions and never partially applied
 * once the caller rolls back.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public interface HoldTransactionService {

    /**
     * Freezes available coins for a new order: reservedBalance += amount, no ledger entry.
     * @param studentId external student identifier
     * @param courseId external course identifier
     * @param orderId Market order; an order owns one hold forever, in any status
     * @param orderType kind of order
     * @param amount coins to hold, greater than zero
     * @param ttlSeconds lifetime of an auction bid; ignored for a direct purchase
     * @return the new PENDING hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException when there is no account
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException when the account is inactive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldAlreadyExistsException when the order has a hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException when amount is not positive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InsufficientBalanceException when uncovered
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldTtlException when a bid has no usable TTL
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException when reservedBalance
     *         already exceeds totalBalance
     */
    default CoinHoldEntity createHold(String studentId, String courseId, String orderId, HoldOrderType orderType,
                                      BigDecimal amount, Long ttlSeconds) {
        return createHold(studentId, courseId, orderId, orderType, amount, ttlSeconds, HoldPurchaseReference.NONE);
    }

    /**
     * Same as the six-argument createHold, and also keeps what Market sold with the
     * hold as opaque data (offer and quantity, #434) so another service can check it.
     * @param studentId external student identifier
     * @param courseId external course identifier
     * @param orderId Market order; an order owns one hold forever, in any status
     * @param orderType kind of order
     * @param amount coins to hold, greater than zero
     * @param ttlSeconds lifetime of an auction bid; ignored for a direct purchase
     * @param reference offer and quantity sold; {@link HoldPurchaseReference#NONE} for none
     * @return the new PENDING hold
     */
    CoinHoldEntity createHold(String studentId, String courseId, String orderId, HoldOrderType orderType,
                              BigDecimal amount, Long ttlSeconds, HoldPurchaseReference reference);

    /**
     * Sets a new, strictly greater total on an auction bid: reservedBalance += delta.
     * @param holdId hold to increase
     * @param newTotalAmount new total, not a delta
     * @return the same row with the new amount, still PENDING
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException when the hold is missing
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException when not an auction bid
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException when not PENDING
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException when the total does not grow
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException when the account is inactive
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InsufficientBalanceException when the delta is uncovered
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException when reservedBalance
     *         already exceeds totalBalance
     */
    CoinHoldEntity increaseHold(UUID holdId, BigDecimal newTotalAmount);

    /**
     * Debits the held coins for good: totalBalance and reservedBalance drop by the
     * persisted amount in one step, the debit entry is recorded and the hold is COMMITTED.
     * @param holdId hold to confirm; amount and order type come only from the persisted hold
     * @return the COMMITTED hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException when the hold is missing
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException when not PENDING
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldExpiredException when PENDING but already
     *         expired, before the expiration job released it
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException when the debit
     *         leaves a negative balance; the caller must roll back
     */
    default CoinHoldEntity confirmHold(UUID holdId) {
        return confirmHold(holdId, null);
    }

    /**
     * Same as {@link #confirmHold(UUID)}, with how the auction ended for this bid (#453): it only
     * changes the debit type of an AUCTION_BID hold, never the amount nor the hold flow.
     * @param holdId hold to confirm; amount and order type come only from the persisted hold
     * @param settlement AUCTION_WON or AUCTION_LOST; null keeps the debit of the order type
     *        (AUCTION_WIN_DEBIT for a bid)
     * @return the COMMITTED hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException when a
     *         settlement comes for a hold that is not an AUCTION_BID, or the hold is a collective
     *         contribution
     * @see #confirmHold(UUID) for the other exceptions
     */
    CoinHoldEntity confirmHold(UUID holdId, AuctionSettlement settlement);

    /**
     * Charges one contribution of a collective goal: the same write as {@link #confirmHold}, with
     * the debit type decided by how the goal ended instead of by the order type. Joins the batch
     * transaction (MANDATORY), so a failure on any contribution rolls the whole batch back.
     * The only way a COLLECTIVE_PURCHASE hold is debited: confirmHold rejects it on purpose.
     * @param holdId contribution to charge; amount and account come only from the persisted hold
     * @param settlement how the goal ended, which decides the debit type
     * @return the COMMITTED hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException when the hold is missing
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException when the hold is
     *         not a collective goal contribution
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException when not PENDING
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldExpiredException when PENDING but already
     *         expired
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException when the debit
     *         leaves a negative balance; the caller must roll back
     */
    CoinHoldEntity chargeCollectiveContribution(UUID holdId, CollectiveSettlement settlement);

    /**
     * Returns the held coins to the available balance: reservedBalance -= amount,
     * totalBalance untouched, no ledger entry.
     * @param holdId hold to release
     * @param releaseReason why the coins are returned
     * @return the RELEASED hold
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException when the hold is missing
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException when not PENDING
     */
    CoinHoldEntity releaseHold(UUID holdId, HoldReleaseReason releaseReason);

    /**
     * Records an AI credits purchase refused for lack of coins as a hold already RELEASED
     * ({@code PURCHASE_REJECTED}), without touching any balance. LLM only cancels the credits it
     * reserved for that order once the lookup by order shows a released hold; without this row the
     * lookup answers 404, which proves nothing, and the reservation is never returned.
     * Does nothing for other orders, when the account does not exist or when the order already has a hold.
     * @param studentId external student identifier
     * @param courseId external cohort identifier
     * @param orderId Market order
     * @param orderType order type of the refused command
     * @param amount coins the purchase asked for
     * @param reference what Market sold; only purchases that carry an offer are recorded
     * @return the released hold, or null when nothing was recorded
     */
    CoinHoldEntity recordRejectedPurchase(String studentId, String courseId, String orderId, HoldOrderType orderType,
                                          BigDecimal amount, HoldPurchaseReference reference);
}
