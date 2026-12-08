package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Invariants of the life hold state machine that live in the entity. */
class LifeHoldEntityTest {
    private static final String CREATOR = "11111111-1111-1111-1111-111111111111";
    private static final String UPDATER = "22222222-2222-2222-2222-222222222222";

    @Test
    void opensPendingWithOneLifeAndNoReleaseReason() {
        LifeHoldEntity hold = pending();
        assertEquals(LifeHoldStatus.PENDING, hold.getStatus());
        assertEquals(1, hold.getQuantity());
        assertNull(hold.getReleaseReason());
        assertEquals(CREATOR, hold.getCreatedUser());
        assertEquals(CREATOR, hold.getLastUpdatedUser());
        assertTrue(hold.isActive());
        assertTrue(hold.isPending());
    }

    @ParameterizedTest
    @EnumSource(LifeHoldReleaseReason.class)
    void releaseStoresTheReasonAndTheActor(LifeHoldReleaseReason reason) {
        LifeHoldEntity hold = pending();
        hold.release(reason, UPDATER);
        assertEquals(LifeHoldStatus.RELEASED, hold.getStatus());
        assertEquals(reason, hold.getReleaseReason());
        assertEquals(UPDATER, hold.getLastUpdatedUser());
        assertEquals(CREATOR, hold.getCreatedUser());
    }

    @Test
    void commitKeepsReleaseReasonNull() {
        LifeHoldEntity hold = pending();
        hold.commit(UPDATER);
        assertEquals(LifeHoldStatus.COMMITTED, hold.getStatus());
        assertNull(hold.getReleaseReason());
        assertEquals(UPDATER, hold.getLastUpdatedUser());
    }

    @Test
    void committedHoldRejectsEveryTransition() {
        LifeHoldEntity hold = pending();
        hold.commit(UPDATER);
        assertThrows(LifeHoldInvalidStateException.class, () -> hold.commit(UPDATER));
        LifeHoldInvalidStateException error = assertThrows(LifeHoldInvalidStateException.class,
                () -> hold.release(LifeHoldReleaseReason.CHALLENGE_ABORTED, UPDATER));
        assertEquals(LifeHoldStatus.COMMITTED, error.getCurrentStatus());
        assertEquals(hold.getId(), error.getLifeHoldId());
        assertEquals(LifeHoldStatus.COMMITTED, hold.getStatus());
        assertNull(hold.getReleaseReason());
    }

    @Test
    void releasedHoldRejectsEveryTransitionAndKeepsItsReason() {
        LifeHoldEntity hold = pending();
        hold.release(LifeHoldReleaseReason.CHALLENGE_APPROVED, UPDATER);
        assertThrows(LifeHoldInvalidStateException.class, () -> hold.commit(UPDATER));
        assertThrows(LifeHoldInvalidStateException.class,
                () -> hold.release(LifeHoldReleaseReason.CHALLENGE_ABORTED, UPDATER));
        assertEquals(LifeHoldStatus.RELEASED, hold.getStatus());
        assertEquals(LifeHoldReleaseReason.CHALLENGE_APPROVED, hold.getReleaseReason());
    }

    @Test
    void releaseRequiresAReason() {
        LifeHoldEntity hold = pending();
        assertThrows(IllegalArgumentException.class, () -> hold.release(null, UPDATER));
        assertTrue(hold.isPending());
    }

    @Test
    void openRejectsMissingOrOversizedValues() {
        UUID id = UUID.randomUUID();
        UUID account = UUID.randomUUID();
        String tooLong = "x".repeat(37);
        assertThrows(IllegalArgumentException.class,
                () -> LifeHoldEntity.open(null, account, "s", "c", "ch", CREATOR));
        assertThrows(IllegalArgumentException.class,
                () -> LifeHoldEntity.open(id, null, "s", "c", "ch", CREATOR));
        assertThrows(IllegalArgumentException.class,
                () -> LifeHoldEntity.open(id, account, " ", "c", "ch", CREATOR));
        assertThrows(IllegalArgumentException.class,
                () -> LifeHoldEntity.open(id, account, "s", "c", tooLong, CREATOR));
        assertThrows(IllegalArgumentException.class,
                () -> LifeHoldEntity.open(id, account, "s", "c", "ch", null));
    }

    private static LifeHoldEntity pending() {
        return LifeHoldEntity.open(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), CREATOR);
    }
}
