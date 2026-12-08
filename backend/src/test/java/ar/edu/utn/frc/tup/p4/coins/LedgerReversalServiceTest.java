package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidReversalReasonException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.LedgerEntryNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalOfReversalNotAllowedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerReversalServiceImpl;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Coordination tests of the reversal service; real persistence lives in the H2 suite. */
@ExtendWith(MockitoExtension.class)
class LedgerReversalServiceTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-0000000000ff");

    private final CoinsLedgerRepository repository = mock(CoinsLedgerRepository.class);
    private final CoinsAccountPort accountPort = mock(CoinsAccountPort.class);
    private final LedgerWriteService writeService = mock(LedgerWriteService.class);

    private final LedgerReversalServiceImpl service =
            new LedgerReversalServiceImpl(repository, accountPort, writeService, new AuditLogger());

    private List<LedgerEntryDraft> posted;

    @BeforeEach
    void theWriterPostsLikeTheRealOne() {
        posted = LedgerPostingStub.postsLikeTheWriter(writeService);
    }

    @Test
    void anAppliedReversalIsAuditedWithItsActorAccountAndOriginalEntry() {
        UUID originalId = UUID.randomUUID();
        when(repository.findById(originalId))
                .thenReturn(Optional.of(creditEntry(originalId, new BigDecimal("100.00"))));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        when(accountPort.lockById(ACCOUNT)).thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1",
                "cohort-1", true, new BigDecimal("250.00")));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "Compra duplicada", null);

            assertEquals(1, audit.lines("COINS_REVERSAL").size());
            String line = audit.lines("COINS_REVERSAL").get(0);
            Map<String, String> fields = AuditLogCapture.fields(line);
            assertEquals("USER", fields.get("actorType"));
            assertEquals(ADMIN.toString(), fields.get("actor"));
            assertEquals("ADMIN", fields.get("role"));
            assertEquals(ACCOUNT.toString(), fields.get("accountId"));
            assertEquals(originalId.toString(), fields.get("reference"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals("-100.00", fields.get("amount"));
            assertEquals("150.00", fields.get("balance"));
            assertTrue(!line.contains("duplicada"), "the free-text reason must not be audited");
        }
    }

    @Test
    void aRejectedReversalLeavesNoSuccessLine() {
        UUID originalId = UUID.randomUUID();
        when(repository.findById(originalId)).thenReturn(Optional.empty());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(LedgerEntryNotFoundException.class, () -> service.reverseTransaction(originalId, ADMIN,
                    ActorRole.ADMIN, "Compra duplicada", null));

            assertTrue(audit.lines("COINS_REVERSAL").isEmpty());
        }
    }

    @Test
    void reversingACreditProducesTheOppositeSignedEntry() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("250.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        CoinsLedgerEntryEntity result = service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN,
                "Compra duplicada por error de doble click", null);

        // One posting: the writer records the entry and moves the balance (#517).
        assertEquals(1, posted.size());
        LedgerEntryDraft draft = posted.get(0);
        verify(writeService).post(account, draft);
        assertEquals(draft.ledgerEntryId(), result.getId());
        assertEquals(0, new BigDecimal("150.00").compareTo(account.getTotalBalance()));
        assertEquals(CoinMovementType.COINS_REVERSAL, draft.movementType());
        assertEquals(0, new BigDecimal("-100.00").compareTo(draft.amount()));
        assertEquals(0, new BigDecimal("150.00").compareTo(draft.balanceAfter()));
        assertEquals(originalId, draft.reversionOfId());
        assertEquals(original.getSourceReferenceId(), draft.sourceReferenceId());
        assertEquals(ADMIN, draft.performedByActorId());
        assertEquals(ActorRole.ADMIN, draft.performedByActorRole());
        assertEquals(ADMIN.toString(), draft.createdUser());
    }

    @Test
    void reversingADebitProducesAPositiveCompensatingEntry() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = debitEntry(originalId, new BigDecimal("-40.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("60.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "Reintegro por error", null);

        assertEquals(0, new BigDecimal("40.00").compareTo(posted.get(0).amount()));
        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void nonAdminActorIsRejectedWithoutTouchingAnything() {
        assertThrows(UnauthorizedReversalActorException.class,
                () -> service.reverseTransaction(UUID.randomUUID(), ADMIN, null, "reason", null));
        verify(repository, never()).findById(any());
        verify(accountPort, never()).lockById(any());
        verifyNoInteractions(writeService);
    }

    @Test
    void missingActorIdIsRejected() {
        assertThrows(UnauthorizedReversalActorException.class,
                () -> service.reverseTransaction(UUID.randomUUID(), null, ActorRole.ADMIN, "reason", null));
    }

    @Test
    void missingOriginalEntryIsRejected() {
        UUID originalId = UUID.randomUUID();
        when(repository.findById(originalId)).thenReturn(Optional.empty());

        assertThrows(LedgerEntryNotFoundException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null));
        verify(accountPort, never()).lockById(any());
    }

    @Test
    void reversingAReversalIsRejected() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity reversal = reversalEntry(UUID.randomUUID(), new BigDecimal("40.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(reversal));

        assertThrows(ReversalOfReversalNotAllowedException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null));
        verifyNoInteractions(writeService);
    }

    @Test
    void inactiveAccountIsRejectedWithoutWriting() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        CoinsAccountHandleStub inactive = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", false,
                new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(inactive);

        assertThrows(AccountInactiveException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null));
        verifyNoInteractions(writeService);
    }

    @Test
    void alreadyReversedEntryIsRejected() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(accountPort.lockById(ACCOUNT))
                .thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                        new BigDecimal("100.00")));
        when(repository.findByReversionOfIdForUpdate(originalId))
                .thenReturn(Optional.of(reversalEntry(UUID.randomUUID(), new BigDecimal("-100.00"))));

        assertThrows(DuplicateReversalException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null));
        verifyNoInteractions(writeService);
    }

    @Test
    void blankReasonIsRejected() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(accountPort.lockById(ACCOUNT))
                .thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                        new BigDecimal("100.00")));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());

        assertThrows(InvalidReversalReasonException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "   ", null));
        verifyNoInteractions(writeService);
    }

    @Test
    void reasonLongerThanTheStoredDescriptionIsRejectedAsInvalidReason() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(accountPort.lockById(ACCOUNT))
                .thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                        new BigDecimal("100.00")));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        String tooLong = "x".repeat(CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH + 1);

        assertThrows(InvalidReversalReasonException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, tooLong, null));
        verifyNoInteractions(writeService);
    }

    @Test
    void reasonOfExactlyTheMaximumLengthIsAccepted() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        when(accountPort.lockById(ACCOUNT))
                .thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                        new BigDecimal("250.00")));
        String atTheLimit = "x".repeat(CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH);

        service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, atTheLimit, null);

        verify(writeService).post(any(), any());
    }

    @Test
    void mismatchedExpectedAmountIsRejected() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(accountPort.lockById(ACCOUNT))
                .thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                        new BigDecimal("100.00")));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());

        assertThrows(ExpectedAmountMismatchException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason",
                        new BigDecimal("999.00")));
        verifyNoInteractions(writeService);
    }

    @Test
    void expectedAmountAsMagnitudeMatchesTheOriginalAbsoluteValue() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = debitEntry(originalId, new BigDecimal("-40.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(accountPort.lockById(ACCOUNT))
                .thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                        new BigDecimal("60.00")));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());

        service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", new BigDecimal("40.00"));

        verify(writeService).post(any(), any());
    }

    @Test
    void reversalThatWouldUncoverPendingHoldsIsRejectedWithoutWriting() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("150.00"), new BigDecimal("80.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        assertThrows(ReversalBlockedByPendingHoldsException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null));
        verifyNoInteractions(writeService);
        verify(accountPort, never()).saveLocked(any());
        assertEquals(0, new BigDecimal("150.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void reversalLeavingTotalBalanceExactlyAtReservedBalanceIsAllowed() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("150.00"), new BigDecimal("50.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null);

        assertEquals(0, new BigDecimal("50.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void reversalWithoutPendingHoldsMayStillLeaveANegativeBalance() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("30.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null);

        assertEquals(0, new BigDecimal("-70.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void aUniqueConstraintViolationPropagatesUntranslatedAndLeavesTheBalanceUntouched() {
        UUID originalId = UUID.randomUUID();
        CoinsLedgerEntryEntity original = creditEntry(originalId, new BigDecimal("100.00"));
        when(repository.findById(originalId)).thenReturn(Optional.of(original));
        when(accountPort.lockById(ACCOUNT))
                .thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                        new BigDecimal("100.00")));
        when(repository.findByReversionOfIdForUpdate(originalId)).thenReturn(Optional.empty());
        doThrow(new DataIntegrityViolationException("uq_coins_ledgers_reversion_of"))
                .when(writeService).post(any(), any());

        assertThrows(DataIntegrityViolationException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.ADMIN, "reason", null));
        verify(accountPort, never()).saveLocked(any());
    }

    @Test
    void theDirectRequestStillRefusesAProfessor() {
        UUID originalId = UUID.randomUUID();

        assertThrows(UnauthorizedReversalActorException.class,
                () -> service.reverseTransaction(originalId, ADMIN, ActorRole.PROFESSOR, "reason", null));
        verify(repository, never()).findById(any());
        verifyNoInteractions(writeService);
    }

    // ---------------------------------------------------- void of a manual grant (#520, COIN-06)

    @Test
    void theVoidOfAManualGrantNeverReversesAnotherEntryNotEvenForAnAdmin() {
        CoinsLedgerEntryEntity credit = creditEntry(UUID.randomUUID(), new BigDecimal("50.00"));
        when(repository.findById(credit.getId())).thenReturn(Optional.of(credit));

        for (ActorRole role : List.of(ActorRole.PROFESSOR, ActorRole.ADMIN)) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.reverseManualGrant(credit.getId(), ADMIN, role, "reason"));
        }
        verify(accountPort, never()).lockById(any());
        verifyNoInteractions(writeService);
    }

    @Test
    void theVoidOfAManualGrantStillRefusesARoleThatIsNotAdminOrProfessor() {
        UUID originalId = UUID.randomUUID();

        assertThrows(UnauthorizedReversalActorException.class,
                () -> service.reverseManualGrant(originalId, ADMIN, ActorRole.SERVICE, "reason"));
        verify(repository, never()).findById(any());
    }

    @Test
    void aProfessorVoidsAManualCreditAndAManualDebit() {
        CoinsLedgerEntryEntity credit = manualGrantEntry("40.00");
        CoinsLedgerEntryEntity debit = manualGrantEntry("-15.00");
        theOriginalsExist(credit, debit);
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("100.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        service.reverseManualGrant(credit.getId(), ADMIN, ActorRole.PROFESSOR, "Cargado por error");
        service.reverseManualGrant(debit.getId(), ADMIN, ActorRole.PROFESSOR, "Cargado por error");

        verify(writeService, times(2)).post(any(), any());
        assertEquals(0, new BigDecimal("-40.00").compareTo(posted.get(0).amount()));
        assertEquals(0, new BigDecimal("15.00").compareTo(posted.get(1).amount()));
        assertEquals(0, new BigDecimal("75.00").compareTo(account.getTotalBalance()));
    }

    private CoinsLedgerEntryEntity manualGrantEntry(String amount) {
        BigDecimal signed = new BigDecimal(amount);
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT, signed, new BigDecimal("100.00"),
                signed.signum() > 0 ? CoinMovementType.MANUAL_GRANT_CREDIT : CoinMovementType.MANUAL_GRANT_DEBIT,
                "grant-1", null, ADMIN, ActorRole.PROFESSOR, "Ajuste", ADMIN.toString());
    }

    // ---------------------------------------------------- reversal of the net of a rectified attempt

    private CoinsLedgerEntryEntity adjustmentEntry(UUID id, String amount) {
        BigDecimal signed = new BigDecimal(amount);
        return CoinsLedgerEntryEntity.record(id, ACCOUNT, signed, new BigDecimal("100.00"),
                signed.signum() > 0 ? CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT
                        : CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT,
                "challenge-1", null, null, null, null, "system");
    }

    private void theOriginalsExist(CoinsLedgerEntryEntity... entries) {
        for (CoinsLedgerEntryEntity entry : entries) {
            when(repository.findById(entry.getId())).thenReturn(Optional.of(entry));
            when(repository.findByReversionOfIdForUpdate(entry.getId())).thenReturn(Optional.empty());
        }
    }

    private List<UUID> idsOf(CoinsLedgerEntryEntity... entries) {
        return java.util.Arrays.stream(entries).map(CoinsLedgerEntryEntity::getId).toList();
    }

    @Test
    void theNetOfARectifiedAttemptIsReversedWithOneCompensatingEntryPerOriginal() {
        CoinsLedgerEntryEntity credit = creditEntry(UUID.randomUUID(), new BigDecimal("50.00"));
        CoinsLedgerEntryEntity down = adjustmentEntry(UUID.randomUUID(), "-30.00");
        CoinsLedgerEntryEntity up = adjustmentEntry(UUID.randomUUID(), "10.00");
        theOriginalsExist(credit, down, up);
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("30.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        List<CoinsLedgerEntryEntity> reversals = service.reverseChallengeTransactions(idsOf(credit, down, up),
                ADMIN, ActorRole.PROFESSOR, "Intento invalidado");

        // One posting for the whole attempt, never one post per entry (#517).
        verify(writeService).postReversal(account, posted);
        verify(writeService, never()).post(any(), any());
        assertEquals(3, reversals.size());
        assertEquals(List.of(credit.getId(), down.getId(), up.getId()),
                posted.stream().map(LedgerEntryDraft::reversionOfId).toList());
        assertEquals(List.of(new BigDecimal("-50.00"), new BigDecimal("30.00"), new BigDecimal("-10.00")),
                posted.stream().map(LedgerEntryDraft::amount).toList());
        // Running balance: 30 -> -20 -> 10 -> 0, the net of the three originals is reversed.
        assertEquals(List.of(new BigDecimal("-20.00"), new BigDecimal("10.00"), new BigDecimal("0.00")),
                posted.stream().map(LedgerEntryDraft::balanceAfter).toList());
        assertEquals(0, BigDecimal.ZERO.compareTo(account.getTotalBalance()));
    }

    @Test
    void theReservationsAreCheckedOnceAgainstTheNetBeforeTheFirstEntryIsWritten() {
        CoinsLedgerEntryEntity credit = creditEntry(UUID.randomUUID(), new BigDecimal("50.00"));
        CoinsLedgerEntryEntity up = adjustmentEntry(UUID.randomUUID(), "20.00");
        theOriginalsExist(credit, up);
        // Reversing 70 from a balance of 90 leaves 20, below the 30 reserved.
        when(accountPort.lockById(ACCOUNT)).thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1",
                "cohort-1", true, new BigDecimal("90.00"), new BigDecimal("30.00")));

        assertThrows(ReversalBlockedByPendingHoldsException.class, () -> service.reverseChallengeTransactions(
                idsOf(credit, up), ADMIN, ActorRole.PROFESSOR, "Intento invalidado"));

        verifyNoInteractions(writeService);
    }

    @Test
    void aNetOfZeroIsReversedEvenWithReservations() {
        CoinsLedgerEntryEntity up = adjustmentEntry(UUID.randomUUID(), "20.00");
        CoinsLedgerEntryEntity down = adjustmentEntry(UUID.randomUUID(), "-20.00");
        theOriginalsExist(up, down);
        when(accountPort.lockById(ACCOUNT)).thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1",
                "cohort-1", true, new BigDecimal("30.00"), new BigDecimal("30.00")));

        service.reverseChallengeTransactions(idsOf(up, down), ADMIN, ActorRole.PROFESSOR, "Intento invalidado");

        verify(writeService).postReversal(any(), any());
        assertEquals(2, posted.size());
    }

    @Test
    void aStepBelowTheReservationsPassesWhenTheNetCoversThem() {
        // Reversing +100 first leaves 50, below the 60 reserved; reversing -40
        // brings it back to 90. The rule is the net (#552): one posting.
        CoinsLedgerEntryEntity credit = creditEntry(UUID.randomUUID(), new BigDecimal("100.00"));
        CoinsLedgerEntryEntity down = adjustmentEntry(UUID.randomUUID(), "-40.00");
        theOriginalsExist(credit, down);
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("150.00"), new BigDecimal("60.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        service.reverseChallengeTransactions(idsOf(credit, down), ADMIN, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(List.of(new BigDecimal("50.00"), new BigDecimal("90.00")),
                posted.stream().map(LedgerEntryDraft::balanceAfter).toList());
        assertEquals(0, new BigDecimal("90.00").compareTo(account.getTotalBalance()));
        verify(writeService, never()).post(any(), any());
    }

    @Test
    void anAccountAlreadyUnderItsReservationsGetsANetThatAddsCoins() {
        // 50 with 80 reserved: reversing +20 leaves 30, reversing -30 leaves 60.
        // The net adds 10, so it passes, also with a debit step on the way.
        CoinsLedgerEntryEntity up = adjustmentEntry(UUID.randomUUID(), "20.00");
        CoinsLedgerEntryEntity down = adjustmentEntry(UUID.randomUUID(), "-30.00");
        theOriginalsExist(up, down);
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true,
                new BigDecimal("50.00"), new BigDecimal("80.00"));
        when(accountPort.lockById(ACCOUNT)).thenReturn(account);

        service.reverseChallengeTransactions(idsOf(up, down), ADMIN, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(0, new BigDecimal("60.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void ifOneOfTheEntriesWasAlreadyReversedNothingIsWritten() {
        CoinsLedgerEntryEntity credit = creditEntry(UUID.randomUUID(), new BigDecimal("50.00"));
        CoinsLedgerEntryEntity up = adjustmentEntry(UUID.randomUUID(), "20.00");
        theOriginalsExist(credit, up);
        when(repository.findByReversionOfIdForUpdate(up.getId()))
                .thenReturn(Optional.of(reversalEntry(UUID.randomUUID(), new BigDecimal("-20.00"))));
        when(accountPort.lockById(ACCOUNT)).thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1",
                "cohort-1", true, new BigDecimal("250.00")));

        assertThrows(DuplicateReversalException.class, () -> service.reverseChallengeTransactions(
                idsOf(credit, up), ADMIN, ActorRole.PROFESSOR, "Intento invalidado"));

        verifyNoInteractions(writeService);
    }

    @Test
    void theReversalOfTheNetNeedsAnAuthorizedActorAReasonAndAtLeastOneEntry() {
        CoinsLedgerEntryEntity credit = creditEntry(UUID.randomUUID(), new BigDecimal("50.00"));
        theOriginalsExist(credit);
        when(accountPort.lockById(ACCOUNT)).thenReturn(new CoinsAccountHandleStub(ACCOUNT, "student-1",
                "cohort-1", true, new BigDecimal("250.00")));

        assertThrows(UnauthorizedReversalActorException.class, () -> service.reverseChallengeTransactions(
                idsOf(credit), ADMIN, null, "reason"));
        assertThrows(InvalidReversalReasonException.class, () -> service.reverseChallengeTransactions(
                idsOf(credit), ADMIN, ActorRole.PROFESSOR, " "));
        assertThrows(IllegalArgumentException.class, () -> service.reverseChallengeTransactions(
                List.of(), ADMIN, ActorRole.PROFESSOR, "reason"));
        verifyNoInteractions(writeService);
    }

    @Test
    void theAcreditationsOfAnAttemptAndTheirReversalAreReadFromTheLedger() {
        CoinsLedgerEntryEntity credit = creditEntry(UUID.randomUUID(), new BigDecimal("50.00"));
        CoinsLedgerEntryEntity up = adjustmentEntry(UUID.randomUUID(), "20.00");
        when(repository.findChallengeAcreditations(ACCOUNT, "challenge-1")).thenReturn(List.of(credit, up));
        when(repository.findByReversionOfIdForUpdate(credit.getId())).thenReturn(Optional.empty());
        when(repository.findByReversionOfIdForUpdate(up.getId()))
                .thenReturn(Optional.of(reversalEntry(UUID.randomUUID(), new BigDecimal("-20.00"))));

        assertEquals(List.of(credit, up), service.findChallengeAcreditations(ACCOUNT, "challenge-1"));
        assertTrue(service.anyReversed(List.of(credit, up)));
        assertTrue(!service.anyReversed(List.of(credit)));
    }

    private CoinsLedgerEntryEntity creditEntry(UUID id, BigDecimal amount) {
        return CoinsLedgerEntryEntity.record(id, ACCOUNT, amount, amount, CoinMovementType.CHALLENGE_CREDIT,
                "challenge-1", null, null, null, null, "system");
    }

    private CoinsLedgerEntryEntity debitEntry(UUID id, BigDecimal signedAmount) {
        return CoinsLedgerEntryEntity.record(id, ACCOUNT, signedAmount, new BigDecimal("60.00"),
                CoinMovementType.DIRECT_PURCHASE_DEBIT, "order-7", null, null, null, null, "system");
    }

    private CoinsLedgerEntryEntity reversalEntry(UUID id, BigDecimal signedAmount) {
        return CoinsLedgerEntryEntity.record(id, ACCOUNT, signedAmount, new BigDecimal("150.00"),
                CoinMovementType.COINS_REVERSAL, "order-7", UUID.randomUUID(), ADMIN, ActorRole.ADMIN,
                "Cancel repeated purchase", ADMIN.toString());
    }
}
