package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerEventType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A manual grant is the only ordinary movement that names a person, and it has to. */
class CoinsLedgerManualGrantTest {

    private static final UUID ACTOR = UUID.randomUUID();
    private static final BigDecimal TEN = new BigDecimal("10.00");
    private static final String REASON = "Clase 12";

    private static CoinsLedgerEntryEntity entry(CoinMovementType type, BigDecimal amount, UUID reversalOf, UUID actor,
                                                ActorRole role, String note) {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), UUID.randomUUID(), amount, TEN, type, "grant-1",
                reversalOf, actor, role, note, ACTOR.toString());
    }

    @Test
    void aCreditIsPositiveAndKeepsWhoAndWhy() {
        CoinsLedgerEntryEntity entry = entry(CoinMovementType.MANUAL_GRANT_CREDIT, TEN, null, ACTOR,
                ActorRole.PROFESSOR, REASON);

        assertEquals(ACTOR, entry.getPerformedByActorId());
        assertEquals(ActorRole.PROFESSOR, entry.getPerformedByActorRole());
        assertEquals(REASON, entry.getDescription());
    }

    @Test
    void theSignFollowsTheType() {
        entry(CoinMovementType.MANUAL_GRANT_DEBIT, TEN.negate(), null, ACTOR, ActorRole.ADMIN, REASON);

        assertThrows(InvalidLedgerAmountException.class,
                () -> entry(CoinMovementType.MANUAL_GRANT_CREDIT, TEN.negate(), null, ACTOR, ActorRole.ADMIN, REASON));
        assertThrows(InvalidLedgerAmountException.class,
                () -> entry(CoinMovementType.MANUAL_GRANT_DEBIT, TEN, null, ACTOR, ActorRole.ADMIN, REASON));
        assertThrows(InvalidLedgerAmountException.class,
                () -> entry(CoinMovementType.MANUAL_GRANT_CREDIT, BigDecimal.ZERO, null, ACTOR, ActorRole.ADMIN, REASON));
    }

    @Test
    void theActorRoleAndReasonAreMandatory() {
        for (CoinMovementType type : new CoinMovementType[] {CoinMovementType.MANUAL_GRANT_CREDIT,
            CoinMovementType.MANUAL_GRANT_DEBIT}) {
            BigDecimal amount = type == CoinMovementType.MANUAL_GRANT_CREDIT ? TEN : TEN.negate();
            assertThrows(RuntimeException.class, () -> entry(type, amount, null, null, ActorRole.ADMIN, REASON));
            assertThrows(RuntimeException.class, () -> entry(type, amount, null, ACTOR, null, REASON));
            assertThrows(IllegalArgumentException.class, () -> entry(type, amount, null, ACTOR, ActorRole.ADMIN, " "));
            assertThrows(IllegalArgumentException.class, () -> entry(type, amount, null, ACTOR, ActorRole.ADMIN,
                    "x".repeat(101)));
        }
    }

    @Test
    void itIsNeverACorrectionOfAnotherEntry() {
        assertThrows(IllegalArgumentException.class, () -> entry(CoinMovementType.MANUAL_GRANT_CREDIT, TEN,
                UUID.randomUUID(), ACTOR, ActorRole.ADMIN, REASON));
    }

    @Test
    void everyOtherOrdinaryMovementStillRefusesAnActor() {
        assertThrows(IllegalArgumentException.class, () -> entry(CoinMovementType.CHEST_REWARD_CREDIT, TEN, null,
                ACTOR, ActorRole.ADMIN, null));
    }

    @Test
    void eachTypeResolvesToItsEvent() {
        assertEquals(CoinLedgerEventType.BALANCE_CREDITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.MANUAL_GRANT_CREDIT));
        assertEquals(CoinLedgerEventType.BALANCE_DEBITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.MANUAL_GRANT_DEBIT));
    }
}
