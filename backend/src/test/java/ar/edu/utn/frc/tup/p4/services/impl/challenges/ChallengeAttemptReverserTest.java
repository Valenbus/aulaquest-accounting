package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.SettledClosure;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptNotSettledException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.NothingToReverseException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.ReversalDataMismatchException;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryChargeRestoreService;
import ar.edu.utn.frc.tup.p4.services.lives.LifeReversalService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * What the reverser checks and in which order it gives things back; the coins, the life and the item
 * charges themselves are the job of the services it calls, each with its own tests.
 */
class ChallengeAttemptReverserTest {
    private final ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService lifeOutcomeService =
            mock(ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService.class);

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID PROFESSOR = UUID.fromString("5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11");
    private static final String ATTEMPT = "att-1";
    private static final UUID ITEM = UUID.fromString("3fa85f64-5717-4562-b3fc-2c963f66afa6");
    private static final AttemptState LOST = new AttemptState(true, false, false);

    private final ChallengeSettlementService settlements = mock(ChallengeSettlementService.class);
    private final LedgerReversalService coins = mock(LedgerReversalService.class);
    private final LifeReversalService lives = mock(LifeReversalService.class);
    private final InventoryChargeRestoreService charges = mock(InventoryChargeRestoreService.class);
    private final ChallengeLifeShieldAdjuster lifeShield = mock(ChallengeLifeShieldAdjuster.class);
    private final ChallengeAttemptReverser reverser = new ChallengeAttemptReverser(settlements, coins, lives,
            charges, lifeShield, lifeOutcomeService);

    private final CoinsLedgerEntryEntity credit = mock(CoinsLedgerEntryEntity.class);

    private void settledAs(ChallengeType type, AttemptStatus verdict) {
        when(settlements.requireSettled(ACCOUNT, ATTEMPT)).thenReturn(new SettledClosure(type, verdict));
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of());
        when(lifeShield.currentState(any(), any(), any())).thenReturn(AttemptState.NONE);
        when(lives.findReversalLifeOutcome(any(), any(), any())).thenReturn(java.util.Optional.of(
                new ar.edu.utn.frc.tup.p4.dtos.challenges.ReversalLifeOutcome(0,
                        ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason.REVERSED_NO_LIFE_CHANGE)));
        when(charges.findSpentChargeItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of());
        when(charges.findClosureSpentChargeItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of());
    }

    // The closure spent the charge of the item and nothing gave it back.
    private void theItemWasSpent() {
        when(charges.findSpentChargeItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(ITEM));
        when(charges.findClosureSpentChargeItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(ITEM));
    }

    // The attempt holds the state and the life service reverses its life.
    private void theLifeState(AttemptState state) {
        when(lifeShield.currentState(any(), any(), any())).thenReturn(state);
        when(lives.reverseAttemptLife(ACCOUNT, ATTEMPT, state, PROFESSOR, ActorRole.PROFESSOR,
                "Intento invalidado")).thenReturn(true);
    }

    private void aCreditOf(String amount) {
        when(credit.getId()).thenReturn(UUID.randomUUID());
        when(credit.getAmount()).thenReturn(new BigDecimal(amount));
        when(credit.getMovementType()).thenReturn(CoinMovementType.CHALLENGE_CREDIT);
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of(credit));
    }

    // An adjustment of a rectification: a credit or a debit of the same attempt.
    private static CoinsLedgerEntryEntity anAdjustmentOf(String amount) {
        CoinsLedgerEntryEntity adjustment = mock(CoinsLedgerEntryEntity.class);
        when(adjustment.getId()).thenReturn(UUID.randomUUID());
        when(adjustment.getAmount()).thenReturn(new BigDecimal(amount));
        when(adjustment.getMovementType()).thenReturn(new BigDecimal(amount).signum() > 0
                ? CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT : CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT);
        return adjustment;
    }

    private static ChallengeReversalCommand command(ChallengeType type, AttemptStatus verdict, String coins,
                                                    List<UUID> items) {
        return new ChallengeReversalCommand(new ChallengeAttemptCommand("evt-1", "motor", "stu-1", "crs-1", ATTEMPT,
                type, verdict, new BigDecimal(coins), false, items, false, List.of(), BigDecimal.ZERO, false), "Intento invalidado",
                PROFESSOR, ActorRole.PROFESSOR);
    }

    @Test
    @DisplayName("Revierte monedas, vida y cargas, en ese orden, con el actor y el motivo del profesor")
    void givesBackCoinsThenLifeThenCharges() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        aCreditOf("50.00");
        theLifeState(LOST);
        theItemWasSpent();
        when(charges.restoreChargesForChallenge(ACCOUNT, ATTEMPT, PROFESSOR, ActorRole.PROFESSOR)).thenReturn(1);

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of(ITEM)), ACCOUNT);

        InOrder order = inOrder(coins, lives, charges);
        order.verify(coins).reverseChallengeTransactions(List.of(credit.getId()), PROFESSOR, ActorRole.PROFESSOR,
                "Intento invalidado");
        order.verify(lives).reverseAttemptLife(ACCOUNT, ATTEMPT, LOST, PROFESSOR, ActorRole.PROFESSOR,
                "Intento invalidado");
        order.verify(charges).restoreChargesForChallenge(ACCOUNT, ATTEMPT, PROFESSOR, ActorRole.PROFESSOR);
        assertEquals(new ReversalOutcome(true, true, 1), outcome);
    }

    @Test
    @DisplayName("Si el intento solo movió vidas no toca monedas ni ítems")
    void onlyTheLifeWhenOnlyTheLifeMoved() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        theLifeState(LOST);

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "0", List.of()), ACCOUNT);

        verify(lives).reverseAttemptLife(any(), any(), any(), any(), any(), any());
        verify(coins, never()).reverseChallengeTransactions(any(), any(), any(), any());
        verify(charges, never()).restoreChargesForChallenge(any(), any(), any(), any());
        assertEquals(new ReversalOutcome(false, true, 0), outcome);
    }

    @Test
    @DisplayName("Un intento sin cierre liquidado no se revierte")
    void anAttemptThatWasNotSettledIsRefused() {
        when(settlements.requireSettled(ACCOUNT, ATTEMPT)).thenThrow(new AttemptNotSettledException(ACCOUNT, ATTEMPT));

        assertThrows(AttemptNotSettledException.class, () -> reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of()), ACCOUNT));
        verifyNoMoreInteractions(coins, lives, charges);
    }

    @Test
    @DisplayName("Lo que Motor repite tiene que ser lo que se liquidó: tipo, veredicto, monedas e ítems")
    void whatMotorRepeatsMustBeWhatWasSettled() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        aCreditOf("50.00");
        theItemWasSpent();

        assertAll(
                () -> assertThrows(ReversalDataMismatchException.class, () -> reverser.reverse(
                        command(ChallengeType.LLM, AttemptStatus.APPROVED, "50.00", List.of(ITEM)), ACCOUNT)),
                () -> assertThrows(ReversalDataMismatchException.class, () -> reverser.reverse(
                        command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "0", List.of(ITEM)), ACCOUNT)),
                () -> assertThrows(ReversalDataMismatchException.class, () -> reverser.reverse(
                        command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "60.00", List.of(ITEM)), ACCOUNT)),
                () -> assertThrows(ReversalDataMismatchException.class, () -> reverser.reverse(
                        command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of()), ACCOUNT)));
        verify(coins, never()).reverseChallengeTransactions(any(), any(), any(), any());
        verify(charges, never()).restoreChargesForChallenge(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Motor puede listar más ítems de los que se gastaron: solo se devuelven los gastados")
    void motorMayListMoreItemsThanWereSpent() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        aCreditOf("50.00");
        theItemWasSpent();
        UUID shieldThatWasKept = UUID.randomUUID();

        reverser.reverse(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00",
                List.of(ITEM, shieldThatWasKept)), ACCOUNT);

        verify(charges).restoreChargesForChallenge(ACCOUNT, ATTEMPT, PROFESSOR, ActorRole.PROFESSOR);
    }

    @Test
    @DisplayName("Un LLM aprobado o un NORMAL con 0 monedas no tiene crédito que revertir")
    void aClosureThatCreditsNothingMatchesAnEmptyLedger() {
        settledAs(ChallengeType.LLM, AttemptStatus.APPROVED);
        theItemWasSpent();

        when(charges.restoreChargesForChallenge(ACCOUNT, ATTEMPT, PROFESSOR, ActorRole.PROFESSOR)).thenReturn(1);

        // Motor sends an amount for an LLM that is never credited: nothing to compare with.
        assertEquals(new ReversalOutcome(false, false, 1), reverser.reverse(
                command(ChallengeType.LLM, AttemptStatus.APPROVED, "50.00", List.of(ITEM)), ACCOUNT));
    }

    @Test
    @DisplayName("Un intento sin asientos ni cargas gastadas no tiene nada que revertir")
    void nothingToReverse() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);

        assertThrows(NothingToReverseException.class, () -> reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "0", List.of()), ACCOUNT));
        verify(coins, never()).reverseChallengeTransactions(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Una carga ya devuelta es un intento ya revertido")
    void anAttemptWhoseChargeAlreadyCameBackWasAlreadyReversed() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        theItemWasSpent();
        when(charges.anyChargeRestored(ACCOUNT, ATTEMPT)).thenReturn(true);

        assertThrows(AttemptAlreadyReversedException.class, () -> reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "0", List.of(ITEM)), ACCOUNT));
        verify(charges, never()).restoreChargesForChallenge(any(), any(), any(), any());
    }

    @Test
    @DisplayName("Si lo único que gastó el intento son cargas de ítems revocados, no hay nada que revertir")
    void onlyRevokedItemsMeansNothingToReverse() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        theItemWasSpent();
        when(charges.restoreChargesForChallenge(ACCOUNT, ATTEMPT, PROFESSOR, ActorRole.PROFESSOR)).thenReturn(0);

        assertThrows(NothingToReverseException.class, () -> reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "0", List.of(ITEM)), ACCOUNT));
    }

    @Test
    @DisplayName("Una carga que no vuelve (ítem revocado) no hace fallar la reversión de lo demás")
    void aRevokedItemGivesNothingBackButTheRestIsReversed() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        aCreditOf("50.00");
        theItemWasSpent();
        when(charges.restoreChargesForChallenge(ACCOUNT, ATTEMPT, PROFESSOR, ActorRole.PROFESSOR)).thenReturn(0);

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of(ITEM)), ACCOUNT);

        assertTrue(outcome.coinsReversed());
        assertFalse(outcome.lifeReversed());
        assertEquals(0, outcome.chargesRestored());
    }

    @Test
    @DisplayName("Un intento rectificado revierte el neto: el crédito original y cada ajuste, en una sola llamada")
    void aRectifiedAttemptIsReversedByItsNet() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        aCreditOf("50.00");
        CoinsLedgerEntryEntity down = anAdjustmentOf("-30.00");
        CoinsLedgerEntryEntity up = anAdjustmentOf("10.00");
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of(credit, down, up));

        // Motor repeats the original closure: 50, not the net of 30.
        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of()), ACCOUNT);

        verify(coins).reverseChallengeTransactions(List.of(credit.getId(), down.getId(), up.getId()), PROFESSOR,
                ActorRole.PROFESSOR, "Intento invalidado");
        assertEquals(new ReversalOutcome(true, false, 0), outcome);
    }

    @Test
    @DisplayName("Un intento sin crédito original pero con ajustes se revierte; Motor repite 0 monedas")
    void anAttemptWithoutOriginalCreditButWithAdjustmentsIsReversed() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        CoinsLedgerEntryEntity up = anAdjustmentOf("20.00");
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of(up));

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "0", List.of()), ACCOUNT);

        verify(coins).reverseChallengeTransactions(List.of(up.getId()), PROFESSOR, ActorRole.PROFESSOR,
                "Intento invalidado");
        assertTrue(outcome.coinsReversed());
    }

    @Test
    @DisplayName("Un neto de 0 (+20 y -20) igual se revierte: no es NOTHING_TO_REVERSE")
    void aNetOfZeroIsStillReversed() {
        settledAs(ChallengeType.LLM, AttemptStatus.APPROVED);
        CoinsLedgerEntryEntity up = anAdjustmentOf("20.00");
        CoinsLedgerEntryEntity down = anAdjustmentOf("-20.00");
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of(up, down));

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.LLM, AttemptStatus.APPROVED, "0", List.of()), ACCOUNT);

        verify(coins).reverseChallengeTransactions(List.of(up.getId(), down.getId()), PROFESSOR,
                ActorRole.PROFESSOR, "Intento invalidado");
        assertTrue(outcome.coinsReversed());
    }

    @Test
    @DisplayName("Un intento rectificado a desaprobado revierte la vida que perdió aunque el cierre fue aprobado")
    void aRectifiedAttemptReversesTheLifeItLostAfterwards() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        theLifeState(LOST);

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "0", List.of()), ACCOUNT);

        verify(lives).reverseAttemptLife(ACCOUNT, ATTEMPT, LOST, PROFESSOR, ActorRole.PROFESSOR,
                "Intento invalidado");
        assertEquals(new ReversalOutcome(false, true, 0), outcome);
    }

    @Test
    @DisplayName("Un LIVES aprobado sin asiento igual revierte la vida: no es NOTHING_TO_REVERSE")
    void anApprovedRecoveryWithoutEntryStillReversesALife() {
        settledAs(ChallengeType.LIVES, AttemptStatus.APPROVED);
        theLifeState(new AttemptState(false, false, true));

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.LIVES, AttemptStatus.APPROVED, "0", List.of()), ACCOUNT);

        assertTrue(outcome.lifeReversed());
    }

    @Test
    @DisplayName("Una carga que gastó una rectificación se devuelve, sin que Motor la liste")
    void aChargeSpentByARectificationIsGivenBackWithoutMotorListingIt() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        // The closure spent nothing; a rectification to disapproved spent the shield.
        when(charges.findSpentChargeItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(ITEM));
        when(charges.restoreChargesForChallenge(ACCOUNT, ATTEMPT, PROFESSOR, ActorRole.PROFESSOR)).thenReturn(1);

        ReversalOutcome outcome = reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "0", List.of()), ACCOUNT);

        assertEquals(new ReversalOutcome(false, false, 1), outcome);
    }

    @Test
    @DisplayName("Un intento con la vida ya revertida es un intento ya revertido")
    void anAttemptWhoseLifeWasAlreadyReversedWasAlreadyReversed() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE);
        when(lives.isAttemptReversed(ACCOUNT, ATTEMPT)).thenReturn(true);

        assertThrows(AttemptAlreadyReversedException.class, () -> reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "0", List.of()), ACCOUNT));
        verify(lives, never()).reverseAttemptLife(any(), any(), any(), any(), any(), any());
    }

    private static void assertAll(org.junit.jupiter.api.function.Executable... checks) {
        org.junit.jupiter.api.Assertions.assertAll(checks);
    }

    @Test
    @DisplayName("Solo el tipo o el veredicto distinto ya es un desajuste, aunque monedas e ítems coincidan")
    void onlyTheTypeOrTheVerdictDifferingIsAMismatch() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        theItemWasSpent();

        // No credit and zero coins on both sides, the same spent item listed: only the type differs.
        ReversalDataMismatchException type = assertThrows(ReversalDataMismatchException.class,
                () -> reverser.reverse(command(ChallengeType.LLM, AttemptStatus.APPROVED, "0", List.of(ITEM)),
                        ACCOUNT));
        ReversalDataMismatchException verdict = assertThrows(ReversalDataMismatchException.class,
                () -> reverser.reverse(command(ChallengeType.NORMAL, AttemptStatus.DISAPPROVE, "0", List.of(ITEM)),
                        ACCOUNT));

        assertEquals("challenge_type or result.status", type.getWhat());
        assertEquals("challenge_type or result.status", verdict.getWhat());
        verify(charges, never()).restoreChargesForChallenge(any(), any(), any(), any());
    }

    @Test
    @DisplayName("El desajuste dice qué chequeo falló: monedas o ítems")
    void aMismatchSaysWhichCheckFailed() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        aCreditOf("50.00");
        theItemWasSpent();

        assertEquals("resources.coins", assertThrows(ReversalDataMismatchException.class, () -> reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "60.00", List.of(ITEM)), ACCOUNT)).getWhat());
        assertEquals("resources.active_item", assertThrows(ReversalDataMismatchException.class, () ->
                reverser.reverse(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of()),
                        ACCOUNT)).getWhat());
    }

    @Test
    @DisplayName("Un crédito partido en crédito y bono (#585) se compara por el total y se revierte entero")
    void aCreditSplitInCreditAndBonusIsComparedByTheTotalAndReversedWhole() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        aCreditOf("30.00");
        CoinsLedgerEntryEntity bonus = mock(CoinsLedgerEntryEntity.class);
        when(bonus.getId()).thenReturn(UUID.randomUUID());
        when(bonus.getAmount()).thenReturn(new BigDecimal("20.00"));
        when(bonus.getMovementType()).thenReturn(CoinMovementType.CHALLENGE_BONUS_CREDIT);
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of(credit, bonus));

        reverser.reverse(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of()), ACCOUNT);

        verify(coins).reverseChallengeTransactions(List.of(credit.getId(), bonus.getId()), PROFESSOR,
                ActorRole.PROFESSOR, "Intento invalidado");
        assertThrows(ReversalDataMismatchException.class, () -> reverser.reverse(
                command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "30.00", List.of()), ACCOUNT));
    }

    @Test
    @DisplayName("Si los bonos fueron todo el monto, el único asiento es el del bono y también se revierte")
    void aBonusAsTheOnlyEntryIsReversed() {
        settledAs(ChallengeType.NORMAL, AttemptStatus.APPROVED);
        CoinsLedgerEntryEntity bonus = mock(CoinsLedgerEntryEntity.class);
        when(bonus.getId()).thenReturn(UUID.randomUUID());
        when(bonus.getAmount()).thenReturn(new BigDecimal("50.00"));
        when(bonus.getMovementType()).thenReturn(CoinMovementType.CHALLENGE_BONUS_CREDIT);
        when(coins.findChallengeAcreditations(ACCOUNT, ATTEMPT)).thenReturn(List.of(bonus));

        reverser.reverse(command(ChallengeType.NORMAL, AttemptStatus.APPROVED, "50.00", List.of()), ACCOUNT);

        verify(coins).reverseChallengeTransactions(List.of(bonus.getId()), PROFESSOR, ActorRole.PROFESSOR,
                "Intento invalidado");
    }
}
