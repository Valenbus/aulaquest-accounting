package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldExpiredException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InsufficientBalanceException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldTtlException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTtlSettings;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * Coin-hold transitions over person 1's locked account and person 2's ledger writer.
 * Registered by HoldsConfiguration only while the hold commands are enabled.
 */
@SuppressWarnings({"PMD.CommentSize", "PMD.GodClass"}) // documents the published contract; coordinates hold transactions
@Transactional(propagation = Propagation.MANDATORY)
public class HoldTransactionServiceImpl implements HoldTransactionService {

    /** Person 1: account lookup, pessimistic lock and flush of the locked row. */
    private final AccountAccessService accounts;
    /** coin_holds persistence. */
    private final CoinHoldRepository holds;
    /** Person 2: records the debit that confirmHold already deducted. */
    private final LedgerWriteService ledger;
    /** Configured lifetime of direct purchase holds. */
    private final HoldTtlSettings properties;
    /** Time source for expiration instants. */
    private final Clock clock;

    /**
     * Wires the collaborators.
     * @param accountAccess person 1's account access
     * @param holdRepository coin_holds persistence
     * @param ledgerWriter person 2's ledger writer
     * @param holdsProperties lifetimes in force (t08.holds.* cache)
     * @param time time source for expiration instants
     */
    public HoldTransactionServiceImpl(AccountAccessService accountAccess, CoinHoldRepository holdRepository,
                                      LedgerWriteService ledgerWriter, HoldTtlSettings holdsProperties,
                                      Clock time) {
        this.accounts = Objects.requireNonNull(accountAccess, "accounts");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.ledger = Objects.requireNonNull(ledgerWriter, "ledger");
        this.properties = Objects.requireNonNull(holdsProperties, "properties");
        this.clock = Objects.requireNonNull(time, "clock");
    }

    /** {@inheritDoc} */
    @Override
    public CoinHoldEntity createHold(String studentId, String courseId, String orderId, HoldOrderType orderType,
                                     BigDecimal amount, Long ttlSeconds, HoldPurchaseReference reference) {
        // Legacy: casino feature removed; CASINO_BUY_IN holds only exist as historical rows.
        if (orderType == HoldOrderType.CASINO_BUY_IN) {
            throw new InvalidHoldOrderTypeException("Order type CASINO_BUY_IN is no longer supported");
        }
        StudentAccount account = accounts.lockByKey(new AccountKey(studentId, courseId));
        account.requireActive();
        if (holds.findByAccountAndOrder(account.getAccountId(), orderId).isPresent()) {
            throw new HoldAlreadyExistsException(account.getAccountId(), orderId);
        }
        if (amount == null || amount.signum() <= 0) {
            throw new InvalidAmountException(amount);
        }
        CoinHoldReserves.requireWithinTotal(account);
        requireAvailable(account, amount);
        CoinHoldEntity hold = CoinHoldEntity.create(
                new HoldOwner(account.getAccountId(), studentId, courseId),
                new HoldOrder(orderId, orderType, amount, reference),
                expiration(properties.forOrganization(account.getOrganizationId()), orderType, ttlSeconds),
                SystemActor.systemUserId());
        holds.insert(hold);
        account.reserveBalance(hold.getAmount());
        accounts.saveLocked(account);
        return hold;
    }

    /** {@inheritDoc} */
    @Override
    public CoinHoldEntity recordRejectedPurchase(String studentId, String courseId, String orderId,
                                                 HoldOrderType orderType, BigDecimal amount,
                                                 HoldPurchaseReference reference) {
        if (orderType != HoldOrderType.DIRECT_PURCHASE || reference == null || reference.offerId() == null
                || amount == null || amount.signum() <= 0) {
            return null;
        }
        StudentAccount account = accounts.findOptionalByKey(new AccountKey(studentId, courseId))
                .map(found -> accounts.lockById(found.getAccountId()))
                .orElse(null);
        if (account == null || holds.findByAccountAndOrder(account.getAccountId(), orderId).isPresent()) {
            return null;
        }
        // Born released: no coins were ever reserved, so no balance changes.
        CoinHoldEntity hold;
        try {
            hold = CoinHoldEntity.create(
                    new HoldOwner(account.getAccountId(), studentId, courseId),
                    new HoldOrder(orderId, orderType, amount, reference),
                    clock.instant().truncatedTo(ChronoUnit.MICROS),
                    SystemActor.systemUserId());
        } catch (InvalidAmountException | IllegalArgumentException invalid) {
            // createHold checks the balance before the entity's amount and identifier checks, so a
            // command the entity refuses can still be rejected for balance: record nothing, and let
            // the rejection reply commit instead of rolling back on these exceptions.
            return null;
        }
        hold.release(HoldReleaseReason.PURCHASE_REJECTED, SystemActor.systemUserId());
        holds.insert(hold);
        return hold;
    }

    /** {@inheritDoc} */
    @Override
    public CoinHoldEntity increaseHold(UUID holdId, BigDecimal newTotalAmount) {
        StudentAccount account = lockAccountOf(holdId);
        CoinHoldEntity hold = lockHold(holdId);
        if (!hold.getOrderType().allowsIncrease()) {
            throw new InvalidHoldOrderTypeException(holdId, hold.getOrderType());
        }
        requirePending(hold);
        requireNotExpired(hold);
        if (newTotalAmount == null || newTotalAmount.compareTo(hold.getAmount()) <= 0) {
            throw new InvalidAmountException(newTotalAmount);
        }
        BigDecimal delta = newTotalAmount.subtract(hold.getAmount());
        // The account refuses to reserve on an inactive account: answer it as
        // createHold does, not as a technical failure (#564 review).
        account.requireActive();
        CoinHoldReserves.requireWithinTotal(account);
        requireAvailable(account, delta);
        hold.increaseTo(newTotalAmount, SystemActor.systemUserId());
        account.reserveBalance(delta);
        accounts.saveLocked(account);
        return hold;
    }

    /** {@inheritDoc} */
    @Override
    public CoinHoldEntity confirmHold(UUID holdId, AuctionSettlement settlement) {
        StudentAccount account = lockAccountOf(holdId);
        CoinHoldEntity hold = lockHold(holdId);
        // Resolved before touching anything. A collective goal is charged as a whole, never one
        // contribution at a time (only through chargeCollectiveContribution), and a settlement
        // on a hold that is not a bid is rejected: both are INVALID_ORDER_TYPE.
        return charge(account, hold, HoldDebitTypes.of(hold, settlement));
    }

    /** {@inheritDoc} */
    @Override
    public CoinHoldEntity chargeCollectiveContribution(UUID holdId, CollectiveSettlement settlement) {
        Objects.requireNonNull(settlement, "settlement");
        StudentAccount account = lockAccountOf(holdId);
        CoinHoldEntity hold = lockHold(holdId);
        // The mirror of confirmHold: only a collective contribution comes in this way, so the
        // batch can never debit a direct purchase or an auction bid by mistake.
        if (hold.getOrderType() != HoldOrderType.COLLECTIVE_PURCHASE) {
            throw new InvalidHoldOrderTypeException(holdId, hold.getOrderType());
        }
        return charge(account, hold, settlement.toDebitType());
    }

    /** {@inheritDoc} */
    @Override
    public CoinHoldEntity releaseHold(UUID holdId, HoldReleaseReason releaseReason) {
        Objects.requireNonNull(releaseReason, "releaseReason");
        StudentAccount account = lockAccountOf(holdId);
        CoinHoldEntity hold = lockHold(holdId);
        requirePending(hold);
        CoinHoldReserves.release(account, hold);
        hold.release(releaseReason, SystemActor.systemUserId());
        accounts.saveLocked(account);
        return hold;
    }

    /**
     * Charges a hold already locked after its account: the only place where a hold debits coins.
     * @param account locked account that owns the hold
     * @param hold locked hold to charge
     * @param debitType debit type written in the ledger
     * @return the committed hold
     */
    private CoinHoldEntity charge(StudentAccount account, CoinHoldEntity hold, CoinDebitType debitType) {
        requirePending(hold);
        requireNotExpired(hold);
        CoinHoldReserves.requireWithinTotal(account);
        BigDecimal amount = hold.getAmount();
        // Reserved and total go down together, from the same locked snapshot, in one UPDATE.
        CoinHoldReserves.charge(account, hold);
        accounts.saveLocked(account);
        ledger.appendDebitEntry(account.getAccountId(), amount, debitType,
                hold.getOrderId(), "Coin hold " + hold.getId() + " confirmed");
        hold.commit(SystemActor.systemUserId());
        return hold;
    }

    /**
     * Reads the hold without a lock only to learn its account, then locks that account.
     * @param holdId hold identifier
     * @return the locked account that owns the hold
     */
    private StudentAccount lockAccountOf(UUID holdId) {
        CoinHoldEntity unlocked = holds.findById(holdId).orElseThrow(() -> new HoldNotFoundException(holdId));
        return accounts.lockById(unlocked.getAccountId());
    }

    /**
     * Locks the hold after its account, reloading its current state.
     * @param holdId hold identifier
     * @return the locked hold
     */
    private CoinHoldEntity lockHold(UUID holdId) {
        return holds.lockById(holdId).orElseThrow(() -> new HoldNotFoundException(holdId));
    }

    // Same rule as the expiration job: a hold past its expiration is neither charged nor
    // increased, even before the job releases it. Nothing changes here; the job releases it later.
    private void requireNotExpired(CoinHoldEntity hold) {
        if (hold.isExpiredAt(clock.instant())) {
            throw new HoldExpiredException(hold.getId(), hold.getExpiresAt());
        }
    }

    private static void requirePending(CoinHoldEntity hold) {
        if (hold.getStatus() != HoldStatus.PENDING) {
            throw new InvalidHoldStateException(hold.getId(), hold.getStatus());
        }
    }

    private static void requireAvailable(StudentAccount account, BigDecimal amount) {
        BigDecimal available = account.getTotalBalance().subtract(account.getReservedBalance());
        if (available.compareTo(amount) < 0) {
            throw new InsufficientBalanceException(account.getAccountId(), amount);
        }
    }

    private Instant expiration(HoldTtlSettings ttl, HoldOrderType orderType, Long ttlSeconds) {
        // expires_at is DATETIME(6): HOLD_CREATED must publish the value the row keeps.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);
        if (orderType.accountingDecidesTtl()) {
            return now.plusSeconds(ttl.directPurchaseTtlSeconds());
        }
        // Market decides it for an auction bid and a collective goal, up to the cap of its type
        // (16 days for an auction, #278; two months for a goal, #310; t08.holds.* in Backoffice).
        if (ttlSeconds == null || ttlSeconds <= 0 || ttlSeconds > ttl.maxTtlSecondsFor(orderType)) {
            throw new InvalidHoldTtlException(ttlSeconds);
        }
        try {
            return now.plusSeconds(ttlSeconds);
        } catch (DateTimeException | ArithmeticException outOfRange) {
            throw new InvalidHoldTtlException(ttlSeconds, outOfRange);
        }
    }

}
