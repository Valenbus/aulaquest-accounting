package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.AppliedRevision;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeResultRevisionRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryShieldAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeAdjustmentService;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * What a change of verdict does to the life and the shield: the state to reach comes from the new
 * verdict with the rules of a normal closure, compared with the state the attempt holds. The ledger,
 * the counters and the items have their own tests.
 */
class ChallengeLifeShieldAdjusterTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String ATTEMPT = "att-1";
    private static final AttemptStatus A = AttemptStatus.APPROVED;
    private static final AttemptStatus D = AttemptStatus.DISAPPROVE;
    private static final AttemptState LOST = new AttemptState(true, false, false);
    private static final AttemptState SHIELD_SPENT = new AttemptState(false, true, false);
    private static final AttemptState RECOVERED = new AttemptState(false, false, true);

    private final LifeAdjustmentService lives = mock(LifeAdjustmentService.class);
    private final InventoryShieldAdjustmentService shield = mock(InventoryShieldAdjustmentService.class);
    private final LifeHoldTransactionService holds = mock(LifeHoldTransactionService.class);
    private final ChallengeResultRevisionRepository revisions = mock(ChallengeResultRevisionRepository.class);
    private final ChallengeLifeShieldAdjuster adjuster =
            new ChallengeLifeShieldAdjuster(lives, shield, holds, revisions);

    private void aLifeWasAtStake() {
        when(holds.findLifeHold(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(mock(LifeHoldEntity.class)));
    }

    private LifeShieldOutcome adjust(ChallengeType type, AttemptStatus verdict, AttemptState before) {
        return adjuster.adjust(ACCOUNT, ATTEMPT, type, verdict, before, 2);
    }

    @Test
    @DisplayName("Aprobado a desaprobado con un escudo gastable: gasta una carga y la vida se conserva")
    void aShieldSavesTheLife() {
        aLifeWasAtStake();
        when(shield.spendShieldCharge(ACCOUNT, ATTEMPT, 2)).thenReturn(-1);

        LifeShieldOutcome outcome = adjust(ChallengeType.NORMAL, D, AttemptState.NONE);

        assertEquals(new LifeShieldOutcome(SHIELD_SPENT, 0, -1), outcome);
        verify(lives, never()).loseLife(any(), any(), anyInt());
    }

    @Test
    @DisplayName("Aprobado a desaprobado sin escudo gastable: se pierde la vida")
    void withoutAShieldTheLifeIsLost() {
        aLifeWasAtStake();
        when(shield.spendShieldCharge(ACCOUNT, ATTEMPT, 2)).thenReturn(0);
        when(lives.loseLife(ACCOUNT, ATTEMPT, 2)).thenReturn(-1);

        assertEquals(new LifeShieldOutcome(LOST, -1, 0), adjust(ChallengeType.NORMAL, D, AttemptState.NONE));
    }

    @Test
    @DisplayName("Con 0 vidas la pérdida igual cuenta: el estado queda con la vida perdida y el delta es 0")
    void atZeroLivesTheLossStillCounts() {
        aLifeWasAtStake();
        when(lives.loseLife(ACCOUNT, ATTEMPT, 2)).thenReturn(0);

        assertEquals(new LifeShieldOutcome(LOST, 0, 0), adjust(ChallengeType.NORMAL, D, AttemptState.NONE));
    }

    @Test
    @DisplayName("hadLifeAtStake: cuenta un hold en cualquier estado y no uno inexistente")
    void hadLifeAtStakeCountsAnyHoldButNotAMissingOne() {
        when(holds.findLifeHold(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(releasedHold(
                LifeHoldReleaseReason.STALE_RESERVATION)));
        assertTrue(adjuster.hadLifeAtStake(ACCOUNT, ATTEMPT));

        when(holds.findLifeHold(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());
        assertFalse(adjuster.hadLifeAtStake(ACCOUNT, ATTEMPT));
    }

    @Test
    @DisplayName("Un hold liberado por otro motivo sigue contando como vida en juego")
    void aHoldReleasedForAnotherReasonStillCounts() {
        when(holds.findLifeHold(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(releasedHold(
                LifeHoldReleaseReason.STALE_RESERVATION)));
        when(lives.loseLife(ACCOUNT, ATTEMPT, 2)).thenReturn(-1);

        assertEquals(new LifeShieldOutcome(LOST, -1, 0), adjust(ChallengeType.NORMAL, D, AttemptState.NONE));
    }

    private static LifeHoldEntity releasedHold(LifeHoldReleaseReason reason) {
        LifeHoldEntity hold = LifeHoldEntity.open(UUID.randomUUID(), ACCOUNT, "stu-1", "crs-1",
                ATTEMPT, "test-user");
        hold.release(reason, "test-user");
        return hold;
    }

    @Test
    @DisplayName("Sin vida en juego (sin life_hold) no se mueve nada, ni escudo ni vida")
    void withoutALifeAtStakeNothingMoves() {
        when(holds.findLifeHold(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());

        assertEquals(LifeShieldOutcome.unchanged(AttemptState.NONE), adjust(ChallengeType.NORMAL, D,
                AttemptState.NONE));
        assertEquals(LifeShieldOutcome.unchanged(LOST), adjust(ChallengeType.NORMAL, A, LOST));
        verifyNoInteractions(lives, shield);
    }

    @Test
    @DisplayName("Un LLM nunca cuesta una vida, aunque el veredicto cambie")
    void anLlmNeverCostsALife() {
        assertEquals(LifeShieldOutcome.unchanged(AttemptState.NONE), adjust(ChallengeType.LLM, D,
                AttemptState.NONE));
        verifyNoInteractions(lives, shield, holds);
    }

    @Test
    @DisplayName("Desaprobado a aprobado: la vida perdida vuelve")
    void theLostLifeComesBack() {
        aLifeWasAtStake();
        when(lives.returnLostLife(ACCOUNT, ATTEMPT, 2)).thenReturn(1);

        assertEquals(new LifeShieldOutcome(AttemptState.NONE, 1, 0), adjust(ChallengeType.NORMAL, A, LOST));
        verify(shield, never()).restoreShieldCharge(any(), any(), anyInt());
    }

    @Test
    @DisplayName("Desaprobado a aprobado con el escudo gastado: la carga vuelve y no hay vida que devolver")
    void theShieldChargeComesBack() {
        aLifeWasAtStake();
        when(shield.restoreShieldCharge(ACCOUNT, ATTEMPT, 2)).thenReturn(1);

        assertEquals(new LifeShieldOutcome(AttemptState.NONE, 0, 1), adjust(ChallengeType.NORMAL, A,
                SHIELD_SPENT));
        verify(lives, never()).returnLostLife(any(), any(), anyInt());
    }

    @Test
    @DisplayName("Si el escudo estaba revocado la carga no vuelve, pero el estado deja de estar gastado")
    void aRevokedShieldGivesNothingBack() {
        aLifeWasAtStake();
        when(shield.restoreShieldCharge(ACCOUNT, ATTEMPT, 2)).thenReturn(0);

        assertEquals(new LifeShieldOutcome(AttemptState.NONE, 0, 0), adjust(ChallengeType.NORMAL, A,
                SHIELD_SPENT));
    }

    @Test
    @DisplayName("Una recuperación aprobada pasa a desaprobada: se quita la vida")
    void anApprovedRecoveryLosesItsLife() {
        when(lives.takeRecoveredLife(ACCOUNT, ATTEMPT, 2)).thenReturn(-1);

        assertEquals(new LifeShieldOutcome(AttemptState.NONE, -1, 0), adjust(ChallengeType.LIVES, D, RECOVERED));
        verifyNoInteractions(shield, holds);
    }

    @Test
    @DisplayName("Una recuperación desaprobada pasa a aprobada con lugar bajo el máximo: gana la vida")
    void aDisapprovedRecoveryGainsItsLife() {
        when(lives.grantRecoveredLife(ACCOUNT, ATTEMPT, 2)).thenReturn(1);

        assertEquals(new LifeShieldOutcome(RECOVERED, 1, 0), adjust(ChallengeType.LIVES, A, AttemptState.NONE));
    }

    @Test
    @DisplayName("Pasa a aprobada con el alumno en el máximo: el asiento vale 0 y no gana ninguna vida")
    void anApprovalAtTheMaximumWinsNoLife() {
        when(lives.grantRecoveredLife(ACCOUNT, ATTEMPT, 2)).thenReturn(0);

        assertEquals(new LifeShieldOutcome(AttemptState.NONE, 0, 0), adjust(ChallengeType.LIVES, A,
                AttemptState.NONE));
    }

    @Test
    @DisplayName("Aprobado en el máximo, rectificado a desaprobado y otra vez a aprobado bajo el máximo: gana la vida")
    void anApprovalThatWonNothingCanWinLaterBelowTheMaximum() {
        assertEquals(LifeShieldOutcome.unchanged(AttemptState.NONE), adjust(ChallengeType.LIVES, D,
                AttemptState.NONE));
        verifyNoInteractions(lives);

        when(lives.grantRecoveredLife(ACCOUNT, ATTEMPT, 2)).thenReturn(1);

        assertEquals(new LifeShieldOutcome(RECOVERED, 1, 0), adjust(ChallengeType.LIVES, A, AttemptState.NONE));
    }

    @Test
    @DisplayName("Una recuperación que ya está en el estado pedido no mueve nada")
    void aRecoveryAlreadyInTheRequestedStateMovesNothing() {
        assertEquals(LifeShieldOutcome.unchanged(RECOVERED), adjust(ChallengeType.LIVES, A, RECOVERED));
        assertEquals(LifeShieldOutcome.unchanged(AttemptState.NONE), adjust(ChallengeType.LIVES, D,
                AttemptState.NONE));
        verifyNoInteractions(lives);
    }

    @Test
    @DisplayName("Si quitar la vida deja un hold pendiente sin cubrir, la excepción sube y nada queda escrito")
    void aBlockedLifeMovementPropagates() {
        aLifeWasAtStake();
        when(lives.loseLife(ACCOUNT, ATTEMPT, 2)).thenThrow(new LivesAdjustmentBlockedByPendingHoldsException(ACCOUNT,
                0, 1));

        assertThrows(LivesAdjustmentBlockedByPendingHoldsException.class,
                () -> adjust(ChallengeType.NORMAL, D, AttemptState.NONE));
    }

    @Test
    @DisplayName("Estado inicial: un LIVES aprobado gana la vida solo si el ledger la acredita; en el máximo no")
    void anApprovedRecoveryCountsAsALifeWonOnlyIfTheLedgerCreditedIt() {
        when(lives.hasWonRecoveredLife(ACCOUNT, ATTEMPT)).thenReturn(true);
        assertEquals(RECOVERED, adjuster.initialState(ACCOUNT, ATTEMPT,
                new SettledClosure(ChallengeType.LIVES, A)));

        when(lives.hasWonRecoveredLife(ACCOUNT, ATTEMPT)).thenReturn(false);
        assertEquals(AttemptState.NONE, adjuster.initialState(ACCOUNT, ATTEMPT,
                new SettledClosure(ChallengeType.LIVES, A)));
        assertEquals(AttemptState.NONE, adjuster.initialState(ACCOUNT, ATTEMPT,
                new SettledClosure(ChallengeType.LIVES, D)));
    }

    @Test
    @DisplayName("Estado inicial de un NORMAL: la pérdida sale del ledger y el escudo gastado del registro")
    void theInitialStateOfANormalAttemptComesFromTheLedgers() {
        when(lives.hasLostLife(ACCOUNT, ATTEMPT)).thenReturn(true);
        when(shield.isShieldSpent(ACCOUNT, ATTEMPT)).thenReturn(false);

        assertEquals(LOST, adjuster.initialState(ACCOUNT, ATTEMPT, new SettledClosure(ChallengeType.NORMAL, D)));

        when(lives.hasLostLife(ACCOUNT, ATTEMPT)).thenReturn(false);
        when(shield.isShieldSpent(ACCOUNT, ATTEMPT)).thenReturn(true);

        assertEquals(SHIELD_SPENT, adjuster.initialState(ACCOUNT, ATTEMPT,
                new SettledClosure(ChallengeType.NORMAL, D)));
    }

    @Test
    @DisplayName("El estado actual es el de la última revisión; sin revisiones, el del cierre")
    void theCurrentStateIsTheOneOfTheLastRevisionOrTheClosure() {
        SettledClosure closure = new SettledClosure(ChallengeType.NORMAL, A);
        when(revisions.lockLatest(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(
                new AppliedRevision(3, D, BigDecimal.ZERO, LOST)));
        assertEquals(LOST, adjuster.currentState(ACCOUNT, ATTEMPT, closure));
        verifyNoInteractions(lives, shield);

        when(revisions.lockLatest(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());
        assertEquals(AttemptState.NONE, adjuster.currentState(ACCOUNT, ATTEMPT, closure));
    }
}
