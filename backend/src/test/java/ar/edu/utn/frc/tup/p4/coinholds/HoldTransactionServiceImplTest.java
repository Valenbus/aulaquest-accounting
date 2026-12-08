package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldExpiredException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InsufficientBalanceException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldTtlException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersCache;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InOrder;
import org.slf4j.event.Level;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Business rules of the four hold transitions, with person 1, person 2 and persistence as doubles. */
class HoldTransactionServiceImplTest {

    /** Logger of the package-private class that guards the reserve. */
    private static final String RESERVES_LOGGER = "ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldReserves";
    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");
    private static final long DIRECT_TTL = 300L;
    private static final long MAX_TTL = 1_382_400L;
    private static final long COLLECTIVE_MAX_TTL = 5_443_200L;
    private static final HoldsProperties PROPERTIES = new HoldsProperties(DIRECT_TTL, MAX_TTL, COLLECTIVE_MAX_TTL);

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final CoinHoldRepository holds = mock(CoinHoldRepository.class);
    private final LedgerWriteService ledger = mock(LedgerWriteService.class);
    private HoldTransactionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new HoldTransactionServiceImpl(accounts, holds, ledger, PROPERTIES,
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    // ---------- createHold ----------

    @Test
    void createHoldReservesTheAmountWithoutTouchingTheTotal() {
        StudentAccountStub account = account("1000.00", "200.00");
        String order = UUID.randomUUID().toString();

        CoinHoldEntity hold = service.createHold(STUDENT, COURSE, order, HoldOrderType.AUCTION_BID,
                new BigDecimal("300.00"), 1800L);

        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("300.00"), hold.getAmount());
        assertEquals(NOW.plusSeconds(1800), hold.getExpiresAt());
        assertEquals(new BigDecimal("500.00"), account.getReservedBalance());
        assertEquals(new BigDecimal("1000.00"), account.getTotalBalance());
        verify(holds).insert(hold);
        verify(accounts).saveLocked(account);
    }

    @Test
    void directPurchaseExpiresWithTheConfiguredTtlAndIgnoresTheReceivedOne() {
        account("1000.00", "0.00");

        CoinHoldEntity hold = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("10.00"), 99_999L);

        assertEquals(NOW.plusSeconds(DIRECT_TTL), hold.getExpiresAt());
    }

    // Legacy: casino feature removed. A new CASINO_BUY_IN hold is rejected like an unsupported order type.
    @Test
    void aNewCasinoBuyInIsRejectedWithoutTouchingTheAccount() {
        account("1000.00", "0.00");

        assertThrows(InvalidHoldOrderTypeException.class, () -> service.createHold(STUDENT, COURSE,
                UUID.randomUUID().toString(), HoldOrderType.CASINO_BUY_IN, new BigDecimal("10.00"), null));
        verify(accounts, never()).lockByKey(any());
        verify(holds, never()).insert(any());
    }

    @Test
    void theLifetimesOfTheAccountOrganizationApply() {
        HoldParametersCache ttl = new HoldParametersCache(PROPERTIES);
        ttl.apply(TestOrganizations.TEST_ORGANIZATION_ID, "t08.holds.direct_purchase_ttl_seconds", 900L);
        ttl.apply(TestOrganizations.OTHER, "t08.holds.auction_max_ttl_seconds", 600L);
        service = new HoldTransactionServiceImpl(accounts, holds, ledger, ttl, Clock.fixed(NOW, ZoneOffset.UTC));
        account("1000.00", "0.00");

        CoinHoldEntity direct = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("10.00"), null);
        CoinHoldEntity auction = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.AUCTION_BID, new BigDecimal("10.00"), 1800L);

        assertEquals(NOW.plusSeconds(900), direct.getExpiresAt());
        assertEquals(NOW.plusSeconds(1800), auction.getExpiresAt());
    }

    // expires_at is DATETIME(6): an expiration finer than a microsecond would be
    // published by HOLD_CREATED and then read back rounded by MySQL.
    @ParameterizedTest
    @EnumSource(value = HoldOrderType.class, names = "CASINO_BUY_IN", mode = EnumSource.Mode.EXCLUDE)
    void theExpirationIsTruncatedToTheMicrosecondTheColumnKeeps(HoldOrderType type) {
        Instant withNanos = Instant.parse("2026-09-26T12:00:00.123456789Z");
        service = new HoldTransactionServiceImpl(accounts, holds, ledger, PROPERTIES,
                Clock.fixed(withNanos, ZoneOffset.UTC));
        account("1000.00", "0.00");
        long requestedTtl = 1800L;
        // A direct purchase ignores the requested TTL and use the configured one.
        long appliedTtl = type.accountingDecidesTtl() ? DIRECT_TTL : requestedTtl;

        CoinHoldEntity hold = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(), type,
                new BigDecimal("10.00"), requestedTtl);

        assertEquals(Instant.parse("2026-09-26T12:00:00.123456Z").plusSeconds(appliedTtl), hold.getExpiresAt());
    }

    @Test
    void createHoldOnAnInactiveAccountIsRejected() {
        StudentAccountStub inactive = new StudentAccountStub(STUDENT, COURSE, false, "1000.00", "0.00");
        when(accounts.lockByKey(new AccountKey(STUDENT, COURSE))).thenReturn(inactive);

        assertThrows(AccountInactiveException.class, () -> create("10.00", 60L));
        verify(holds, never()).insert(any());
    }

    @ParameterizedTest
    @EnumSource(HoldStatus.class)
    void anExistingHoldForTheOrderInAnyStatusIsRejected(HoldStatus status) {
        StudentAccountStub account = account("1000.00", "0.00");
        String order = UUID.randomUUID().toString();
        CoinHoldEntity existing = hold(account, order, HoldOrderType.AUCTION_BID, "10.00");
        moveTo(existing, status);
        when(holds.findByAccountAndOrder(account.getAccountId(), order)).thenReturn(Optional.of(existing));

        assertThrows(HoldAlreadyExistsException.class, () -> service.createHold(STUDENT, COURSE, order,
                HoldOrderType.AUCTION_BID, new BigDecimal("10.00"), 60L));
        assertEquals(BigDecimal.ZERO.setScale(2), account.getReservedBalance().setScale(2));
    }

    @Test
    void nonPositiveAmountIsRejected() {
        account("1000.00", "0.00");

        assertThrows(InvalidAmountException.class, () -> create("0.00", 60L));
        assertThrows(InvalidAmountException.class, () -> create("-5.00", 60L));
    }

    @Test
    void missingAmountIsRejectedWithoutReservingAnything() {
        StudentAccountStub account = account("1000.00", "0.00");

        assertThrows(InvalidAmountException.class, () -> service.createHold(STUDENT, COURSE,
                UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE, null, null));
        assertEquals(new BigDecimal("0.00"), account.getReservedBalance());
        verify(holds, never()).insert(any());
    }

    @Test
    void amountAboveTheAvailableBalanceIsRejected() {
        StudentAccountStub account = account("1000.00", "900.00");

        assertThrows(InsufficientBalanceException.class, () -> create("100.01", 60L));
        assertEquals(new BigDecimal("900.00"), account.getReservedBalance());
    }

    @Test
    void amountEqualToTheAvailableBalanceIsAccepted() {
        StudentAccountStub account = account("1000.00", "900.00");

        create("100.00", 60L);

        assertEquals(new BigDecimal("1000.00"), account.getReservedBalance());
    }

    @Test
    void auctionBidWithoutAPositiveTtlIsRejected() {
        account("1000.00", "0.00");

        assertThrows(InvalidHoldTtlException.class, () -> create("10.00", null));
        assertThrows(InvalidHoldTtlException.class, () -> create("10.00", 0L));
        assertThrows(InvalidHoldTtlException.class, () -> create("10.00", Long.MAX_VALUE));
    }

    // A collective goal takes its TTL from Market, like an auction bid.
    @Test
    void collectiveGoalContributionNeedsAPositiveTtl() {
        StudentAccountStub account = account("1000.00", "0.00");

        assertThrows(InvalidHoldTtlException.class, () -> service.createHold(STUDENT, COURSE,
                UUID.randomUUID().toString(), HoldOrderType.COLLECTIVE_PURCHASE, new BigDecimal("10.00"), null));
        CoinHoldEntity hold = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.COLLECTIVE_PURCHASE, new BigDecimal("10.00"), 1800L);

        assertEquals(NOW.plusSeconds(1800), hold.getExpiresAt());
        assertEquals(new BigDecimal("10.00"), account.getReservedBalance());
    }

    // #278 (HU99 T04): Market may ask for up to 16 days for an auction bid; the cap is accepted.
    @Test
    void anAuctionBidOverItsCapIsRejectedAndTheCapItselfIsAccepted() {
        assertCap(HoldOrderType.AUCTION_BID, MAX_TTL);
    }

    // #310: a collective goal lasts up to two months, so its cap is its own and not the auction's.
    @Test
    void aCollectiveContributionOverItsCapIsRejectedAndTheCapItselfIsAccepted() {
        assertCap(HoldOrderType.COLLECTIVE_PURCHASE, COLLECTIVE_MAX_TTL);
    }

    @Test
    void aCollectiveContributionMayLastLongerThanAnAuctionBid() {
        account("1000.00", "0.00");

        CoinHoldEntity hold = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.COLLECTIVE_PURCHASE, new BigDecimal("10.00"), MAX_TTL + 1);

        assertEquals(NOW.plusSeconds(MAX_TTL + 1), hold.getExpiresAt());
        assertThrows(InvalidHoldTtlException.class, () -> service.createHold(STUDENT, COURSE,
                UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID, new BigDecimal("10.00"), MAX_TTL + 1));
    }

    private void assertCap(HoldOrderType type, long cap) {
        StudentAccountStub account = account("1000.00", "0.00");

        assertThrows(InvalidHoldTtlException.class, () -> service.createHold(STUDENT, COURSE,
                UUID.randomUUID().toString(), type, new BigDecimal("10.00"), cap + 1));
        CoinHoldEntity hold = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(), type,
                new BigDecimal("10.00"), cap);

        assertEquals(NOW.plusSeconds(cap), hold.getExpiresAt());
        assertEquals(new BigDecimal("10.00"), account.getReservedBalance());
    }

    // The cap does not apply to a direct purchase: Accounting decides its TTL.
    @Test
    void aDirectPurchaseIgnoresAReceivedTtlOverTheCap() {
        account("1000.00", "0.00");

        CoinHoldEntity hold = service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("10.00"), MAX_TTL + 1);

        assertEquals(NOW.plusSeconds(DIRECT_TTL), hold.getExpiresAt());
    }

    // With a cap configured beyond what an Instant can hold, the overflow is still INVALID_TTL.
    @Test
    void aTtlThatOverflowsTheExpirationIsRejectedEvenUnderAHugeCap() {
        account("1000.00", "0.00");
        HoldTransactionServiceImpl unbounded = new HoldTransactionServiceImpl(accounts, holds, ledger,
                new HoldsProperties(DIRECT_TTL, Long.MAX_VALUE, Long.MAX_VALUE), Clock.fixed(NOW, ZoneOffset.UTC));

        assertThrows(InvalidHoldTtlException.class, () -> unbounded.createHold(STUDENT, COURSE,
                UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID, new BigDecimal("10.00"), Long.MAX_VALUE));
    }

    // ---------- increaseHold ----------

    @Test
    void increaseOfACollectiveGoalContributionSetsTheNewTotalAndReservesOnlyTheDelta() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.COLLECTIVE_PURCHASE, "300.00");

        service.increaseHold(hold.getId(), new BigDecimal("450.00"));

        assertEquals(new BigDecimal("450.00"), hold.getAmount());
        assertEquals(new BigDecimal("450.00"), account.getReservedBalance());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
    }

    @Test
    void increaseHoldSetsTheNewTotalAndReservesOnlyTheDelta() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");

        service.increaseHold(hold.getId(), new BigDecimal("450.00"));

        assertEquals(new BigDecimal("450.00"), hold.getAmount());
        assertEquals(new BigDecimal("450.00"), account.getReservedBalance());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
    }

    @Test
    void increaseOnAnInactiveAccountIsRejectedLikeACreate() {
        StudentAccountStub inactive = new StudentAccountStub(STUDENT, COURSE, false, "1000.00", "300.00");
        when(accounts.lockById(inactive.getAccountId())).thenReturn(inactive);
        CoinHoldEntity hold = stored(inactive, HoldOrderType.AUCTION_BID, "300.00");

        assertThrows(AccountInactiveException.class,
                () -> service.increaseHold(hold.getId(), new BigDecimal("450.00")));
        assertEquals(new BigDecimal("300.00"), hold.getAmount());
        assertEquals(new BigDecimal("300.00"), inactive.getReservedBalance());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void increaseLocksTheAccountBeforeTheHold() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");

        service.increaseHold(hold.getId(), new BigDecimal("400.00"));

        InOrder order = inOrder(accounts, holds);
        order.verify(accounts).lockById(account.getAccountId());
        order.verify(holds).lockById(hold.getId());
    }

    @Test
    void increaseOnADirectPurchaseIsRejected() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "300.00");

        assertThrows(InvalidHoldOrderTypeException.class,
                () -> service.increaseHold(hold.getId(), new BigDecimal("400.00")));
    }

    @Test
    void increaseOnALegacyCasinoBuyInIsRejected() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.CASINO_BUY_IN, "300.00");

        assertThrows(InvalidHoldOrderTypeException.class,
                () -> service.increaseHold(hold.getId(), new BigDecimal("400.00")));
        assertEquals(new BigDecimal("300.00"), account.getReservedBalance());
        assertEquals(new BigDecimal("300.00"), hold.getAmount());
    }

    @Test
    void increaseOnANonPendingHoldIsRejected() {
        StudentAccountStub account = account("1000.00", "0.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");
        hold.release(HoldReleaseReason.AUCTION_LOST, "user");

        assertThrows(InvalidHoldStateException.class,
                () -> service.increaseHold(hold.getId(), new BigDecimal("400.00")));
    }

    @Test
    void increaseToAnEqualOrLowerTotalIsRejected() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");

        assertThrows(InvalidAmountException.class, () -> service.increaseHold(hold.getId(), new BigDecimal("300.00")));
        assertThrows(InvalidAmountException.class, () -> service.increaseHold(hold.getId(), new BigDecimal("200.00")));
        assertEquals(new BigDecimal("300.00"), account.getReservedBalance());
    }

    @Test
    void increaseWhoseDeltaIsNotCoveredIsRejected() {
        StudentAccountStub account = account("500.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");

        assertThrows(InsufficientBalanceException.class,
                () -> service.increaseHold(hold.getId(), new BigDecimal("500.01")));
        assertEquals(new BigDecimal("300.00"), hold.getAmount());
    }

    @Test
    void increaseOfAMissingHoldIsRejected() {
        UUID missing = UUID.randomUUID();
        when(holds.findById(missing)).thenReturn(Optional.empty());

        assertThrows(HoldNotFoundException.class, () -> service.increaseHold(missing, BigDecimal.TEN));
    }

    @Test
    void increaseWithoutANewTotalIsRejected() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");

        assertThrows(InvalidAmountException.class, () -> service.increaseHold(hold.getId(), null));
        assertEquals(new BigDecimal("300.00"), hold.getAmount());
        assertEquals(new BigDecimal("300.00"), account.getReservedBalance());
    }

    // ---------- confirmHold ----------

    @Test
    void confirmDebitsTotalAndReservedAndRecordsTheLedgerEntry() {
        StudentAccountStub account = account("1000.00", "450.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "450.00");

        service.confirmHold(hold.getId());

        assertEquals(new BigDecimal("550.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("0.00"), account.getReservedBalance());
        assertEquals(HoldStatus.COMMITTED, hold.getStatus());
        verify(ledger).appendDebitEntry(eq(account.getAccountId()), eq(new BigDecimal("450.00")),
                eq(CoinDebitType.AUCTION_WIN_DEBIT), eq(hold.getOrderId()), anyString());
    }

    // #453: a losing bid of an auction where losing bids pay is charged with its own type.
    @Test
    void aLosingBidConfirmationIsALosingBidDebitWithTheSameAmount() {
        StudentAccountStub account = account("1000.00", "450.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "450.00");

        service.confirmHold(hold.getId(), AuctionSettlement.AUCTION_LOST);

        assertEquals(new BigDecimal("550.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("0.00"), account.getReservedBalance());
        assertEquals(HoldStatus.COMMITTED, hold.getStatus());
        verify(ledger).appendDebitEntry(eq(account.getAccountId()), eq(new BigDecimal("450.00")),
                eq(CoinDebitType.AUCTION_LOSING_BID_DEBIT), eq(hold.getOrderId()), anyString());
    }

    @Test
    void anAuctionWonSettlementIsTheSameWinDebitAsNoSettlement() {
        StudentAccountStub account = account("1000.00", "450.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "450.00");

        service.confirmHold(hold.getId(), AuctionSettlement.AUCTION_WON);

        verify(ledger).appendDebitEntry(eq(account.getAccountId()), eq(new BigDecimal("450.00")),
                eq(CoinDebitType.AUCTION_WIN_DEBIT), eq(hold.getOrderId()), anyString());
    }

    // A settlement only makes sense for a bid: on a direct purchase it is rejected, not ignored.
    @ParameterizedTest
    @EnumSource(AuctionSettlement.class)
    void aSettlementOnADirectPurchaseIsRejectedWithoutAnyEntry(AuctionSettlement settlement) {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        assertThrows(InvalidHoldOrderTypeException.class, () -> service.confirmHold(hold.getId(), settlement));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("100.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("40.00"), account.getReservedBalance());
        verify(accounts, never()).saveLocked(any());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(AuctionSettlement.class)
    void aSettlementOnALegacyCasinoBuyInIsRejectedWithoutAnyEntry(AuctionSettlement settlement) {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.CASINO_BUY_IN, "40.00");

        assertThrows(InvalidHoldOrderTypeException.class, () -> service.confirmHold(hold.getId(), settlement));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    // Legacy: casino feature removed. Its debit is no longer written, so a historical hold cannot be confirmed.
    @Test
    void aLegacyCasinoBuyInCannotBeConfirmed() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.CASINO_BUY_IN, "40.00");

        assertThrows(InvalidHoldOrderTypeException.class, () -> service.confirmHold(hold.getId()));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("100.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("40.00"), account.getReservedBalance());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void aSettlementOnACollectiveContributionIsRejectedLikeAnyConfirm() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.COLLECTIVE_PURCHASE, "40.00");

        assertThrows(InvalidHoldOrderTypeException.class,
                () -> service.confirmHold(hold.getId(), AuctionSettlement.AUCTION_LOST));
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void directPurchaseConfirmationIsADirectPurchaseDebit() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        service.confirmHold(hold.getId());

        verify(ledger).appendDebitEntry(eq(account.getAccountId()), eq(new BigDecimal("40.00")),
                eq(CoinDebitType.DIRECT_PURCHASE_DEBIT), eq(hold.getOrderId()), anyString());
    }

    @Test
    void confirmSavesTheDeductedAccountBeforeTheLedgerReadsIt() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        service.confirmHold(hold.getId());

        InOrder order = inOrder(accounts, holds, ledger);
        order.verify(accounts).lockById(account.getAccountId());
        order.verify(holds).lockById(hold.getId());
        order.verify(accounts).saveLocked(account);
        order.verify(ledger).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void confirmOfANonPendingHoldIsRejectedWithoutAnyEntry() {
        StudentAccountStub account = account("100.00", "0.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");
        hold.commit("user");

        assertThrows(InvalidHoldStateException.class, () -> service.confirmHold(hold.getId()));
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    // HU103: an expired hold is not charged, even before the expiration job releases it.
    @Test
    void anExpiredHoldIsNotConfirmedEvenBeforeTheJobReleasesIt() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        HoldExpiredException expired = assertThrows(HoldExpiredException.class,
                () -> serviceAt(hold.getExpiresAt().plusNanos(1000)).confirmHold(hold.getId()));

        assertEquals(hold.getExpiresAt(), expired.getExpiresAt());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("100.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("40.00"), account.getReservedBalance());
        verify(accounts, never()).saveLocked(any());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    // The job releases only after expires_at, so a confirm at that exact instant still charges.
    @Test
    void aHoldIsStillConfirmedAtTheExactInstantItExpires() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        serviceAt(hold.getExpiresAt()).confirmHold(hold.getId());

        assertEquals(HoldStatus.COMMITTED, hold.getStatus());
        assertEquals(new BigDecimal("60.00"), account.getTotalBalance());
    }

    // Same rule as the confirm: a bid past its expiration is not raised before the job releases it.
    @Test
    void anExpiredHoldIsNotIncreasedEvenBeforeTheJobReleasesIt() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");

        HoldExpiredException expired = assertThrows(HoldExpiredException.class,
                () -> serviceAt(hold.getExpiresAt().plusNanos(1000))
                        .increaseHold(hold.getId(), new BigDecimal("450.00")));

        assertEquals(hold.getExpiresAt(), expired.getExpiresAt());
        assertEquals(new BigDecimal("300.00"), hold.getAmount());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("300.00"), account.getReservedBalance());
        verify(accounts, never()).saveLocked(any());
    }

    // The same edge as the confirm: at the exact instant it expires a hold is still alive.
    @Test
    void aHoldIsStillIncreasedAtTheExactInstantItExpires() {
        StudentAccountStub account = account("1000.00", "300.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "300.00");

        serviceAt(hold.getExpiresAt()).increaseHold(hold.getId(), new BigDecimal("450.00"));

        assertEquals(new BigDecimal("450.00"), hold.getAmount());
        assertEquals(new BigDecimal("450.00"), account.getReservedBalance());
    }

    // An expired hold is still INVALID_HOLD_STATE for Market, the answer it already handles.
    @Test
    void anExpiredHoldIsAnInvalidHoldState() {
        assertInstanceOf(InvalidHoldStateException.class, new HoldExpiredException(UUID.randomUUID(), NOW));
    }

    // A collective goal is charged as a whole (HU103), never one contribution at a time.
    @Test
    void aCollectiveGoalContributionIsNotConfirmedOnItsOwn() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.COLLECTIVE_PURCHASE, "40.00");

        assertThrows(InvalidHoldOrderTypeException.class, () -> service.confirmHold(hold.getId()));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("100.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("40.00"), account.getReservedBalance());
        verify(accounts, never()).saveLocked(any());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    // The other side of the rule above: the batch is the only way a contribution is debited.
    @Test
    void aReachedGoalChargesTheContributionAsACollectivePurchase() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.COLLECTIVE_PURCHASE, "40.00");

        service.chargeCollectiveContribution(hold.getId(), CollectiveSettlement.GOAL_REACHED);

        assertEquals(new BigDecimal("60.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("0.00"), account.getReservedBalance());
        assertEquals(HoldStatus.COMMITTED, hold.getStatus());
        verify(ledger).appendDebitEntry(eq(account.getAccountId()), eq(new BigDecimal("40.00")),
                eq(CoinDebitType.COLLECTIVE_PURCHASE_DEBIT), eq(hold.getOrderId()), anyString());
    }

    @Test
    void aForfeitedGoalChargesTheContributionWithItsOwnDebitType() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.COLLECTIVE_PURCHASE, "40.00");

        service.chargeCollectiveContribution(hold.getId(), CollectiveSettlement.GOAL_FORFEITED);

        verify(ledger).appendDebitEntry(eq(account.getAccountId()), eq(new BigDecimal("40.00")),
                eq(CoinDebitType.COLLECTIVE_FORFEIT_DEBIT), eq(hold.getOrderId()), anyString());
    }

    // The batch must never debit a direct purchase or an auction bid by mistake.
    @ParameterizedTest
    @EnumSource(value = HoldOrderType.class, names = {"DIRECT_PURCHASE", "AUCTION_BID"})
    void onlyACollectiveContributionIsChargedThroughTheBatch(HoldOrderType notCollective) {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, notCollective, "40.00");

        assertThrows(InvalidHoldOrderTypeException.class,
                () -> service.chargeCollectiveContribution(hold.getId(), CollectiveSettlement.GOAL_REACHED));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("100.00"), account.getTotalBalance());
        verify(accounts, never()).saveLocked(any());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void negativeBalanceFromTheLedgerLeavesTheHoldPending() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");
        when(ledger.appendDebitEntry(any(), any(), any(), any(), any()))
                .thenThrow(new NegativeBalanceDebitException("negative"));

        assertThrows(NegativeBalanceDebitException.class, () -> service.confirmHold(hold.getId()));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
    }

    @Test
    void reservedBalanceThatDoesNotCoverThePendingHoldStopsTheConfirmation() {
        StudentAccountStub account = account("100.00", "10.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        UncoveredHoldLogs.assertUncovered(() -> service.confirmHold(hold.getId()), hold);
        assertEquals(new BigDecimal("10.00"), account.getReservedBalance());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void confirmOfAMissingHoldIsRejectedBeforeLockingAnyAccount() {
        UUID missing = UUID.randomUUID();
        when(holds.findById(missing)).thenReturn(Optional.empty());

        assertThrows(HoldNotFoundException.class, () -> service.confirmHold(missing));
        verify(accounts, never()).lockById(any());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void aHoldThatVanishesBeforeItsLockIsNotConfirmed() {
        StudentAccountStub account = account("100.00", "40.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");
        when(holds.lockById(hold.getId())).thenReturn(Optional.empty());

        assertThrows(HoldNotFoundException.class, () -> service.confirmHold(hold.getId()));
        assertEquals(new BigDecimal("100.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("40.00"), account.getReservedBalance());
        verify(accounts, never()).saveLocked(any());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    // ---------- releaseHold ----------

    @Test
    void releaseReturnsTheReserveWithoutTouchingTheTotal() {
        StudentAccountStub account = account("1000.00", "450.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "450.00");

        service.releaseHold(hold.getId(), HoldReleaseReason.AUCTION_LOST);

        assertEquals(new BigDecimal("0.00"), account.getReservedBalance());
        assertEquals(new BigDecimal("1000.00"), account.getTotalBalance());
        assertEquals(HoldStatus.RELEASED, hold.getStatus());
        assertEquals(HoldReleaseReason.AUCTION_LOST, hold.getReleaseReason());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void aLegacyCasinoBuyInIsStillReleasedWithoutAnyEntry() {
        StudentAccountStub account = account("1000.00", "50.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.CASINO_BUY_IN, "50.00");

        service.releaseHold(hold.getId(), HoldReleaseReason.PURCHASE_NOT_COMPLETED);

        assertEquals(new BigDecimal("0.00"), account.getReservedBalance());
        assertEquals(new BigDecimal("1000.00"), account.getTotalBalance());
        assertEquals(HoldStatus.RELEASED, hold.getStatus());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void releaseOfANonPendingHoldIsRejected() {
        StudentAccountStub account = account("1000.00", "0.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "450.00");
        hold.release(HoldReleaseReason.AUCTION_LOST, "user");

        assertThrows(InvalidHoldStateException.class,
                () -> service.releaseHold(hold.getId(), HoldReleaseReason.AUCTION_CANCELLED));
        assertEquals(HoldReleaseReason.AUCTION_LOST, hold.getReleaseReason());
    }

    @Test
    void releaseLocksTheAccountBeforeTheHoldAndSavesTheAccount() {
        StudentAccountStub account = account("1000.00", "450.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "450.00");

        service.releaseHold(hold.getId(), HoldReleaseReason.AUCTION_LOST);

        InOrder order = inOrder(accounts, holds);
        order.verify(accounts).lockById(account.getAccountId());
        order.verify(holds).lockById(hold.getId());
        order.verify(accounts).saveLocked(account);
    }

    @Test
    void reservedBalanceThatDoesNotCoverThePendingHoldStopsTheRelease() {
        StudentAccountStub account = account("100.00", "10.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        UncoveredHoldLogs.assertUncovered(
                () -> service.releaseHold(hold.getId(), HoldReleaseReason.PURCHASE_NOT_COMPLETED), hold);
        assertEquals(new BigDecimal("10.00"), account.getReservedBalance());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void releaseOfAMissingHoldIsRejectedBeforeLockingAnyAccount() {
        UUID missing = UUID.randomUUID();
        when(holds.findById(missing)).thenReturn(Optional.empty());

        assertThrows(HoldNotFoundException.class,
                () -> service.releaseHold(missing, HoldReleaseReason.PURCHASE_NOT_COMPLETED));
        verify(accounts, never()).lockById(any());
    }

    @Test
    void releaseWithoutAReasonIsRejectedBeforeLockingAnything() {
        StudentAccountStub account = account("1000.00", "450.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "450.00");

        assertThrows(NullPointerException.class, () -> service.releaseHold(hold.getId(), null));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("450.00"), account.getReservedBalance());
        verify(accounts, never()).lockById(any());
    }

    // reservedBalance above totalBalance is a broken invariant, never a business rejection.
    @Test
    void aConfirmWithTheReserveAboveTheTotalLeavesACriticalLineAndWritesNothing() {
        StudentAccountStub account = account("50.00", "80.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "30.00");

        assertBrokenReserve(() -> service.confirmHold(hold.getId()));

        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(new BigDecimal("50.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("80.00"), account.getReservedBalance());
        verify(ledger, never()).appendDebitEntry(any(), any(), any(), any(), any());
    }

    @Test
    void aCreateWithTheReserveAboveTheTotalLeavesACriticalLineAndWritesNothing() {
        StudentAccountStub account = account("50.00", "80.00");

        assertBrokenReserve(() -> create("10.00", null));

        assertEquals(new BigDecimal("80.00"), account.getReservedBalance());
        verify(holds, never()).insert(any());
    }

    @Test
    void anIncreaseWithTheReserveAboveTheTotalLeavesACriticalLineAndWritesNothing() {
        StudentAccountStub account = account("50.00", "80.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.AUCTION_BID, "30.00");

        assertBrokenReserve(() -> service.increaseHold(hold.getId(), new BigDecimal("40.00")));

        assertEquals(new BigDecimal("30.00"), hold.getAmount());
        assertEquals(new BigDecimal("80.00"), account.getReservedBalance());
    }

    @Test
    void aReserveEqualToTheTotalIsNotABrokenInvariant() {
        StudentAccountStub account = account("100.00", "100.00");
        CoinHoldEntity hold = stored(account, HoldOrderType.DIRECT_PURCHASE, "100.00");

        service.confirmHold(hold.getId());

        assertEquals(HoldStatus.COMMITTED, hold.getStatus());
        assertEquals(0, BigDecimal.ZERO.compareTo(account.getReservedBalance()));
        assertEquals(0, BigDecimal.ZERO.compareTo(account.getTotalBalance()));
    }

    @Test
    void aNegativeTotalWithNothingReservedIsAnInsufficientBalanceNotACriticalLine() {
        // A coins reversal without PENDING holds can leave totalBalance negative (#516, HOLD-02):
        // the purchase is a plain business rejection, never a broken invariant.
        StudentAccountStub account = account("-50.00", "0.00");

        try (LogCapture captured = LogCapture.start(RESERVES_LOGGER, Level.ERROR)) {
            assertThrows(InsufficientBalanceException.class, () -> create("10.00", null));
            assertTrue(captured.messages().isEmpty(), "unexpected error log: " + captured.messages());
        }

        assertEquals(0, BigDecimal.ZERO.compareTo(account.getReservedBalance()));
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void aPositiveReserveOverANegativeTotalIsStillABrokenInvariant() {
        StudentAccountStub account = account("-50.00", "10.00");

        assertBrokenReserve(() -> create("10.00", null));

        assertEquals(new BigDecimal("10.00"), account.getReservedBalance());
        verify(holds, never()).insert(any());
    }

    private void assertBrokenReserve(Executable operation) {
        try (LogCapture captured = LogCapture.start(RESERVES_LOGGER, Level.ERROR)) {
            assertThrows(NegativeBalanceDebitException.class, operation);
            assertEquals(1, captured.messages().size());
            assertTrue(captured.messages().get(0).startsWith("CRITICAL"), captured.messages().get(0));
        }
        verify(accounts, never()).saveLocked(any());
    }

    // ---------- recordRejectedPurchase ----------

    @Test
    void recordRejectedPurchaseCreatesReleasedHoldWithoutTouchingBalances() {
        StudentAccountStub account = account("1000.00", "200.00");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));
        String order = UUID.randomUUID().toString();
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 500);

        CoinHoldEntity hold = service.recordRejectedPurchase(STUDENT, COURSE, order,
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"), reference);

        assertNotNull(hold);
        assertEquals(HoldStatus.RELEASED, hold.getStatus());
        assertEquals(HoldReleaseReason.PURCHASE_REJECTED, hold.getReleaseReason());
        assertEquals("offer-1", hold.getOfferId());
        assertEquals(Integer.valueOf(500), hold.getCreditsQuantity());
        assertEquals(new BigDecimal("40.00"), hold.getAmount());
        assertEquals(order, hold.getOrderId());
        assertEquals(HoldOrderType.DIRECT_PURCHASE, hold.getOrderType());
        assertEquals(STUDENT, hold.getStudentId());
        assertEquals(COURSE, hold.getCourseId());
        assertEquals(account.getAccountId(), hold.getAccountId());
        assertEquals(NOW, hold.getExpiresAt());

        assertEquals(new BigDecimal("1000.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("200.00"), account.getReservedBalance());
        verify(holds).insert(hold);
        verify(accounts, never()).saveLocked(any());
    }

    @ParameterizedTest
    @EnumSource(value = HoldOrderType.class, names = "DIRECT_PURCHASE", mode = EnumSource.Mode.EXCLUDE)
    void recordRejectedPurchaseDoesNothingWhenOrderTypeIsNotDirectPurchase(HoldOrderType nonDirectType) {
        StudentAccountStub account = account("1000.00", "200.00");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 500);

        CoinHoldEntity hold = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                nonDirectType, new BigDecimal("40.00"), reference);

        assertNull(hold);
        assertEquals(new BigDecimal("1000.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("200.00"), account.getReservedBalance());
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void recordRejectedPurchaseDoesNothingWhenOrderTypeIsNull() {
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 500);
        CoinHoldEntity hold = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                null, new BigDecimal("40.00"), reference);

        assertNull(hold);
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void recordRejectedPurchaseDoesNothingWhenReferenceOrOfferIdIsNull() {
        StudentAccountStub account = account("1000.00", "200.00");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));

        CoinHoldEntity holdNullRef = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"), null);
        CoinHoldEntity holdNoneRef = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"), HoldPurchaseReference.NONE);

        assertNull(holdNullRef);
        assertNull(holdNoneRef);
        assertEquals(new BigDecimal("1000.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("200.00"), account.getReservedBalance());
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void recordRejectedPurchaseDoesNothingWhenAmountIsNotPositive() {
        StudentAccountStub account = account("1000.00", "200.00");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 500);

        CoinHoldEntity holdNull = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, null, reference);
        CoinHoldEntity holdZero = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, BigDecimal.ZERO, reference);
        CoinHoldEntity holdNeg = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("-10.00"), reference);

        assertNull(holdNull);
        assertNull(holdZero);
        assertNull(holdNeg);
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void recordRejectedPurchaseDoesNothingWhenAccountDoesNotExist() {
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.empty());
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 500);

        CoinHoldEntity hold = service.recordRejectedPurchase(STUDENT, COURSE, UUID.randomUUID().toString(),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"), reference);

        assertNull(hold);
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void recordRejectedPurchaseDoesNothingWhenOrderAlreadyHasAHold() {
        StudentAccountStub account = account("1000.00", "200.00");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));
        String order = UUID.randomUUID().toString();
        CoinHoldEntity existingHold = mock(CoinHoldEntity.class);
        when(holds.findByAccountAndOrder(account.getAccountId(), order)).thenReturn(Optional.of(existingHold));
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 500);

        CoinHoldEntity hold = service.recordRejectedPurchase(STUDENT, COURSE, order,
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"), reference);

        assertNull(hold);
        assertEquals(new BigDecimal("1000.00"), account.getTotalBalance());
        assertEquals(new BigDecimal("200.00"), account.getReservedBalance());
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void anAmountTheEntityRefusesIsRejectedForBalanceAndNothingIsRecorded() {
        // Balance check runs before the entity's amount check: 0.001 is refused for balance, and
        // recording it must not throw inside the rejection transaction.
        StudentAccountStub account = account("0.00", "0.00");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));
        String order = UUID.randomUUID().toString();
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 500);
        BigDecimal subCent = new BigDecimal("0.001");

        assertThrows(InsufficientBalanceException.class, () -> service.createHold(STUDENT, COURSE, order,
                HoldOrderType.DIRECT_PURCHASE, subCent, null, reference));
        CoinHoldEntity recorded = service.recordRejectedPurchase(STUDENT, COURSE, order,
                HoldOrderType.DIRECT_PURCHASE, subCent, reference);

        assertNull(recorded);
        verify(holds, never()).insert(any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void recordRejectedPurchaseDoesNothingWhenTheOrderIdentifierIsTooLong() {
        StudentAccountStub account = account("0.00", "0.00");
        when(accounts.findOptionalByKey(new AccountKey(STUDENT, COURSE))).thenReturn(Optional.of(account));

        CoinHoldEntity recorded = service.recordRejectedPurchase(STUDENT, COURSE, "x".repeat(37),
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"), new HoldPurchaseReference("offer-1", 500));

        assertNull(recorded);
        verify(holds, never()).insert(any());
    }

    // ---------- helpers ----------

    private HoldTransactionServiceImpl serviceAt(Instant now) {
        return new HoldTransactionServiceImpl(accounts, holds, ledger, PROPERTIES,
                Clock.fixed(now, ZoneOffset.UTC));
    }

    private void create(String amount, Long ttl) {
        service.createHold(STUDENT, COURSE, UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID,
                new BigDecimal(amount), ttl);
    }

    private StudentAccountStub account(String total, String reserved) {
        StudentAccountStub account = new StudentAccountStub(STUDENT, COURSE, true, total, reserved);
        when(accounts.lockByKey(new AccountKey(STUDENT, COURSE))).thenReturn(account);
        when(accounts.lockById(account.getAccountId())).thenReturn(account);
        return account;
    }

    private CoinHoldEntity stored(StudentAccountStub account, HoldOrderType type, String amount) {
        CoinHoldEntity hold = hold(account, UUID.randomUUID().toString(), type, amount);
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));
        when(holds.lockById(hold.getId())).thenReturn(Optional.of(hold));
        return hold;
    }

    private static CoinHoldEntity hold(StudentAccountStub account, String order, HoldOrderType type, String amount) {
        return CoinHoldEntity.create(new HoldOwner(account.getAccountId(), STUDENT, COURSE),
                new HoldOrder(order, type, new BigDecimal(amount)), NOW.plusSeconds(60), "user");
    }

    private static void moveTo(CoinHoldEntity hold, HoldStatus status) {
        if (status == HoldStatus.COMMITTED) {
            hold.commit("user");
        } else if (status == HoldStatus.RELEASED) {
            hold.release(HoldReleaseReason.PURCHASE_NOT_COMPLETED, "user");
        }
    }
}
