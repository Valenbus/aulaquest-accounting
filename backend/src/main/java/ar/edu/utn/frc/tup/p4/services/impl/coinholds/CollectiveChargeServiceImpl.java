package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsLedgerLookup;
import ar.edu.utn.frc.tup.p4.services.coinholds.CollectiveChargeService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Charges one collective goal contribution through the hold service.
 *
 * <p>Deliberately thin: the money lives in the single hold write that
 * every debit goes through. This only returns the amount the batch adds,
 * and reads back from the ledger how a contribution was charged.</p>
 */
@SuppressWarnings("PMD.CommentSize") // documents why the settlement is read from the ledger
public class CollectiveChargeServiceImpl implements CollectiveChargeService {

    /** Owns the write of a single hold, and joins the batch transaction. */
    private final HoldTransactionService holds;

    /** Person 2's ledger, read only: the settlement lives in the type of the debit entry. */
    private final CoinsLedgerLookup ledger;

    /**
     * Wires the hold service and the ledger.
     * @param holdTransactions write of a single hold
     * @param coinsLedger ledger read back to learn how a contribution was charged
     */
    public CollectiveChargeServiceImpl(HoldTransactionService holdTransactions, CoinsLedgerLookup coinsLedger) {
        this.holds = Objects.requireNonNull(holdTransactions, "holds");
        this.ledger = Objects.requireNonNull(coinsLedger, "ledger");
    }

    /** {@inheritDoc} */
    @Override
    public BigDecimal chargeOne(UUID holdId, CollectiveSettlement settlement) {
        return holds.chargeCollectiveContribution(holdId, settlement).getAmount();
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CollectiveSettlement> chargedSettlementOf(UUID accountId, String orderId) {
        // A contribution is charged once, so at most one of the two collective debits matches.
        return Arrays.stream(CollectiveSettlement.values())
                .filter(settlement -> ledger.hasDebit(accountId, orderId, settlement.toDebitType()))
                .findFirst();
    }
}
