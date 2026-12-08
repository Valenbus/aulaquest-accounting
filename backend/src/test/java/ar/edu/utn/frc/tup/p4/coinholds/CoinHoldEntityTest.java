package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldExpirationException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the coin hold state machine and amount rules, without a database. */
class CoinHoldEntityTest {
    private static final String CREATOR = "00000000-0000-0000-0000-00000000c0de";
    private static final String UPDATER = "00000000-0000-0000-0000-0000000000aa";
    private static final HoldOwner OWNER = new HoldOwner(UUID.randomUUID(), "student-1", "course-1");
    private static final Instant EXPIRATION = Instant.parse("2026-10-01T12:00:00Z");

    @Test
    void createStartsPendingWithExactAmountAndAuditUser() {
        CoinHoldEntity hold = create(HoldOrderType.DIRECT_PURCHASE, "10");
        assertNotNull(hold.getId());
        assertEquals(OWNER.accountId(), hold.getAccountId());
        assertEquals("student-1", hold.getStudentId());
        assertEquals("course-1", hold.getCourseId());
        assertEquals("order-1", hold.getOrderId());
        assertEquals(HoldOrderType.DIRECT_PURCHASE, hold.getOrderType());
        assertEquals(new BigDecimal("10.00"), hold.getAmount());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertNull(hold.getReleaseReason());
        assertEquals(EXPIRATION, hold.getExpiresAt());
        assertEquals(CREATOR, hold.getCreatedUser());
        assertEquals(CREATOR, hold.getLastUpdatedUser());
        assertTrue(hold.isActive());
    }

    @Test
    void createGeneratesADistinctIdentifierForEveryHold() {
        assertNotEquals(create(HoldOrderType.DIRECT_PURCHASE, "1").getId(),
                create(HoldOrderType.DIRECT_PURCHASE, "1").getId());
    }

    @Test
    void createAcceptsTrailingZerosBeyondCents() {
        assertEquals(new BigDecimal("5.00"), create(HoldOrderType.DIRECT_PURCHASE, "5.000").getAmount());
    }

    @Test
    void createRejectsMissingZeroNegativeSubCentAndOversizedAmounts() {
        assertThrows(InvalidAmountException.class, () -> CoinHoldEntity.create(OWNER,
                new HoldOrder("order-1", HoldOrderType.DIRECT_PURCHASE, null), EXPIRATION, CREATOR));
        for (String invalid : new String[] {"0", "0.00", "-1.00", "1.001", "12345678901.00"}) {
            InvalidAmountException error = assertThrows(InvalidAmountException.class,
                    () -> create(HoldOrderType.DIRECT_PURCHASE, invalid));
            assertEquals(new BigDecimal(invalid), error.getAmount());
        }
    }

    @Test
    void createRejectsIdentifiersThatDoNotFitCharThirtySix() {
        String tooLong = "x".repeat(37);
        assertThrows(IllegalArgumentException.class, () -> CoinHoldEntity.create(OWNER,
                new HoldOrder(tooLong, HoldOrderType.DIRECT_PURCHASE, BigDecimal.ONE), EXPIRATION, CREATOR));
        assertThrows(IllegalArgumentException.class, () -> CoinHoldEntity.create(OWNER,
                new HoldOrder(" ", HoldOrderType.DIRECT_PURCHASE, BigDecimal.ONE), EXPIRATION, CREATOR));
        assertThrows(IllegalArgumentException.class, () -> CoinHoldEntity.create(
                new HoldOwner(UUID.randomUUID(), tooLong, "course-1"),
                new HoldOrder("order-1", HoldOrderType.DIRECT_PURCHASE, BigDecimal.ONE), EXPIRATION, CREATOR));
    }

    @Test
    void increaseToSetsTheNewTotalInsteadOfAddingIt() {
        CoinHoldEntity hold = create(HoldOrderType.AUCTION_BID, "10.00");
        hold.increaseTo(new BigDecimal("15"), UPDATER);
        hold.increaseTo(new BigDecimal("15.50"), UPDATER);
        assertEquals(new BigDecimal("15.50"), hold.getAmount());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(UPDATER, hold.getLastUpdatedUser());
        assertEquals(CREATOR, hold.getCreatedUser());
    }

    @Test
    void increaseToRejectsAnEqualOrLowerTotalWithoutChangingTheHold() {
        CoinHoldEntity hold = create(HoldOrderType.AUCTION_BID, "10.00");
        assertThrows(InvalidAmountException.class, () -> hold.increaseTo(new BigDecimal("10.00"), UPDATER));
        assertThrows(InvalidAmountException.class, () -> hold.increaseTo(new BigDecimal("9.99"), UPDATER));
        assertEquals(new BigDecimal("10.00"), hold.getAmount());
        assertEquals(CREATOR, hold.getLastUpdatedUser());
    }

    // The entity repeats the service filter: both must accept the collective goal.
    @Test
    void increaseToSetsTheNewTotalOfACollectiveGoalContribution() {
        CoinHoldEntity hold = create(HoldOrderType.COLLECTIVE_PURCHASE, "10.00");
        hold.increaseTo(new BigDecimal("25.00"), UPDATER);
        assertEquals(new BigDecimal("25.00"), hold.getAmount());
        assertEquals(HoldStatus.PENDING, hold.getStatus());
        assertEquals(UPDATER, hold.getLastUpdatedUser());
    }

    @Test
    void extendExpirationMovesItLaterButNeverEarlierNorOnAResolvedHold() {
        CoinHoldEntity hold = create(HoldOrderType.AUCTION_BID, "10.00");
        Instant later = EXPIRATION.plusSeconds(3600);

        assertThrows(InvalidHoldExpirationException.class,
                () -> hold.extendExpiration(EXPIRATION.minusSeconds(1), UPDATER));
        assertEquals(EXPIRATION, hold.getExpiresAt());

        hold.extendExpiration(later, UPDATER);
        assertEquals(later, hold.getExpiresAt());
        assertEquals(UPDATER, hold.getLastUpdatedUser());

        hold.commit(CREATOR);
        assertThrows(InvalidHoldStateException.class,
                () -> hold.extendExpiration(later.plusSeconds(60), UPDATER));
        assertEquals(later, hold.getExpiresAt());
    }

    @Test
    void increaseToRejectsADirectPurchase() {
        CoinHoldEntity hold = create(HoldOrderType.DIRECT_PURCHASE, "10.00");
        assertThrows(IllegalStateException.class, () -> hold.increaseTo(new BigDecimal("20.00"), UPDATER));
        assertEquals(new BigDecimal("10.00"), hold.getAmount());
    }

    @Test
    void commitMovesThePendingHoldToCommittedWithoutAReleaseReason() {
        CoinHoldEntity hold = create(HoldOrderType.DIRECT_PURCHASE, "10.00");
        hold.commit(UPDATER);
        assertEquals(HoldStatus.COMMITTED, hold.getStatus());
        assertNull(hold.getReleaseReason());
        assertEquals(UPDATER, hold.getLastUpdatedUser());
    }

    @Test
    void releaseMovesThePendingHoldToReleasedWithItsReason() {
        CoinHoldEntity hold = create(HoldOrderType.AUCTION_BID, "10.00");
        hold.release(HoldReleaseReason.AUCTION_LOST, UPDATER);
        assertEquals(HoldStatus.RELEASED, hold.getStatus());
        assertEquals(HoldReleaseReason.AUCTION_LOST, hold.getReleaseReason());
        assertEquals(UPDATER, hold.getLastUpdatedUser());
    }

    @Test
    void releaseRequiresAReasonAndLeavesTheHoldPending() {
        CoinHoldEntity hold = create(HoldOrderType.DIRECT_PURCHASE, "10.00");
        assertThrows(NullPointerException.class, () -> hold.release(null, UPDATER));
        assertEquals(HoldStatus.PENDING, hold.getStatus());
    }

    @Test
    void committedHoldRejectsEveryTransition() {
        CoinHoldEntity hold = create(HoldOrderType.AUCTION_BID, "10.00");
        hold.commit(UPDATER);
        assertTerminal(hold, HoldStatus.COMMITTED);
    }

    @Test
    void releasedHoldRejectsEveryTransition() {
        CoinHoldEntity hold = create(HoldOrderType.AUCTION_BID, "10.00");
        hold.release(HoldReleaseReason.TTL_EXPIRED, UPDATER);
        assertTerminal(hold, HoldStatus.RELEASED);
        assertEquals(HoldReleaseReason.TTL_EXPIRED, hold.getReleaseReason());
    }

    private static void assertTerminal(CoinHoldEntity hold, HoldStatus terminal) {
        InvalidHoldStateException error = assertThrows(InvalidHoldStateException.class, () -> hold.commit(UPDATER));
        assertEquals(hold.getId(), error.getHoldId());
        assertEquals(terminal, error.getCurrentStatus());
        assertThrows(InvalidHoldStateException.class,
                () -> hold.release(HoldReleaseReason.AUCTION_CANCELLED, UPDATER));
        assertThrows(InvalidHoldStateException.class, () -> hold.increaseTo(new BigDecimal("99.00"), UPDATER));
        assertEquals(terminal, hold.getStatus());
        assertEquals(new BigDecimal("10.00"), hold.getAmount());
    }

    private static CoinHoldEntity create(HoldOrderType type, String amount) {
        return CoinHoldEntity.create(OWNER, new HoldOrder("order-1", type, new BigDecimal(amount)),
                EXPIRATION, CREATOR);
    }
}
