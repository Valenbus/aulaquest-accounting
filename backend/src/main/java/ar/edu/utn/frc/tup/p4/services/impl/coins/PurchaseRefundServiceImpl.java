package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.PurchaseRefundRejectedException;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldLookup;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.PurchaseRefundService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Refund of a purchase confirmed without delivery (#435). The order of the checks is the order
 * of the published reasons: format first, then the account, the hold and the debit, so the same
 * command always gets the same answer.
 *
 * <p>The account is locked before anything else is read, so two refunds of one order cannot both
 * write: the second waits, sees the first reversal (READ COMMITTED, from CommandReplyProcessor)
 * and answers PURCHASE_REFUNDED with it. The hold is read without a lock: COMMITTED is terminal,
 * and a hold that is not COMMITTED is rejected anyway.</p>
 */
@Transactional(propagation = Propagation.MANDATORY)
@SuppressWarnings("PMD.CommentSize") // the order of the checks is the published contract
public class PurchaseRefundServiceImpl implements PurchaseRefundService {

    /** A COMMITTED hold leaves exactly one debit (UNIQUE account and order of the hold). */
    private static final int ONE_DEBIT = 1;

    /** Order types of a purchase that may be refunded: the shop, a chest prize and a won auction. */
    private static final Set<HoldOrderType> REFUNDABLE_ORDERS = Set.of(HoldOrderType.DIRECT_PURCHASE,
            HoldOrderType.AUCTION_BID);

    /** Debits a refund reverses. A losing bid that paid by rule never owed any credits. */
    private static final Set<CoinMovementType> REFUNDABLE_DEBITS = Set.of(CoinMovementType.DIRECT_PURCHASE_DEBIT,
            CoinMovementType.AUCTION_WIN_DEBIT);

    /** Prefix of every rejection detail that names the hold. */
    private static final String HOLD = "Hold ";

    /** Account lookup and lock. */
    private final CoinsAccountPort accounts;

    /** Read of the hold that was charged. */
    private final CoinHoldLookup holds;

    /** Finds the debit and writes the reversal. */
    private final LedgerReversalService reversals;

    /**
     * Wires the collaborators.
     * @param accountPort account lookup and lock
     * @param holdRepository read of the hold
     * @param reversalService finds the debit and writes the reversal
     */
    public PurchaseRefundServiceImpl(CoinsAccountPort accountPort, CoinHoldLookup holdRepository,
                                     LedgerReversalService reversalService) {
        this.accounts = Objects.requireNonNull(accountPort, "accounts");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.reversals = Objects.requireNonNull(reversalService, "reversals");
    }

    /** {@inheritDoc} */
    @Override
    public Refund refund(PurchaseRefundCommand command) {
        BigDecimal amount = PurchaseRefundFields.requireAmount(command.amount());
        String reason = PurchaseRefundFields.requireReason(command.reason());
        PurchaseRefundFields.requireLlmOrderStatus(command.llmOrderStatus());

        UUID accountId = accounts.findAccountIdByKey(command.studentId(), command.courseId())
                .orElseThrow(() -> rejection(PurchaseRefundRejectionReason.ACCOUNT_NOT_FOUND,
                        "No account for the student and course of the command", null));
        CoinsAccountHandle account = lock(accountId);
        CoinHoldEntity hold = holds.findHold(command.holdId())
                .filter(this::inCurrentOrganization)
                .orElseThrow(() -> rejection(PurchaseRefundRejectionReason.HOLD_NOT_FOUND,
                        HOLD + command.holdId() + " does not exist", null));
        requireSameOrder(hold, account, command.orderId());
        requireRefundable(hold);
        if (hold.getStatus() != HoldStatus.COMMITTED) {
            throw rejection(PurchaseRefundRejectionReason.HOLD_NOT_COMMITTED,
                    HOLD + hold.getId() + " is " + hold.getStatus(), null);
        }
        CoinsLedgerEntryEntity debit = debitOf(hold);
        requireMatchingAmount(debit, amount);

        Optional<CoinsLedgerEntryEntity> earlier = reversals.findReversalOf(debit.getId());
        if (earlier.isPresent()) {
            return new Refund(earlier.get(), debit, true);
        }
        try {
            return new Refund(reversals.reversePurchaseDebit(debit.getId(), command.producer(), reason), debit,
                    false);
        } catch (AccountInactiveException inactive) {
            throw rejection(PurchaseRefundRejectionReason.ACCOUNT_INACTIVE, inactive.getMessage(), inactive);
        }
    }

    private CoinsAccountHandle lock(UUID accountId) {
        try {
            return accounts.lockById(accountId);
        } catch (AccountNotFoundException missing) {
            // Found by key a moment ago, outside the lock: only a race could get here.
            throw rejection(PurchaseRefundRejectionReason.ACCOUNT_NOT_FOUND, missing.getMessage(), missing);
        }
    }

    // A hold of an account of another organization reads like a missing one, as in
    // GET /holds/{holdId}: the account lookup only sees the current organization.
    private boolean inCurrentOrganization(CoinHoldEntity hold) {
        return accounts.findAccountIdByKey(hold.getStudentId(), hold.getCourseId())
                .filter(hold.getAccountId()::equals)
                .isPresent();
    }

    private static void requireSameOrder(CoinHoldEntity hold, CoinsAccountHandle account, UUID orderId) {
        if (!hold.getAccountId().equals(account.getAccountId()) || !orderId.equals(uuidOrNull(hold.getOrderId()))) {
            throw rejection(PurchaseRefundRejectionReason.ORDER_HOLD_MISMATCH,
                    HOLD + hold.getId() + " does not belong to that order and account", null);
        }
    }

    private static void requireRefundable(CoinHoldEntity hold) {
        // offer_id is what Market sends only for AI credits (#436): without it this is another
        // kind of purchase, which the item flow already settles.
        if (!REFUNDABLE_ORDERS.contains(hold.getOrderType()) || hold.getOfferId() == null) {
            throw rejection(PurchaseRefundRejectionReason.HOLD_NOT_REFUNDABLE,
                    HOLD + hold.getId() + " is not a refundable purchase", null);
        }
    }

    private CoinsLedgerEntryEntity debitOf(CoinHoldEntity hold) {
        List<CoinsLedgerEntryEntity> entries = reversals.findOrderEntries(hold.getAccountId(), hold.getOrderId());
        if (entries.size() != ONE_DEBIT) {
            throw new IllegalStateException(HOLD + hold.getId() + " is COMMITTED with " + entries.size()
                    + " entries for its order");
        }
        CoinsLedgerEntryEntity debit = entries.get(0);
        if (!REFUNDABLE_DEBITS.contains(debit.getMovementType())) {
            throw rejection(PurchaseRefundRejectionReason.HOLD_NOT_REFUNDABLE,
                    HOLD + hold.getId() + " was charged as " + debit.getMovementType(), null);
        }
        return debit;
    }

    private static void requireMatchingAmount(CoinsLedgerEntryEntity debit, BigDecimal amount) {
        if (debit.getAmount().abs().compareTo(amount) != 0) {
            throw rejection(PurchaseRefundRejectionReason.AMOUNT_MISMATCH,
                    "amount " + amount + " differs from the debit " + debit.getAmount().abs(), null);
        }
    }

    private static UUID uuidOrNull(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException notUuid) {
            return null;
        }
    }

    private static PurchaseRefundRejectedException rejection(PurchaseRefundRejectionReason reason, String detail,
                                                             Throwable cause) {
        return new PurchaseRefundRejectedException(reason, detail, cause);
    }
}
