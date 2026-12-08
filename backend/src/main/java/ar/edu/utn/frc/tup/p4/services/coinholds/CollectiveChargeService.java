package ar.edu.utn.frc.tup.p4.services.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

/**
 * Charges one contribution of a collective goal, inside the batch transaction.
 *
 * <p>This is the seam between the batch and the two domains that own the write. The caller
 * ({@code CollectiveChargeProcessor}) decides the order of the accounts and the all-or-nothing
 * rule; the implementation performs, for a single hold, exactly what {@code confirmHold} does
 * for a direct purchase: lock the account, check the hold is PENDING and not expired, move the
 * amount out of reserved and out of the total, append the debit entry and commit the hold.</p>
 *
 * <p>Why a separate port instead of {@code confirmHold}: a collective hold is rejected by
 * {@code confirmHold} with INVALID_ORDER_TYPE on purpose, because its debit type cannot be
 * derived from the order type. Both settlements share {@code COLLECTIVE_PURCHASE}, so the
 * debit type comes from {@link CollectiveSettlement} and has to travel as an argument.</p>
 *
 * <p>Joins the caller's transaction (MANDATORY semantics): it never opens or commits one, so a
 * failure on any contribution rolls back the whole batch.</p>
 *
 * <p><b>The hold has to be re-read with its lock.</b> The caller already read it without one, to
 * order the batch, so it is in the persistence context: reaching for that instance would charge
 * a stale snapshot. Locking the account and reloading the hold with {@code lockById}, which
 * refreshes with PESSIMISTIC_WRITE, is what makes the caller's unlocked read advisory. The money
 * itself is {@code HoldTransactionServiceImpl.charge(account, hold, debitType)}, which already
 * does all of it for a single confirm; this port exists to pass the debit type, not to repeat
 * the write.</p>
 */
@SuppressWarnings("PMD.CommentSize") // documents the seam and the MANDATORY semantics
public interface CollectiveChargeService {

    /**
     * Charges the coins held by one contribution and commits its hold.
     * @param holdId contribution to charge, already known to belong to the batch
     * @param settlement decides the debit type written in the ledger
     * @return the amount debited, to be summed and checked against the expected total
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException when the hold vanished
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException when it is no longer PENDING
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldExpiredException when it is PENDING but
     *     already expired, a subtype of the previous one that the caller answers the same way
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException when the debit
     *     would leave the account negative, which the caller answers INSUFFICIENT_BALANCE after
     *     recording the broken invariant
     */
    BigDecimal chargeOne(UUID holdId, CollectiveSettlement settlement);

    /**
     * How a contribution of a goal was charged, read from the ledger: the hold does not keep the
     * settlement, only the type of its debit entry does. Read only, no lock: a charged entry
     * never changes.
     * @param accountId account that contributed
     * @param orderId goal the debit references
     * @return the settlement of its collective debit, empty when the account has none for that goal
     */
    Optional<CollectiveSettlement> chargedSettlementOf(UUID accountId, String orderId);
}
