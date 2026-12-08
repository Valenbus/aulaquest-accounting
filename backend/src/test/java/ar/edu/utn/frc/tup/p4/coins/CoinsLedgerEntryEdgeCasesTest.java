package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidReversalReasonException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edge cases of the ledger entry that its own suite leaves out: the sign rule of every movement
 * type, the exact limits of the DECIMAL(12,2) columns, equivalent spellings of one amount, and the
 * combinations of missing fields. The entity is the only place that enforces these rules.
 */
class CoinsLedgerEntryEdgeCasesTest {

    private static final UUID ENTRY = UUID.fromString("00000000-0000-0000-0000-0000000000e1");
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID ORIGINAL = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-0000000000ad");
    private static final String USER = "system";

    private static final Set<CoinMovementType> CREDITS = EnumSet.of(CoinMovementType.CHALLENGE_CREDIT, CoinMovementType.CHALLENGE_BONUS_CREDIT,
            CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT, CoinMovementType.CHEST_REWARD_CREDIT,
            CoinMovementType.CHEST_COIN_PRIZE_CREDIT, CoinMovementType.CASINO_PAYOUT_CREDIT,
            CoinMovementType.MANUAL_GRANT_CREDIT);
    private static final Set<CoinMovementType> DEBITS = EnumSet.of(CoinMovementType.DIRECT_PURCHASE_DEBIT,
            CoinMovementType.AUCTION_WIN_DEBIT, CoinMovementType.AUCTION_LOSING_BID_DEBIT,
            CoinMovementType.COLLECTIVE_PURCHASE_DEBIT,
            CoinMovementType.COLLECTIVE_FORFEIT_DEBIT, CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT,
            CoinMovementType.MANUAL_GRANT_DEBIT, CoinMovementType.CASINO_BUY_IN_DEBIT);

    // ---- the sign of each movement type ----

    @Test
    void everyMovementTypeIsEitherACreditADebitOrTheReversal() {
        // A new movement type must be classified here, so its sign rule is decided on purpose.
        EnumSet<CoinMovementType> classified = EnumSet.copyOf(CREDITS);
        classified.addAll(DEBITS);
        classified.add(CoinMovementType.COINS_REVERSAL);

        assertEquals(EnumSet.allOf(CoinMovementType.class), classified);
    }

    @ParameterizedTest
    // The two manual grants need an actor and a reason: CoinsLedgerManualGrantTest.
    @EnumSource(value = CoinMovementType.class,
            names = {"COINS_REVERSAL", "MANUAL_GRANT_CREDIT", "MANUAL_GRANT_DEBIT"}, mode = EnumSource.Mode.EXCLUDE)
    void aMovementAcceptsItsOwnSignAndRejectsTheOpposite(CoinMovementType type) {
        BigDecimal own = CREDITS.contains(type) ? new BigDecimal("5.00") : new BigDecimal("-5.00");
        BigDecimal opposite = own.negate();

        CoinsLedgerEntryEntity entry = ordinary(type, own, "100.00");

        assertEquals(0, own.compareTo(entry.getAmount()));
        assertThrows(InvalidLedgerAmountException.class, () -> ordinary(type, opposite, "100.00"));
        assertThrows(InvalidLedgerAmountException.class, () -> ordinary(type, BigDecimal.ZERO, "100.00"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"5.00", "-5.00", "0.01", "-0.01", "9999999999.99", "-9999999999.99"})
    void aReversalAcceptsEitherSignBecauseItMirrorsAnyOriginal(String amount) {
        CoinsLedgerEntryEntity entry = reversal(new BigDecimal(amount), "reason");

        assertEquals(0, new BigDecimal(amount).compareTo(entry.getAmount()));
    }

    @Test
    void aReversalOfZeroIsStillRejected() {
        assertThrows(InvalidLedgerAmountException.class, () -> reversal(BigDecimal.ZERO, "reason"));
    }

    // ---- the exact limits of DECIMAL(12,2) ----

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "1.00", "9999999999.99"})
    void aCreditIsAcceptedFromTheSmallestCentUpToTheLargestStorableAmount(String amount) {
        assertEquals(0, new BigDecimal(amount).compareTo(
                ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal(amount), "9999999999.99").getAmount()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"10000000000.00", "10000000000", "99999999999.99", "1E+10", "1E+20"})
    void aCreditOneUnitAboveTheColumnIsRejected(String amount) {
        assertThrows(InvalidLedgerAmountException.class,
                () -> ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal(amount), "1.00"));
    }

    @Test
    void aDebitAcceptsTheMostNegativeStorableAmountAndRejectsOneMore() {
        ordinary(CoinMovementType.DIRECT_PURCHASE_DEBIT, new BigDecimal("-9999999999.99"), "0.00");

        assertThrows(InvalidLedgerAmountException.class, () -> ordinary(CoinMovementType.DIRECT_PURCHASE_DEBIT,
                new BigDecimal("-10000000000.00"), "0.00"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.001", "0.005", "1.234", "0.00000001", "1E-3", "9999999999.999"})
    void anAmountThatWouldLoseValueWhenRoundedToCentsIsRejected(String amount) {
        assertThrows(InvalidLedgerAmountException.class,
                () -> ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal(amount), "1.00"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.0", "0.00", "-0.00", "0E+5", "0E-10"})
    void everySpellingOfZeroIsRejected(String zero) {
        assertThrows(InvalidLedgerAmountException.class,
                () -> ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal(zero), "1.00"));
        assertThrows(InvalidLedgerAmountException.class,
                () -> ordinary(CoinMovementType.DIRECT_PURCHASE_DEBIT, new BigDecimal(zero), "1.00"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"100", "100.0", "100.00", "100.000", "100.0000000", "1E+2", "10E+1", "0.1E+3"})
    void equivalentSpellingsOfOneAmountAreStoredWithTwoDecimals(String spelling) {
        CoinsLedgerEntryEntity entry = ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal(spelling),
                "100.00");

        assertEquals("100.00", entry.getAmount().toPlainString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"9999999999.99", "-9999999999.99", "0.00", "-0.01", "0", "-5"})
    void theBalanceAcceptsEveryStorableValueIncludingNegativeOnes(String balance) {
        CoinsLedgerEntryEntity entry = ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal("1.00"),
                balance);

        assertEquals(0, new BigDecimal(balance).compareTo(entry.getBalanceAfter()));
        assertEquals(2, entry.getBalanceAfter().scale());
    }

    @ParameterizedTest
    @ValueSource(strings = {"10000000000.00", "-10000000000.00", "0.001", "-0.001"})
    void aBalanceOutsideTheColumnOrWithHiddenFractionsIsRejected(String balance) {
        assertThrows(InvalidLedgerAmountException.class,
                () -> ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal("1.00"), balance));
    }

    // ---- missing fields ----

    @Test
    void aMissingAmountOrBalanceIsRejected() {
        assertThrows(RuntimeException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, null,
                new BigDecimal("1.00"), CoinMovementType.CHALLENGE_CREDIT, "att", null, null, null, null, USER));
        assertThrows(RuntimeException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT,
                new BigDecimal("1.00"), null, CoinMovementType.CHALLENGE_CREDIT, "att", null, null, null, null,
                USER));
    }

    @Test
    void everyMandatoryFieldOfAnOrdinaryEntryIsRequired() {
        BigDecimal one = new BigDecimal("1.00");
        CoinMovementType type = CoinMovementType.CHALLENGE_CREDIT;

        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(null, ACCOUNT, one, one, type, "att", null, null, null, null, USER));
        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(ENTRY, null, one, one, type, "att", null, null, null, null, USER));
        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one, null, "att", null, null, null, null, USER));
        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one, type, null, null, null, null, null, USER));
        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one, type, "att", null, null, null, null, null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t", "\n"})
    void aBlankReferenceOrUserIsRejected(String blank) {
        BigDecimal one = new BigDecimal("1.00");
        CoinMovementType type = CoinMovementType.CHALLENGE_CREDIT;

        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one, type, blank, null, null, null, null, USER));
        assertThrows(IllegalArgumentException.class,
                () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one, type, "att", null, null, null, null, blank));
    }

    @Test
    void theUserThatCreatedTheEntryHasTheSameLengthLimitAsTheColumn() {
        BigDecimal one = new BigDecimal("1.00");
        CoinMovementType type = CoinMovementType.CHALLENGE_CREDIT;

        CoinsLedgerEntryEntity ok = CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one, type, "att", null,
                null, null, null, "u".repeat(36));

        assertEquals("u".repeat(36), ok.getCreatedUser());
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one,
                type, "att", null, null, null, null, "u".repeat(37)));
    }

    // ---- the free text ----

    @Test
    void anOrdinaryEntryMayHaveNoDescriptionAnEmptyOneOrOneOfExactlyTheColumnLength() {
        assertNull(describe(CoinMovementType.CHALLENGE_CREDIT, null).getDescription());
        assertEquals("", describe(CoinMovementType.CHALLENGE_CREDIT, "").getDescription());
        assertEquals(100, describe(CoinMovementType.CHALLENGE_CREDIT, "d".repeat(100)).getDescription().length());
    }

    @Test
    void anOrdinaryEntryRejectsADescriptionOneCharacterOverTheColumn() {
        assertThrows(IllegalArgumentException.class,
                () -> describe(CoinMovementType.CHALLENGE_CREDIT, "d".repeat(101)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "   ", "\t", "\n \t"})
    void aReversalWithABlankReasonIsRejectedAsAnInvalidReason(String blank) {
        assertThrows(InvalidReversalReasonException.class, () -> reversal(new BigDecimal("-5.00"), blank));
    }

    @Test
    void aReversalWithoutAReasonIsRejectedAsAnInvalidReason() {
        assertThrows(InvalidReversalReasonException.class, () -> reversal(new BigDecimal("-5.00"), null));
    }

    @Test
    void theReasonOfAReversalMayKeepItsSurroundingSpacesAndSymbols() {
        CoinsLedgerEntryEntity entry = reversal(new BigDecimal("-5.00"), "  doble clic ¡por error! 100% \"x\" ");

        assertEquals("  doble clic ¡por error! 100% \"x\" ", entry.getDescription());
    }

    // ---- the reversal fields ----

    @Test
    void aReversalNeedsItsOriginalItsActorAndItsRoleAllThree() {
        BigDecimal amount = new BigDecimal("-5.00");
        CoinMovementType type = CoinMovementType.COINS_REVERSAL;

        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, amount,
                amount, type, "att", null, ACTOR, ActorRole.ADMIN, "why", USER));
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, amount,
                amount, type, "att", ORIGINAL, null, ActorRole.ADMIN, "why", USER));
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, amount,
                amount, type, "att", ORIGINAL, ACTOR, null, "why", USER));
    }

    @ParameterizedTest
    @EnumSource(ActorRole.class)
    void aReversalRecordsEveryRoleExactlyAsGiven(ActorRole role) {
        CoinsLedgerEntryEntity entry = CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, new BigDecimal("-5.00"),
                new BigDecimal("0.00"), CoinMovementType.COINS_REVERSAL, "att", ORIGINAL, ACTOR, role, "why", USER);

        assertEquals(role, entry.getPerformedByActorRole());
        assertEquals(ACTOR, entry.getPerformedByActorId());
        assertEquals(ORIGINAL, entry.getReversionOfId());
    }

    @Test
    void anOrdinaryEntryRejectsEachReversalFieldOnItsOwn() {
        BigDecimal one = new BigDecimal("1.00");
        CoinMovementType type = CoinMovementType.CHALLENGE_CREDIT;

        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one,
                type, "att", ORIGINAL, null, null, null, USER));
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one,
                type, "att", null, ACTOR, null, null, USER));
        assertThrows(IllegalArgumentException.class, () -> CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, one, one,
                type, "att", null, null, ActorRole.ADMIN, null, USER));
    }

    @Test
    void aNewEntryIsActiveAndKeepsTheReferenceAndTheIdentifiersItWasGiven() {
        CoinsLedgerEntryEntity entry = ordinary(CoinMovementType.CHALLENGE_CREDIT, new BigDecimal("1.00"), "1.00");

        assertTrue(entry.isActive());
        assertEquals(ENTRY, entry.getId());
        assertEquals(ACCOUNT, entry.getAccountId());
        assertEquals("att", entry.getSourceReferenceId());
        assertEquals(USER, entry.getCreatedUser());
        assertEquals(USER, entry.getLastUpdatedUser());
        assertNull(entry.getReversionOfId());
        assertNull(entry.getPerformedByActorId());
        assertNull(entry.getPerformedByActorRole());
    }

    // ---- helpers ----

    private static CoinsLedgerEntryEntity ordinary(CoinMovementType type, BigDecimal amount, String balance) {
        return CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, amount, new BigDecimal(balance), type, "att", null,
                null, null, null, USER);
    }

    private static CoinsLedgerEntryEntity describe(CoinMovementType type, String description) {
        return CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, new BigDecimal("1.00"), new BigDecimal("1.00"), type,
                "att", null, null, null, description, USER);
    }

    private static CoinsLedgerEntryEntity reversal(BigDecimal amount, String reason) {
        return CoinsLedgerEntryEntity.record(ENTRY, ACCOUNT, amount, new BigDecimal("0.00"),
                CoinMovementType.COINS_REVERSAL, "att", ORIGINAL, ACTOR, ActorRole.ADMIN, reason, USER);
    }
}
