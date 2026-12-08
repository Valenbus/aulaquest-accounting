package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldExpirationException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.catalog.ParameterCatalog;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldExpiryExtensionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersCache;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Extension of the expiration of the holds of an order, with persistence as doubles. */
class HoldExpiryExtensionServiceImplTest {
    private static final String COURSE = "course-1";
    private static final String ORDER = "auction-1";
    private static final Instant NOW = Instant.parse("2026-10-16T12:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(3600);
    private static final long MAX_TTL = 1_382_400L;
    private static final long COLLECTIVE_MAX_TTL = 5_443_200L;
    private static final HoldsProperties PROPERTIES = new HoldsProperties(300L, MAX_TTL, COLLECTIVE_MAX_TTL);

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final CoinHoldRepository holds = mock(CoinHoldRepository.class);
    private final HoldExpiryExtensionServiceImpl service =
            new HoldExpiryExtensionServiceImpl(accounts, holds, PROPERTIES, Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void everyPendingHoldOfTheOrderIsExtendedLockingEachAccountBeforeItsHold() {
        CoinHoldEntity first = pendingOf("student-a", NOW.plusSeconds(60));
        CoinHoldEntity second = pendingOf("student-b", NOW.plusSeconds(120));
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(first, second));

        List<CoinHoldEntity> extended = service.extendExpiry(COURSE, ORDER, LATER);

        assertEquals(2, extended.size());
        assertEquals(LATER, first.getExpiresAt());
        assertEquals(LATER, second.getExpiresAt());
        InOrder order = inOrder(accounts, holds);
        order.verify(accounts).lockById(first.getAccountId());
        order.verify(holds).lockById(first.getId());
        order.verify(accounts).lockById(second.getAccountId());
        order.verify(holds).lockById(second.getId());
    }

    // A single shortening rejects the whole order: no hold is changed.
    @Test
    void anExpirationBeforeACurrentOneRejectsTheWholeOrderWithoutChanges() {
        CoinHoldEntity soon = pendingOf("student-a", NOW.plusSeconds(60));
        CoinHoldEntity late = pendingOf("student-b", NOW.plusSeconds(7200));
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(soon, late));

        assertThrows(InvalidHoldExpirationException.class, () -> service.extendExpiry(COURSE, ORDER, LATER));

        assertEquals(NOW.plusSeconds(60), soon.getExpiresAt());
        assertEquals(NOW.plusSeconds(7200), late.getExpiresAt());
    }

    @Test
    void anExpirationEqualToTheCurrentOneIsAccepted() {
        CoinHoldEntity hold = pendingOf("student-a", LATER);
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(hold));

        assertEquals(List.of(hold), service.extendExpiry(COURSE, ORDER, LATER));
        assertEquals(LATER, hold.getExpiresAt());
    }

    @Test
    void aMissingOrPastExpirationIsRejectedBeforeLockingAnything() {
        assertThrows(InvalidHoldExpirationException.class, () -> service.extendExpiry(COURSE, ORDER, null));
        assertThrows(InvalidHoldExpirationException.class, () -> service.extendExpiry(COURSE, ORDER, NOW));
        assertThrows(InvalidHoldExpirationException.class,
                () -> service.extendExpiry(COURSE, ORDER, NOW.minusSeconds(1)));
        verify(holds, never()).findPendingByCourseOrder(any(), any());
        verify(accounts, never()).lockById(any());
    }

    // Read as PENDING, but resolved before its lock: terminal states are left alone.
    @Test
    void aHoldResolvedBeforeItsLockIsLeftOut() {
        CoinHoldEntity resolved = pendingOf("student-a", NOW.plusSeconds(60));
        CoinHoldEntity pending = pendingOf("student-b", NOW.plusSeconds(60));
        resolved.commit("user");
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(resolved, pending));

        assertEquals(List.of(pending), service.extendExpiry(COURSE, ORDER, LATER));
        assertEquals(NOW.plusSeconds(60), resolved.getExpiresAt());
        assertEquals(LATER, pending.getExpiresAt());
    }

    // A hold already due belongs to the expiration job: it is not brought back.
    @Test
    void aHoldAlreadyDueIsNotExtended() {
        CoinHoldEntity due = pendingOf("student-a", NOW.minusSeconds(1));
        CoinHoldEntity live = pendingOf("student-b", NOW.plusSeconds(60));
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(due, live));

        assertEquals(List.of(live), service.extendExpiry(COURSE, ORDER, LATER));
        assertEquals(NOW.minusSeconds(1), due.getExpiresAt());
    }

    @Test
    void anOrderWithoutPendingHoldsExtendsNothing() {
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of());

        assertEquals(List.of(), service.extendExpiry(COURSE, ORDER, LATER));
        verify(accounts, never()).lockById(any());
    }

    // Review of #261 (Matias, Pablo, Meli): the clock is read again with the locks taken, so
    // a hold that expires while the command waits for them is not brought back.
    @Test
    void aHoldThatExpiresWhileWaitingForTheLockIsNotExtended() {
        MovingClock clock = new MovingClock(NOW);
        HoldExpiryExtensionServiceImpl moving = new HoldExpiryExtensionServiceImpl(accounts, holds, PROPERTIES, clock);
        CoinHoldEntity hold = pendingOf("student-a", NOW.plusSeconds(1));
        when(accounts.lockById(hold.getAccountId())).thenAnswer(invocation -> {
            clock.advance(5);
            return null;
        });
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(hold));

        assertEquals(List.of(), moving.extendExpiry(COURSE, ORDER, LATER));
        assertEquals(NOW.plusSeconds(1), hold.getExpiresAt());
    }

    // expires_at is DATETIME(6): the same instant with nanoseconds, sent again, stays a no-op.
    @Test
    void aNewExpirationIsTruncatedToTheMicrosecondSoARepeatedRequestIsANoOp() {
        CoinHoldEntity hold = pendingOf("student-a", NOW.plusSeconds(60));
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(hold));
        Instant withNanos = LATER.plusNanos(123_456_789);

        service.extendExpiry(COURSE, ORDER, withNanos);
        service.extendExpiry(COURSE, ORDER, withNanos);

        assertEquals(LATER.plusNanos(123_456_000), hold.getExpiresAt());
    }

    // The TTL of a direct purchase is Accounting's: Market cannot stretch it.
    @Test
    void aDirectPurchaseHoldIsLeftOutWithoutLockingItsAccount() {
        CoinHoldEntity direct = pendingOf("student-a", NOW.plusSeconds(60), HoldOrderType.DIRECT_PURCHASE);
        CoinHoldEntity collective = pendingOf("student-b", NOW.plusSeconds(60), HoldOrderType.COLLECTIVE_PURCHASE);
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(direct, collective));

        assertEquals(List.of(collective), service.extendExpiry(COURSE, ORDER, LATER));

        assertEquals(NOW.plusSeconds(60), direct.getExpiresAt());
        verify(accounts, never()).lockById(direct.getAccountId());
        verify(holds, never()).lockById(direct.getId());
    }

    // Legacy: casino feature removed; a historical casino buy-in hold keeps its lifetime, Market cannot stretch it.
    @Test
    void aLegacyCasinoBuyInHoldIsLeftOutWithoutLockingItsAccount() {
        CoinHoldEntity casino = pendingOf("student-a", NOW.plusSeconds(60), HoldOrderType.CASINO_BUY_IN);
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(casino));

        assertEquals(List.of(), service.extendExpiry(COURSE, ORDER, LATER));

        assertEquals(NOW.plusSeconds(60), casino.getExpiresAt());
        verify(accounts, never()).lockById(casino.getAccountId());
        verify(holds, never()).lockById(casino.getId());
    }

    // Beyond every cap there is nothing to look up: rejected before locking anything.
    @Test
    void anExpirationBeyondTheLargestCapIsRejectedBeforeLockingAnything() {
        assertThrows(InvalidHoldExpirationException.class,
                () -> service.extendExpiry(COURSE, ORDER, NOW.plusSeconds(COLLECTIVE_MAX_TTL + 1)));
        verify(holds, never()).findPendingByCourseOrder(any(), any());
    }

    // #278: an auction bid no farther than 16 days from the request. Its type is known once
    // locked, so the order is rejected then, without changing any hold.
    @Test
    void anAuctionExpirationBeyondItsCapIsRejectedWithoutChanges() {
        CoinHoldEntity hold = pendingOf("student-a", NOW.plusSeconds(60));
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(hold));

        assertThrows(InvalidHoldExpirationException.class,
                () -> service.extendExpiry(COURSE, ORDER, NOW.plusSeconds(MAX_TTL + 1)));

        assertEquals(NOW.plusSeconds(60), hold.getExpiresAt());
    }

    // #310: a collective goal lasts up to two months, so it is extended past the auction cap.
    @Test
    void aCollectiveContributionIsExtendedUpToItsOwnCap() {
        CoinHoldEntity hold = pendingOf("student-a", NOW.plusSeconds(60), HoldOrderType.COLLECTIVE_PURCHASE);
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(hold));

        service.extendExpiry(COURSE, ORDER, NOW.plusSeconds(COLLECTIVE_MAX_TTL));

        assertEquals(NOW.plusSeconds(COLLECTIVE_MAX_TTL), hold.getExpiresAt());
    }

    @Test
    void anExpirationExactlyAtTheCapIsAccepted() {
        CoinHoldEntity hold = pendingOf("student-a", NOW.plusSeconds(60));
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(hold));

        service.extendExpiry(COURSE, ORDER, NOW.plusSeconds(MAX_TTL));

        assertEquals(NOW.plusSeconds(MAX_TTL), hold.getExpiresAt());
    }

    // The cap is the one of the organization of the command: with another one's, or with the
    // factory value, an order would stretch past what its organization allows.
    @Test
    void theCapIsTheOneOfTheOrganizationOfTheCommand() {
        HoldParametersCache perOrganization = new HoldParametersCache(PROPERTIES);
        perOrganization.apply(TestOrganizations.TEST_ORGANIZATION_ID, ParameterCatalog.AUCTION_MAX_TTL_KEY, 600L);
        HoldExpiryExtensionServiceImpl extension = new HoldExpiryExtensionServiceImpl(accounts, holds,
                perOrganization, Clock.fixed(NOW, ZoneOffset.UTC));
        CoinHoldEntity hold = pendingOf("student-a", NOW.plusSeconds(60));
        when(holds.findPendingByCourseOrder(COURSE, ORDER)).thenReturn(List.of(hold));

        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            assertThrows(InvalidHoldExpirationException.class, () -> extension.extendExpiry(COURSE, ORDER, LATER));
        }
        assertEquals(NOW.plusSeconds(60), hold.getExpiresAt());

        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.OTHER)) {
            assertEquals(List.of(hold), extension.extendExpiry(COURSE, ORDER, LATER));
        }
        assertEquals(LATER, hold.getExpiresAt());
    }

    /** A PENDING hold of the order in its own account, both found by their locks. */
    private CoinHoldEntity pendingOf(String student, Instant expiresAt) {
        return pendingOf(student, expiresAt, HoldOrderType.AUCTION_BID);
    }

    private CoinHoldEntity pendingOf(String student, Instant expiresAt, HoldOrderType type) {
        StudentAccountStub owner = new StudentAccountStub(student, COURSE, true, "1000.00", "10.00");
        when(accounts.lockById(owner.getAccountId())).thenReturn(owner);
        CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(owner.getAccountId(), student, COURSE),
                new HoldOrder(ORDER, type, new BigDecimal("10.00")), expiresAt, "user");
        when(holds.lockById(hold.getId())).thenReturn(Optional.of(hold));
        return hold;
    }

    /** A clock the test moves forward, to expire a hold while its lock is awaited. */
    private static final class MovingClock extends Clock {
        private Instant now;

        MovingClock(Instant start) {
            now = start;
        }

        void advance(long seconds) {
            now = now.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
