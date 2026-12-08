package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidReversalReasonException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure local ledger entry invariants: signs, scale, actor fields and structure. */
class CoinsLedgerEntryEntityTest {
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final List<CoinMovementType> COLLECTIVE_DEBITS = List.of(
            CoinMovementType.COLLECTIVE_PURCHASE_DEBIT, CoinMovementType.COLLECTIVE_FORFEIT_DEBIT);

    @Test
    void creditKeepsExactScaleAndNeutralReversalFields() {
        CoinsLedgerEntryEntity entry = credit("25.500", "challenge-1", new BigDecimal("125.50"));
        assertEquals(new BigDecimal("25.50"), entry.getAmount());
        assertEquals(new BigDecimal("125.50"), entry.getBalanceAfter());
        assertEquals(CoinMovementType.CHALLENGE_CREDIT, entry.getMovementType());
        assertEquals("challenge-1", entry.getSourceReferenceId());
        assertEquals(ACCOUNT, entry.getAccountId());
        assertTrue(entry.isActive());
        assertNull(entry.getReversionOfId());
        assertNull(entry.getPerformedByActorId());
        assertNull(entry.getPerformedByActorRole());
        assertNull(entry.getDescription());
    }

    @Test
    void debitKeepsNegativeSignAndAllowsNegativeResultingBalance() {
        CoinsLedgerEntryEntity entry = CoinsLedgerEntryEntity.record(
                UUID.randomUUID(), ACCOUNT, new BigDecimal("-40.00"), new BigDecimal("-50.00"),
                CoinMovementType.DIRECT_PURCHASE_DEBIT, "order-1", null, null, null, null, "system");
        assertEquals(new BigDecimal("-40.00"), entry.getAmount());
        assertEquals(new BigDecimal("-50.00"), entry.getBalanceAfter());
    }

    @Test
    void reversalCopiesOppositeAmountAndCarriesActorAudit() {
        UUID original = UUID.fromString("00000000-0000-0000-0000-000000000042");
        UUID admin = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
        CoinsLedgerEntryEntity entry = CoinsLedgerEntryEntity.record(
                UUID.randomUUID(), ACCOUNT, new BigDecimal("40.00"), new BigDecimal("-80.00"),
                CoinMovementType.COINS_REVERSAL, "challenge-1", original, admin, ActorRole.ADMIN,
                "Award was duplicated", "system");
        assertEquals(new BigDecimal("40.00"), entry.getAmount());
        assertEquals(original, entry.getReversionOfId());
        assertEquals(admin, entry.getPerformedByActorId());
        assertEquals(ActorRole.ADMIN, entry.getPerformedByActorRole());
        assertEquals("Award was duplicated", entry.getDescription());
    }

    @Test
    void zeroAmountIsRejected() {
        assertThrows(InvalidLedgerAmountException.class, () -> credit("0", "challenge-1", "0"));
    }

    @Test
    void negativeCreditIsRejected() {
        assertThrows(InvalidLedgerAmountException.class, () -> credit("-5.00", "challenge-1", "0"));
    }

    @Test
    void positiveDebitIsRejected() {
        assertThrows(InvalidLedgerAmountException.class,
                () -> CoinsLedgerEntryEntity.record(
                        UUID.randomUUID(), ACCOUNT, new BigDecimal("5.00"), new BigDecimal("5.00"),
                        CoinMovementType.DIRECT_PURCHASE_DEBIT, "order-1", null, null, null, null, "system"));
    }

    @Test
    void collectiveDebitsAcceptANegativeAmount() {
        for (CoinMovementType movement : COLLECTIVE_DEBITS) {
            CoinsLedgerEntryEntity entry = movementEntry(movement, "-40.00");
            assertEquals(new BigDecimal("-40.00"), entry.getAmount(), movement.name());
            assertEquals(movement, entry.getMovementType());
        }
    }

    @Test
    void collectiveDebitsRejectAPositiveAmount() {
        for (CoinMovementType movement : COLLECTIVE_DEBITS) {
            assertThrows(InvalidLedgerAmountException.class, () -> movementEntry(movement, "5.00"),
                    movement.name());
        }
    }

    @Test
    void collectiveDebitsRejectAZeroAmount() {
        for (CoinMovementType movement : COLLECTIVE_DEBITS) {
            assertThrows(InvalidLedgerAmountException.class, () -> movementEntry(movement, "0"),
                    movement.name());
        }
    }

    @Test
    void valueLosingScaleIsRejected() {
        assertThrows(InvalidLedgerAmountException.class, () -> credit("1.005", "challenge-1", "0"));
    }

    @Test
    void amountAboveStorageRangeIsRejected() {
        assertThrows(InvalidLedgerAmountException.class, () -> credit("12345678901.23", "challenge-1", "0"));
    }

    @Test
    void ordinaryMovementCannotCarryReversalFields() {
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(
                UUID.randomUUID(), ACCOUNT, new BigDecimal("25.00"), new BigDecimal("25.00"),
                CoinMovementType.CHALLENGE_CREDIT, "challenge-1", UUID.randomUUID(), null, null, null, "system"));
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(
                UUID.randomUUID(), ACCOUNT, new BigDecimal("25.00"), new BigDecimal("25.00"),
                CoinMovementType.CHALLENGE_CREDIT, "challenge-1", null, UUID.randomUUID(), ActorRole.ADMIN,
                null, "system"));
    }

    @Test
    void reversalWithoutReasonIsRejected() {
        UUID original = UUID.randomUUID();
        assertThrows(InvalidReversalReasonException.class,
                () -> CoinsLedgerEntryEntity.record(
                        UUID.randomUUID(), ACCOUNT, new BigDecimal("-25.00"), new BigDecimal("0.00"),
                        CoinMovementType.COINS_REVERSAL, "challenge-1", original,
                        UUID.randomUUID(), ActorRole.ADMIN, "   ", "system"));
    }

    @Test
    void reversalWithoutOriginalOrActorIsRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(
                        UUID.randomUUID(), ACCOUNT, new BigDecimal("-25.00"), new BigDecimal("0.00"),
                        CoinMovementType.COINS_REVERSAL, "challenge-1", null,
                        UUID.randomUUID(), ActorRole.ADMIN, "reason", "system"));
    }

    @Test
    void blankBusinessReferenceIsRejected() {
        IllegalArgumentException blank = assertThrows(IllegalArgumentException.class,
                () -> credit("25.00", " ", "0"));
        assertEquals("Invalid identifier", blank.getMessage());
    }

    @Test
    void businessReferenceOfExactlyMaximumLengthIsAccepted() {
        String reference = "r".repeat(36);
        CoinsLedgerEntryEntity entry = credit("25.00", reference, "25.00");
        assertEquals(reference, entry.getSourceReferenceId());
    }

    @Test
    void missingOrOversizedBusinessReferenceIsRejected() {
        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
                () -> credit("25.00", null, "25.00"));
        IllegalArgumentException oversized = assertThrows(IllegalArgumentException.class,
                () -> credit("25.00", "r".repeat(37), "25.00"));
        assertEquals("Invalid identifier", missing.getMessage());
        assertEquals("Invalid identifier", oversized.getMessage());
    }

    @Test
    void resultingBalanceLosingScaleIsRejected() {
        InvalidLedgerAmountException failure = assertThrows(InvalidLedgerAmountException.class,
                () -> credit("25.00", "challenge-1", "125.505"));
        assertEquals("Balance would lose value at scale 2", failure.getMessage());
    }

    @Test
    void resultingBalanceAboveStorageRangeIsRejected() {
        InvalidLedgerAmountException failure = assertThrows(InvalidLedgerAmountException.class,
                () -> credit("25.00", "challenge-1", "12345678901.00"));
        assertEquals("Balance exceeds the supported DECIMAL(12,2) range", failure.getMessage());
    }

    @Test
    void largestStorableBalanceIsAccepted() {
        CoinsLedgerEntryEntity entry = credit("0.01", "challenge-1", "9999999999.99");
        assertEquals(new BigDecimal("9999999999.99"), entry.getBalanceAfter());
    }

    @Test
    void reversalReasonUpToTheColumnLengthIsKept() {
        String reason = "R".repeat(CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH);
        CoinsLedgerEntryEntity entry = reversal(reason);
        assertEquals(reason, entry.getDescription());
    }

    @Test
    void reversalReasonLongerThanTheColumnIsRejected() {
        String reason = "R".repeat(CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH + 1);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> reversal(reason));
        assertEquals("Description exceeds storage length", failure.getMessage());
    }

    private static CoinsLedgerEntryEntity movementEntry(CoinMovementType movement, String amount) {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT, new BigDecimal(amount),
                new BigDecimal("0.00"), movement, "goal-1", null, null, null, null, "system");
    }

    private static CoinsLedgerEntryEntity reversal(String reason) {
        return CoinsLedgerEntryEntity.record(
                UUID.randomUUID(), ACCOUNT, new BigDecimal("-25.00"), new BigDecimal("0.00"),
                CoinMovementType.COINS_REVERSAL, "challenge-1", UUID.randomUUID(),
                UUID.randomUUID(), ActorRole.ADMIN, reason, "system");
    }

    private static CoinsLedgerEntryEntity credit(String amount, String reference, String balance) {
        return credit(amount, reference, new BigDecimal(balance));
    }

    private static CoinsLedgerEntryEntity credit(String amount, String reference, BigDecimal balance) {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT, new BigDecimal(amount), balance,
                CoinMovementType.CHALLENGE_CREDIT, reference, null, null, null, null, "system");
    }
    @Test
    void challengeAdjustmentCreditAcceptsOnlyAPositiveAmount() {
        CoinsLedgerEntryEntity entry = movementEntry(CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT, "10.00");

        assertEquals(new BigDecimal("10.00"), entry.getAmount());
        assertNull(entry.getReversionOfId());
        assertThrows(InvalidLedgerAmountException.class,
                () -> movementEntry(CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT, "-10.00"));
        assertThrows(InvalidLedgerAmountException.class,
                () -> movementEntry(CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT, "0"));
    }

    @Test
    void challengeAdjustmentDebitAcceptsOnlyANegativeAmount() {
        CoinsLedgerEntryEntity entry = movementEntry(CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT, "-10.00");

        assertEquals(new BigDecimal("-10.00"), entry.getAmount());
        assertNull(entry.getPerformedByActorId());
        assertThrows(InvalidLedgerAmountException.class,
                () -> movementEntry(CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT, "10.00"));
        assertThrows(InvalidLedgerAmountException.class,
                () -> movementEntry(CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT, "0"));
    }

    @Test
    void anAdjustmentKeepsTheRevisionOfItsRectification() {
        CoinsLedgerEntryEntity entry = CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT,
                new BigDecimal("10.00"), new BigDecimal("10.00"), CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT,
                "att-1", null, null, null, null, "system", 3);

        assertEquals(3, entry.getResultRevision());
        assertNull(movementEntry(CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT, "10.00").getResultRevision(),
                "an adjustment written before the column has none");
    }

    @Test
    void onlyAnAdjustmentCarriesARevisionAndItStartsAtOne() {
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(UUID.randomUUID(),
                ACCOUNT, new BigDecimal("10.00"), new BigDecimal("10.00"), CoinMovementType.CHALLENGE_CREDIT,
                "att-1", null, null, null, null, "system", 1));
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(UUID.randomUUID(),
                ACCOUNT, new BigDecimal("10.00"), new BigDecimal("10.00"), CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT,
                "att-1", null, null, null, null, "system", 0));
    }
}
