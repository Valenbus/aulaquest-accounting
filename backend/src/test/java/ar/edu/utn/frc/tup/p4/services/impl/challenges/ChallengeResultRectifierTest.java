package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeResultRevisionEntity;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.RevisionConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.StaleRevisionException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.AdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.AppliedRevision;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeResultRevisionRepository;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryChargeRestoreService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeReversalService;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What the rectifier decides: only a change of verdict moves coins, against the verdict that
 * Accounting holds, and the order of the revisions. The ledger writer, the reversal checks and the
 * registry have their own tests.
 */
class ChallengeResultRectifierTest {
private final ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService lifeOutcomeService = org.mockito.Mockito.mock(
            ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService.class,
            inv -> inv.getMethod().getReturnType() == ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.class
                    ? ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot.notSettled() : null);


    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String ATTEMPT = "att-1";
    private static final AttemptStatus A = AttemptStatus.APPROVED;
    private static final AttemptStatus D = AttemptStatus.DISAPPROVE;

    private final ChallengeSettlementService settlements = mock(ChallengeSettlementService.class);
    private final LedgerReversalService coins = mock(LedgerReversalService.class);
    private final LifeReversalService lives = mock(LifeReversalService.class);
    private final InventoryChargeRestoreService charges = mock(InventoryChargeRestoreService.class);
    private final ChallengeAdjustmentService adjustments = mock(ChallengeAdjustmentService.class);
    private final ChallengeResultRevisionRepository revisions = mock(ChallengeResultRevisionRepository.class);
    private final ChallengeLifeShieldAdjuster lifeShield = mock(ChallengeLifeShieldAdjuster.class);
    private final ChallengeResultRectifier rectifier = new ChallengeResultRectifier(settlements, coins, lives,
            lifeShield, charges, adjustments, revisions, lifeOutcomeService);

    // By default the life and the shield do not move: their own tests are in
    // ChallengeLifeShieldAdjusterTest.
    @BeforeEach
    void lifeAndShieldDoNotMove() {
        when(lifeShield.initialState(any(), any(), any())).thenReturn(AttemptState.NONE);
        when(lifeShield.adjust(any(), any(), any(), any(), any(), anyInt()))
                .thenAnswer(call -> LifeShieldOutcome.unchanged(call.getArgument(4)));
    }

    private void creditedWith(String... amounts) {
        List<CoinsLedgerEntryEntity> entries = Arrays.stream(amounts).map(amount -> {
            CoinsLedgerEntryEntity entry = mock(CoinsLedgerEntryEntity.class);
            when(entry.getAmount()).thenReturn(new BigDecimal(amount));
            return entry;
        }).toList();
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(entries);
    }

    private void settledAs(ChallengeType type, AttemptStatus verdict) {
        when(settlements.requireSettled(ACCOUNT, ATTEMPT)).thenReturn(new SettledClosure(type, verdict));
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of());
        when(revisions.lockLatest(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());
    }

    private void lastRevisionWas(int revision, AttemptStatus verdict, String target) {
        when(revisions.lockLatest(ACCOUNT, ATTEMPT))
                .thenReturn(Optional.of(new AppliedRevision(revision, verdict, new BigDecimal(target),
                        AttemptState.NONE)));
    }

    private static ChallengeRectificationCommand command(int revision, AttemptStatus status, String target) {
        return new ChallengeRectificationCommand("evt-1", "motor", "stu-1", "crs-1", ATTEMPT, revision,
                new BigDecimal(target), status);
    }

    private ChallengeResultRevisionEntity recordedRevision() {
        ArgumentCaptor<ChallengeResultRevisionEntity> row = ArgumentCaptor.forClass(ChallengeResultRevisionEntity.class);
        verify(revisions).insert(row.capture());
        return row.getValue();
    }

    private void nothingWasWritten() {
        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
        verify(revisions, never()).insert(any());
    }

    @Test
    @DisplayName("De aprobado a desaprobado quita lo acreditado y registra la revisión con el veredicto nuevo")
    void approvedToDisapprovedTakesTheCreditBack() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00");

        AdjustmentOutcome outcome = rectifier.rectify(command(2, D, "0"), ACCOUNT);

        verify(adjustments).applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("-50.00"), 2);
        assertEquals(0, new BigDecimal("-50.00").compareTo(outcome.coinsDelta()));
        assertEquals(0, BigDecimal.ZERO.compareTo(outcome.coinsTotal()));
        ChallengeResultRevisionEntity row = recordedRevision();
        assertEquals(2, row.getResultRevision());
        assertEquals(D, row.getVerdict());
        assertEquals(0, new BigDecimal("-50.00").compareTo(row.getAppliedCoins()));
        assertEquals("evt-1", row.getEventId());
    }

    @Test
    @DisplayName("De desaprobado a aprobado acredita el monto del desafío")
    void disapprovedToApprovedCreditsTheAmount() {
        settledAs(ChallengeType.NORMAL, D);

        AdjustmentOutcome outcome = rectifier.rectify(command(1, A, "100.00"), ACCOUNT);

        verify(adjustments).applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("100.00"), 1);
        assertEquals(new BigDecimal("100.00"), outcome.coinsTotal());
        assertEquals(A, recordedRevision().getVerdict());
    }

    @Test
    @DisplayName("Aprobado, desaprobado y otra vez aprobado: cada cambio mueve contra lo acreditado")
    void backAndForthMovesAgainstWhatWasCredited() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00", "-50.00");
        lastRevisionWas(2, D, "0");

        AdjustmentOutcome outcome = rectifier.rectify(command(3, A, "50.00"), ACCOUNT);

        verify(adjustments).applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("50.00"), 3);
        assertEquals(0, new BigDecimal("50.00").compareTo(outcome.coinsTotal()));
    }

    @Test
    @DisplayName("Con el mismo veredicto no se asienta nada, aunque el total difiera; la revisión se registra")
    void theSameVerdictIsDiscardedButRecorded() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00");

        AdjustmentOutcome outcome = rectifier.rectify(command(2, A, "80.00"), ACCOUNT);

        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
        assertEquals(0, BigDecimal.ZERO.compareTo(outcome.coinsDelta()));
        assertEquals(0, new BigDecimal("50.00").compareTo(outcome.coinsTotal()));
        ChallengeResultRevisionEntity row = recordedRevision();
        assertEquals(A, row.getVerdict());
        assertEquals(0, new BigDecimal("80.00").compareTo(row.getTargetCoins()));
        assertEquals(0, BigDecimal.ZERO.compareTo(row.getAppliedCoins()));
    }

    @Test
    @DisplayName("El veredicto previo es el de la última revisión, no el que informa Motor")
    void theHeldVerdictIsTheOneOfTheLastRevision() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00", "-50.00");
        lastRevisionWas(2, D, "0");

        rectifier.rectify(command(3, D, "0"), ACCOUNT);

        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
        assertEquals(D, recordedRevision().getVerdict());
    }

    @Test
    @DisplayName("Un LLM aprobado no acredita monedas: al cambiar el veredicto el delta es contra 0")
    void anLlmWithNoCreditHasNothingToTakeBack() {
        settledAs(ChallengeType.LLM, A);

        AdjustmentOutcome outcome = rectifier.rectify(command(1, D, "0"), ACCOUNT);

        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
        assertEquals(0, BigDecimal.ZERO.compareTo(outcome.coinsDelta()));
        assertEquals(D, recordedRevision().getVerdict());
    }

    @Test
    @DisplayName("Un LLM desaprobado que se rectifica a aprobado no acredita, sea cual sea el monto")
    void aDisapprovedLlmRectifiedToApprovedCreditsNothing() {
        settledAs(ChallengeType.LLM, D);

        AdjustmentOutcome outcome = rectifier.rectify(command(1, A, "25.00"), ACCOUNT);

        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
        assertEquals(0, BigDecimal.ZERO.compareTo(outcome.coinsDelta()));
        assertEquals(A, recordedRevision().getVerdict());
    }

    @Test
    @DisplayName("Un NORMAL aprobado con 0 monedas que se rectifica a desaprobado y vuelve no mueve nada")
    void aNormalApprovedWithZeroCoinsMovesNothing() {
        settledAs(ChallengeType.NORMAL, A);

        rectifier.rectify(command(1, D, "0"), ACCOUNT);

        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("Un LIVES nunca mueve monedas: se registra la revisión con el veredicto nuevo y delta 0")
    void aLivesRecoveryNeverMovesCoins() {
        settledAs(ChallengeType.LIVES, A);

        AdjustmentOutcome toDisapproved = rectifier.rectify(command(1, D, "0"), ACCOUNT);

        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
        assertEquals(0, BigDecimal.ZERO.compareTo(toDisapproved.coinsDelta()));
        assertEquals(D, recordedRevision().getVerdict());
    }

    @Test
    @DisplayName("Un LIVES que vuelve a aprobado con un total de monedas igual no acredita nada")
    void aLivesRecoveryBackToApprovedIgnoresTheTotal() {
        settledAs(ChallengeType.LIVES, A);
        lastRevisionWas(1, D, "0");

        AdjustmentOutcome outcome = rectifier.rectify(command(2, A, "30.00"), ACCOUNT);

        verify(adjustments, never()).applyAdjustment(any(), any(), any(), anyInt());
        assertEquals(0, BigDecimal.ZERO.compareTo(outcome.coinsDelta()));
        assertEquals(A, recordedRevision().getVerdict());
    }

    @Test
    @DisplayName("Un salto de revisiones es válido: de la 1 a la 5")
    void aJumpInRevisionsIsValid() {
        settledAs(ChallengeType.NORMAL, D);
        lastRevisionWas(1, D, "0");

        rectifier.rectify(command(5, A, "25.00"), ACCOUNT);

        verify(adjustments).applyAdjustment(ACCOUNT, ATTEMPT, new BigDecimal("25.00"), 5);
        assertEquals(5, recordedRevision().getResultRevision());
    }

    @Test
    @DisplayName("La misma revisión con el mismo veredicto y total es un reenvío: ni asiento ni fila nueva")
    void theSameRevisionWithTheSameContentIsAResend() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("30.00");
        lastRevisionWas(2, A, "30.00");

        AdjustmentOutcome outcome = rectifier.rectify(command(2, A, "30.00"), ACCOUNT);

        nothingWasWritten();
        assertEquals(0, BigDecimal.ZERO.compareTo(outcome.coinsDelta()));
        assertEquals(0, new BigDecimal("30.00").compareTo(outcome.coinsTotal()));
    }

    @Test
    @DisplayName("La misma revisión con otro total es REVISION_CONFLICT")
    void theSameRevisionWithAnotherTotalIsAConflict() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("30.00");
        lastRevisionWas(2, A, "30.00");

        assertThrows(RevisionConflictException.class, () -> rectifier.rectify(command(2, A, "40.00"), ACCOUNT));
        nothingWasWritten();
    }

    @Test
    @DisplayName("La misma revisión con otro veredicto es REVISION_CONFLICT")
    void theSameRevisionWithAnotherVerdictIsAConflict() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("30.00");
        lastRevisionWas(2, A, "0");

        assertThrows(RevisionConflictException.class, () -> rectifier.rectify(command(2, D, "0"), ACCOUNT));
        nothingWasWritten();
    }

    @Test
    @DisplayName("Una revisión menor a la última aplicada es STALE_REVISION")
    void anOlderRevisionIsStale() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("30.00");
        lastRevisionWas(3, A, "30.00");

        assertThrows(StaleRevisionException.class, () -> rectifier.rectify(command(2, D, "0"), ACCOUNT));
        nothingWasWritten();
    }

    @Test
    @DisplayName("Un intento sin cierre liquidado no se rectifica y no se escribe nada")
    void anAttemptThatWasNotSettledIsRefused() {
        when(settlements.requireSettled(ACCOUNT, ATTEMPT)).thenThrow(new AttemptNotSettledException(ACCOUNT, ATTEMPT));

        assertThrows(AttemptNotSettledException.class, () -> rectifier.rectify(command(1, D, "0"), ACCOUNT));
        nothingWasWritten();
    }

    @Test
    @DisplayName("Un intento con monedas revertidas es ATTEMPT_ALREADY_REVERSED")
    void anAttemptWhoseCoinsWereReversedIsRefused() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("20.00");
        when(coins.anyReversed(any())).thenReturn(true);

        assertThrows(AttemptAlreadyReversedException.class, () -> rectifier.rectify(command(2, D, "0"), ACCOUNT));
        nothingWasWritten();
    }

    @Test
    @DisplayName("Un intento con la vida revertida es ATTEMPT_ALREADY_REVERSED")
    void anAttemptWhoseLifeWasReversedIsRefused() {
        settledAs(ChallengeType.NORMAL, D);
        when(lives.isAttemptReversed(ACCOUNT, ATTEMPT)).thenReturn(true);

        assertThrows(AttemptAlreadyReversedException.class, () -> rectifier.rectify(command(2, A, "30.00"), ACCOUNT));
    }

    @Test
    @DisplayName("Un intento con cargas de ítems devueltas es ATTEMPT_ALREADY_REVERSED")
    void anAttemptWhoseChargesCameBackIsRefused() {
        settledAs(ChallengeType.NORMAL, D);
        when(charges.anyChargeRestored(ACCOUNT, ATTEMPT)).thenReturn(true);

        assertThrows(AttemptAlreadyReversedException.class, () -> rectifier.rectify(command(2, A, "30.00"), ACCOUNT));
    }

    @Test
    @DisplayName("Si el ajuste se bloquea por monedas reservadas no se registra la revisión")
    void aBlockedAdjustmentRecordsNoRevision() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("30.00");
        when(adjustments.applyAdjustment(any(), any(), any(), anyInt())).thenThrow(
                new AdjustmentBlockedByPendingHoldsException(ACCOUNT, BigDecimal.ZERO, BigDecimal.TEN));

        assertThrows(AdjustmentBlockedByPendingHoldsException.class,
                () -> rectifier.rectify(command(2, D, "0"), ACCOUNT));
        verify(revisions, never()).insert(any());
    }

    @Test
    @DisplayName("Un cambio de veredicto mueve la vida y el escudo con el estado inicial del cierre")
    void aChangeOfVerdictMovesLifeAndShieldFromTheClosureState() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00");
        AttemptState lost = new AttemptState(true, false, false);
        when(lifeShield.adjust(eq(ACCOUNT), eq(ATTEMPT), eq(ChallengeType.NORMAL), eq(D), eq(AttemptState.NONE),
                eq(2))).thenReturn(new LifeShieldOutcome(lost, -1, 0));

        AdjustmentOutcome outcome = rectifier.rectify(command(2, D, "0"), ACCOUNT);

        assertEquals(-1, outcome.lifeDelta());
        assertEquals(0, outcome.chargesDelta());
        assertEquals(true, recordedRevision().isLifeLost());
    }

    @Test
    @DisplayName("El escudo gastado queda en la fila y se informa en chargesDelta")
    void theSpentShieldIsRecordedOnTheRow() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00");
        when(lifeShield.adjust(any(), any(), any(), eq(D), any(), anyInt()))
                .thenReturn(new LifeShieldOutcome(new AttemptState(false, true, false), 0, -1));

        AdjustmentOutcome outcome = rectifier.rectify(command(2, D, "0"), ACCOUNT);

        assertEquals(-1, outcome.chargesDelta());
        assertEquals(0, outcome.lifeDelta());
        assertEquals(true, recordedRevision().isShieldSpent());
    }

    @Test
    @DisplayName("Con el mismo veredicto la vida y el escudo no se tocan, pero el estado se arrastra")
    void theSameVerdictCarriesTheStateOn() {
        settledAs(ChallengeType.NORMAL, D);
        AttemptState lost = new AttemptState(true, false, false);
        when(lifeShield.initialState(any(), any(), any())).thenReturn(lost);

        AdjustmentOutcome outcome = rectifier.rectify(command(2, D, "0"), ACCOUNT);

        verify(lifeShield, never()).adjust(any(), any(), any(), any(), any(), anyInt());
        assertEquals(0, outcome.lifeDelta());
        assertEquals(true, recordedRevision().isLifeLost());
    }

    @Test
    @DisplayName("Después de la primera revisión se usa el estado guardado, no el del cierre")
    void afterTheFirstRevisionTheStoredStateIsUsed() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00", "-50.00");
        AttemptState stored = new AttemptState(false, true, false);
        when(revisions.lockLatest(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(
                new AppliedRevision(2, D, BigDecimal.ZERO, stored)));

        rectifier.rectify(command(3, A, "50.00"), ACCOUNT);

        verify(lifeShield).adjust(ACCOUNT, ATTEMPT, ChallengeType.NORMAL, A, stored, 3);
        verify(lifeShield, never()).initialState(any(), any(), any());
    }

    @Test
    @DisplayName("Si la vida o el escudo se rechazan no se registra la revisión")
    void aRefusedLifeMovementRecordsNoRevision() {
        settledAs(ChallengeType.NORMAL, A);
        creditedWith("50.00");
        when(lifeShield.adjust(any(), any(), any(), any(), any(), anyInt())).thenThrow(
                new LivesAdjustmentBlockedByPendingHoldsException(ACCOUNT, 0, 1));

        assertThrows(LivesAdjustmentBlockedByPendingHoldsException.class,
                () -> rectifier.rectify(command(2, D, "0"), ACCOUNT));
        verify(revisions, never()).insert(any());
    }
}
