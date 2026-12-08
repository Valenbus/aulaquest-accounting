package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAdjustmentBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.NoLifeToTakeException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LifeAdjustmentServiceImpl;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import ar.edu.utn.frc.tup.p4.support.AccountDouble;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The life of a rectified attempt: what each movement writes and moves, and what it refuses. The
 * maximum of PAR-12 is read with prefetched, so Courses is never called under the lock.
 */
class LifeAdjustmentServiceImplTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String ATTEMPT = "att-1";
    private static final String USER = "00000000-0000-0000-0000-000000000000";

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LifeParametersProvider parameters = mock(LifeParametersProvider.class);
    private final LivesLedgerWriteService writer = mock(LivesLedgerWriteService.class);
    private final LivesLedgerRepository repository = mock(LivesLedgerRepository.class);
    private StudentAccount account;
    private int initialLives;
    private int initialLost;
    private final LifeAdjustmentServiceImpl service =
            new LifeAdjustmentServiceImpl(accounts, parameters, writer, repository);

    private void theAccount(int current, int reserved, int lost, int maxLives) {
        account = spy(AccountDouble.withLives(ACCOUNT, new AccountKey("stu-1", "crs-1"), current, reserved,
                lost));
        initialLives = current;
        initialLost = lost;
        when(accounts.lockById(ACCOUNT)).thenReturn(account);
        when(parameters.prefetched("crs-1")).thenReturn(new LifeParameters(1, Math.min(3, maxLives), maxLives));
    }

    @Test
    @DisplayName("Perder la vida por rectificar baja currentLives y sube totalLivesLost")
    void losingTheLifeTakesItAndCountsTheLoss() {
        theAccount(2, 0, 0, 3);

        int delta = service.loseLife(ACCOUNT, ATTEMPT, 1);

        assertEquals(-1, delta);
        assertEquals(1, account.getCurrentLives());
        assertEquals(1, account.getTotalLivesLost());
        verify(accounts).saveLocked(account);
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT, ACCOUNT, -1, 1, ATTEMPT, 1);
        verifyNoInteractions(parameters);
    }

    @Test
    @DisplayName("Con 0 vidas el asiento vale 0, pero la pérdida cuenta igual para el desempate")
    void atZeroLivesTheEntryIsZeroButTheLossCounts() {
        theAccount(0, 0, 2, 3);

        int delta = service.loseLife(ACCOUNT, ATTEMPT, 1);

        assertEquals(0, delta);
        assertEquals(0, account.getCurrentLives());
        assertEquals(3, account.getTotalLivesLost());
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT, ACCOUNT, 0, 0, ATTEMPT, 1);
    }

    @Test
    @DisplayName("No se quita la vida si un hold pendiente la necesita: no se escribe nada")
    void aLifeNeededByAPendingHoldIsNotTaken() {
        theAccount(1, 1, 0, 3);

        assertThrows(LivesAdjustmentBlockedByPendingHoldsException.class, () -> service.loseLife(ACCOUNT, ATTEMPT, 1));

        assertEquals(initialLives, account.getCurrentLives());
        assertEquals(initialLost, account.getTotalLivesLost());
        verify(accounts, never()).saveLocked(any());
        verify(writer, never()).recordAdjustment(any(), any(), anyInt(), anyInt(), anyString(), anyInt());
    }

    @Test
    @DisplayName("La vida perdida vuelve mientras haya lugar hasta el máximo, y totalLivesLost baja 1")
    void theLostLifeComesBackWhileThereIsRoom() {
        theAccount(2, 0, 1, 3);
        theLatestLoss(LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 1, ATTEMPT, null, USER));

        int delta = service.returnLostLife(ACCOUNT, ATTEMPT, 1);

        assertEquals(1, delta);
        assertEquals(3, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT, ACCOUNT, 1, 3, ATTEMPT, 1);
    }

    @Test
    @DisplayName("En el máximo el asiento vale 0, nunca lo pasa, y totalLivesLost baja 1 igual")
    void atTheMaximumTheReturnIsZeroAndTheLossIsForgotten() {
        theAccount(3, 0, 1, 3);
        theLatestLoss(LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 2, ATTEMPT, null, USER));

        int delta = service.returnLostLife(ACCOUNT, ATTEMPT, 1);

        assertEquals(0, delta);
        assertEquals(3, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT, ACCOUNT, 0, 3, ATTEMPT, 1);
    }

    @Test
    @DisplayName("Una cuenta por encima del máximo (porque bajó) no gana vidas: el asiento vale 0")
    void anAccountAboveALoweredMaximumGainsNothing() {
        theAccount(4, 0, 1, 2);
        theLatestLoss(LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 1, ATTEMPT, null, USER));

        assertEquals(0, service.returnLostLife(ACCOUNT, ATTEMPT, 1));
        assertEquals(4, account.getCurrentLives());
    }

    @Test
    @DisplayName("Si la pérdida no sacó nada (débito de 0) no se acredita nada, y totalLivesLost baja 1")
    void aLossThatTookNothingGivesBackNothing() {
        theAccount(0, 0, 1, 3);
        theLatestLoss(LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, 0, 0, ATTEMPT, USER, 1));

        int delta = service.returnLostLife(ACCOUNT, ATTEMPT, 1);

        assertEquals(0, delta);
        assertEquals(0, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT, ACCOUNT, 0, 0, ATTEMPT, 1);
    }

    @Test
    @DisplayName("Sin un débito de pérdida como último asiento es un dato roto: no se escribe ni se toca nada")
    void withoutALossDebitAsTheLatestEntryNothingIsWrittenOrTouched() {
        theAccount(2, 0, 1, 3);
        when(repository.findLatestLossEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());
        assertThrows(IllegalStateException.class, () -> service.returnLostLife(ACCOUNT, ATTEMPT, 1));

        theLatestLoss(LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, 1, 3, ATTEMPT, USER, 1));
        assertThrows(IllegalStateException.class, () -> service.returnLostLife(ACCOUNT, ATTEMPT, 1));

        assertEquals(initialLives, account.getCurrentLives());
        assertEquals(initialLost, account.getTotalLivesLost());
        verify(accounts, never()).saveLocked(any());
        verify(writer, never()).recordAdjustment(any(), any(), anyInt(), anyInt(), anyString(), anyInt());
    }

    private void theLatestLoss(LivesLedgerEntryEntity entry) {
        when(repository.findLatestLossEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(entry));
    }

    @Test
    @DisplayName("Si totalLivesLost ya está en 0 mientras hay una pérdida que devolver, es un fallo técnico")
    void aBrokenCounterOfLostLivesIsATechnicalFailure() {
        theAccount(2, 0, 0, 3);

        assertThrows(IllegalStateException.class, () -> service.returnLostLife(ACCOUNT, ATTEMPT, 1));

        assertEquals(initialLives, account.getCurrentLives());
        verify(writer, never()).recordAdjustment(any(), any(), anyInt(), anyInt(), anyString(), anyInt());
    }

    @Test
    @DisplayName("Quitar la vida de una recuperación baja currentLives y no toca totalLivesLost")
    void takingTheRecoveredLifeDoesNotTouchTheLossCounter() {
        theAccount(2, 1, 0, 3);

        int delta = service.takeRecoveredLife(ACCOUNT, ATTEMPT, 1);

        assertEquals(-1, delta);
        assertEquals(1, account.getCurrentLives());
        assertEquals(initialLost, account.getTotalLivesLost());
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT, ACCOUNT, -1, 1,
                ATTEMPT, 1);
    }

    @Test
    @DisplayName("No se quita la vida de una recuperación si dejaría la cuenta bajo lo reservado o bajo 0")
    void aRecoveredLifeIsNotTakenIfItUncoversAHoldOrGoesBelowZero() {
        theAccount(1, 1, 0, 3);
        assertThrows(LivesAdjustmentBlockedByPendingHoldsException.class,
                () -> service.takeRecoveredLife(ACCOUNT, ATTEMPT, 1));

        theAccount(0, 0, 0, 3);
        assertThrows(NoLifeToTakeException.class, () -> service.takeRecoveredLife(ACCOUNT, ATTEMPT, 1));

        assertEquals(initialLives, account.getCurrentLives());
        verify(writer, never()).recordAdjustment(any(), any(), anyInt(), anyInt(), anyString(), anyInt());
    }

    @Test
    @DisplayName("Acreditar la recuperación suma una vida hasta el máximo; en el máximo el asiento vale 0")
    void grantingTheRecoveryIsCappedAtTheMaximum() {
        theAccount(1, 0, 0, 3);
        assertEquals(1, service.grantRecoveredLife(ACCOUNT, ATTEMPT, 1));
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT, ACCOUNT, 1, 2,
                ATTEMPT, 1);

        theAccount(3, 0, 0, 3);
        assertEquals(0, service.grantRecoveredLife(ACCOUNT, ATTEMPT, 1));
        verify(writer).recordAdjustment(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT, ACCOUNT, 0, 3,
                ATTEMPT, 1);
        assertEquals(initialLost, account.getTotalLivesLost());
    }

    @Test
    @DisplayName("La recuperación ganó una vida solo si lo último de su familia acredita 1; en el máximo no ganó")
    void aRecoveryWonALifeOnlyWhenItsLatestEntryCreditsOne() {
        when(repository.findLatestRecoveryEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());
        assertFalse(service.hasWonRecoveredLife(ACCOUNT, ATTEMPT));

        theLatestRecovery(LifeMovementType.CHALLENGE_RECOVERY_CREDIT, 1);
        assertTrue(service.hasWonRecoveredLife(ACCOUNT, ATTEMPT));

        theLatestRecovery(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT, 1);
        assertTrue(service.hasWonRecoveredLife(ACCOUNT, ATTEMPT));

        theLatestRecovery(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT, 0);
        assertFalse(service.hasWonRecoveredLife(ACCOUNT, ATTEMPT));

        theLatestRecovery(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT, -1);
        assertFalse(service.hasWonRecoveredLife(ACCOUNT, ATTEMPT));
    }

    private void theLatestRecovery(LifeMovementType type, int quantity) {
        LivesLedgerEntryEntity entry = mock(LivesLedgerEntryEntity.class);
        when(entry.getMovementType()).thenReturn(type);
        when(entry.getQuantity()).thenReturn(quantity);
        when(repository.findLatestRecoveryEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(entry));
    }

    @Test
    @DisplayName("El intento le cuesta una vida al alumno si lo último de su familia de pérdida es un débito")
    void theAttemptCostsALifeWhenTheLatestLossEntryIsADebit() {
        when(repository.findLatestLossEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(
                LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 2, ATTEMPT, null, USER)));
        assertTrue(service.hasLostLife(ACCOUNT, ATTEMPT));

        when(repository.findLatestLossEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(
                LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, 0, 0, ATTEMPT, USER, 1)));
        assertTrue(service.hasLostLife(ACCOUNT, ATTEMPT));

        when(repository.findLatestLossEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.of(
                LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, 1, 3, ATTEMPT, USER, 1)));
        assertFalse(service.hasLostLife(ACCOUNT, ATTEMPT));

        when(repository.findLatestLossEntry(ACCOUNT, ATTEMPT)).thenReturn(Optional.empty());
        assertFalse(service.hasLostLife(ACCOUNT, ATTEMPT));
    }
}
