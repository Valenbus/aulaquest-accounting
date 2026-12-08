package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChallengeAdjustmentServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerReversalServiceImpl;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Edge cases of the coins services that the existing unit tests leave out: what a failed write leaves
 * in the account, who may reverse, how the expected amount is compared, and where the reservation
 * guard is stricter than it needs to be. The ledger write is a real entity builder, so every draft
 * that reaches it is also checked by the entity rules.
 */
class CoinsServicesEdgeCasesTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID OTHER_ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-0000000000ff");

    private final CoinsAccountPort accountPort = mock(CoinsAccountPort.class);
    private final LedgerWriteService writeService = mock(LedgerWriteService.class);
    private final CoinsLedgerRepository repository = mock(CoinsLedgerRepository.class);
    private final ChallengeAdjustmentServiceImpl adjustment =
            new ChallengeAdjustmentServiceImpl(accountPort, writeService);
    private final LedgerReversalServiceImpl reversal =
            new LedgerReversalServiceImpl(repository, accountPort, writeService, new AuditLogger());

    // ---- adjustments ----

    @Test
    void aFailureWritingTheAdjustmentLeavesTheBalanceUntouchedAndSavesNothing() {
        CoinsAccountHandleStub account = account(ACCOUNT, "100.00", "0.00");
        when(writeService.post(any(), any(LedgerEntryDraft.class))).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class,
                () -> adjustment.applyAdjustment(ACCOUNT, "att-1", new BigDecimal("-10.00"), 1));

        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
        verify(accountPort, never()).saveLocked(any());
    }

    @Test
    void anEmptyAccountMayGoIntoDebtByTheSmallestDebitWhenNothingIsReserved() {
        CoinsAccountHandleStub account = account(ACCOUNT, "0.00", "0.00");
        LedgerPostingStub.postsLikeTheWriter(writeService);

        adjustment.applyAdjustment(ACCOUNT, "att-1", new BigDecimal("-0.01"), 1);

        assertEquals(0, new BigDecimal("-0.01").compareTo(account.getTotalBalance()));
    }

    @Test
    void theSmallestDebitIsBlockedWhenTheBalanceIsAlreadyBelowItsReservations() {
        account(ACCOUNT, "50.00", "100.00");

        assertThrows(AdjustmentBlockedByPendingHoldsException.class,
                () -> adjustment.applyAdjustment(ACCOUNT, "att-1", new BigDecimal("-0.01"), 1));

        verify(writeService, never()).post(any(), any());
    }

    @Test
    void aDebitOfExactlyTheFreeBalanceIsAllowedAndOneCentMoreIsBlocked() {
        account(ACCOUNT, "100.00", "40.00");
        LedgerPostingStub.postsLikeTheWriter(writeService);

        adjustment.applyAdjustment(ACCOUNT, "att-1", new BigDecimal("-60.00"), 1);

        account(ACCOUNT, "100.00", "40.00");
        assertThrows(AdjustmentBlockedByPendingHoldsException.class,
                () -> adjustment.applyAdjustment(ACCOUNT, "att-2", new BigDecimal("-60.01"), 1));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.0", "0.00", "-0.00", "0E+5"})
    void everySpellingOfAZeroAdjustmentIsRejectedBeforeLockingTheAccount(String zero) {
        assertThrows(RuntimeException.class, () -> adjustment.applyAdjustment(ACCOUNT, "att-1", new BigDecimal(zero), 1));

        verify(accountPort, never()).lockById(any());
    }

    // ---- who may reverse ----

    @ParameterizedTest
    @EnumSource(value = ActorRole.class, names = "ADMIN", mode = EnumSource.Mode.EXCLUDE)
    void theDirectReversalRefusesEveryRoleButAdmin(ActorRole role) {
        assertThrows(UnauthorizedReversalActorException.class,
                () -> reversal.reverseTransaction(UUID.randomUUID(), ADMIN, role, "reason", null));

        verify(repository, never()).findById(any());
    }

    @Test
    void aMissingRoleIsRefusedAsUnauthorizedAndNeverAsAServerFailure() {
        assertThrows(UnauthorizedReversalActorException.class,
                () -> reversal.reverseTransaction(UUID.randomUUID(), ADMIN, null, "reason", null));
        assertThrows(UnauthorizedReversalActorException.class, () -> reversal.reverseChallengeTransactions(
                List.of(UUID.randomUUID()), ADMIN, null, "reason"));
    }

    // ---- the expected amount ----

    @Test
    void aReversalWithoutAnExpectedAmountDoesNotCompareAnything() {
        UUID original = originalCredit("100.00");
        recordsWhatItReceives();

        reversal.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", null);

        verify(writeService).post(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"100", "100.0", "100.00", "100.000", "1E+2"})
    void theExpectedAmountIsComparedByValueNotByTheWayItIsWritten(String expected) {
        UUID original = originalCredit("100.00");
        recordsWhatItReceives();

        reversal.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", new BigDecimal(expected));

        verify(writeService).post(any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "0.00", "-100.00", "-100", "100.01", "99.99", "1000", "0.01"})
    void anExpectedAmountThatIsNotTheMagnitudeOfTheOriginalIsRejectedWithoutWriting(String expected) {
        UUID original = originalCredit("100.00");

        assertThrows(ExpectedAmountMismatchException.class, () -> reversal.reverseTransaction(original, ADMIN,
                ActorRole.ADMIN, "reason", new BigDecimal(expected)));

        verifyNoInteractions(writeService);
    }

    @Test
    void theExpectedAmountOfADebitIsItsMagnitudeAndNeverItsNegativeSign() {
        account(ACCOUNT, "1000.00", "0.00");
        UUID original = original(CoinMovementType.DIRECT_PURCHASE_DEBIT, "-250.00");
        recordsWhatItReceives();

        reversal.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", new BigDecimal("250.00"));

        UUID another = original(CoinMovementType.DIRECT_PURCHASE_DEBIT, "-250.00");
        assertThrows(ExpectedAmountMismatchException.class, () -> reversal.reverseTransaction(another, ADMIN,
                ActorRole.ADMIN, "reason", new BigDecimal("-250.00")));
    }

    // ---- accounts and reservations ----

    @Test
    void aMissingAccountPropagatesAndWritesAndAuditsNothing() {
        UUID original = originalCredit("100.00");
        when(accountPort.lockById(ACCOUNT)).thenThrow(new AccountNotFoundException(ACCOUNT));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(AccountNotFoundException.class,
                    () -> reversal.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", null));

            assertTrue(audit.lines("COINS_REVERSAL").isEmpty());
        }
        verifyNoInteractions(writeService);
    }

    @Test
    void reversingTheCreditThatIsReservedAgainstIsBlockedAndOneCentLessReservedIsNot() {
        UUID original = originalCredit("100.00");
        account(ACCOUNT, "100.00", "0.01");

        assertThrows(ReversalBlockedByPendingHoldsException.class,
                () -> reversal.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", null));

        account(ACCOUNT, "100.00", "0.00");
        recordsWhatItReceives();
        reversal.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", null);
    }

    /**
     * The adjustment lets a credit through whatever the reservations ("credits never blocked"), and the
     * reversal does the same since #530: reversing a debit adds coins, so it passes even when the account
     * is already under its reservations.
     */
    @Test
    void aReversalThatAddsCoinsIsNeverBlockedByReservations() {
        UUID original = original(CoinMovementType.DIRECT_PURCHASE_DEBIT, "-50.00");
        account(ACCOUNT, "10.00", "100.00");
        recordsWhatItReceives();

        reversal.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", null);

        verify(writeService).post(any(), any());
    }

    // ---- the reversal of a whole attempt ----

    @Test
    void entriesOfDifferentAccountsCannotBeReversedTogether() {
        UUID mine = originalCredit("10.00");
        UUID theirs = UUID.randomUUID();
        when(repository.findById(theirs)).thenReturn(Optional.of(entry(OTHER_ACCOUNT, "5.00")));

        assertThrows(IllegalArgumentException.class, () -> reversal.reverseChallengeTransactions(
                List.of(mine, theirs), ADMIN, ActorRole.ADMIN, "reason"));

        verify(accountPort, never()).lockById(any());
        verifyNoInteractions(writeService);
    }

    @Test
    void anAttemptWithoutEntriesCannotBeReversed() {
        assertThrows(IllegalArgumentException.class,
                () -> reversal.reverseChallengeTransactions(List.of(), ADMIN, ActorRole.ADMIN, "reason"));
    }

    @Test
    void aBatchReversalWritesOneCompensationPerEntryAndEachShowsTheRunningBalance() {
        UUID first = originalCredit("100.00");
        UUID second = UUID.randomUUID();
        when(repository.findById(second)).thenReturn(Optional.of(entry(ACCOUNT, "30.00")));
        when(repository.findByReversionOfIdForUpdate(second)).thenReturn(Optional.empty());
        account(ACCOUNT, "500.00", "0.00");
        List<LedgerEntryDraft> drafts = LedgerPostingStub.postsLikeTheWriter(writeService);

        reversal.reverseChallengeTransactions(List.of(first, second), ADMIN, ActorRole.ADMIN, "reason");

        assertEquals(2, drafts.size());
        assertEquals(0, new BigDecimal("400.00").compareTo(drafts.get(0).balanceAfter()));
        assertEquals(0, new BigDecimal("370.00").compareTo(drafts.get(1).balanceAfter()));
        assertEquals(0, new BigDecimal("-100.00").compareTo(drafts.get(0).amount()));
        assertEquals(0, new BigDecimal("-30.00").compareTo(drafts.get(1).amount()));
    }

    // ---- helpers ----

    private CoinsAccountHandleStub account(UUID id, String total, String reserved) {
        CoinsAccountHandleStub stub = new CoinsAccountHandleStub(id, "student-1", "cohort-1", true,
                new BigDecimal(total), new BigDecimal(reserved));
        when(accountPort.lockById(id)).thenReturn(stub);
        return stub;
    }

    private UUID originalCredit(String amount) {
        account(ACCOUNT, "1000.00", "0.00");
        return original(CoinMovementType.CHALLENGE_CREDIT, amount);
    }

    private UUID original(CoinMovementType type, String amount) {
        UUID id = UUID.randomUUID();
        CoinsLedgerEntryEntity entry = CoinsLedgerEntryEntity.record(id, ACCOUNT, new BigDecimal(amount),
                new BigDecimal("1000.00"), type, "att-1", null, null, null, null, "system");
        when(repository.findById(id)).thenReturn(Optional.of(entry));
        when(repository.findByReversionOfIdForUpdate(id)).thenReturn(Optional.empty());
        return id;
    }

    private CoinsLedgerEntryEntity entry(UUID owner, String amount) {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), owner, new BigDecimal(amount),
                new BigDecimal("1000.00"), CoinMovementType.CHALLENGE_CREDIT, "att-1", null, null, null, null,
                "system");
    }

    private void recordsWhatItReceives() {
        LedgerPostingStub.postsLikeTheWriter(writeService);
    }
}
