package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyReversedException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LifeReversalServiceImpl;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import ar.edu.utn.frc.tup.p4.support.AccountDouble;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The life of a reversed attempt: a lost life comes back only up to the PAR-12 maximum (the entry
 * may be zero), totalLivesLost forgets the loss anyway, and a recovered life is taken back whole
 * unless a pending hold needs it.
 */
class LifeReversalServiceImplTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ACTOR = UUID.fromString("5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11");
    private static final String USER = "00000000-0000-0000-0000-000000000000";

    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LifeParametersProvider parameters = mock(LifeParametersProvider.class);
    private final LivesLedgerRepository repository = mock(LivesLedgerRepository.class);
    private final LivesLedgerWriteService writer = mock(LivesLedgerWriteService.class);
    private StudentAccount account;
    private int initialLives;
    private int initialLost;
    private final LifeReversalServiceImpl service =
            new LifeReversalServiceImpl(accounts, parameters, repository, writer, new AuditLogger());

    private LivesLedgerEntryEntity loss() {
        return LivesLedgerEntryEntity.challengeDeduct(ACCOUNT, 2, "att-1", null, USER);
    }

    private LivesLedgerEntryEntity recovery() {
        return LivesLedgerEntryEntity.recoveryCredit(ACCOUNT, 1, "att-1", USER);
    }

    private void theAccount(int current, int reserved, int lost, int maxLives) {
        account = spy(AccountDouble.withLives(ACCOUNT, new AccountKey("stu-1", "crs-1"), current, reserved,
                lost));
        initialLives = current;
        initialLost = lost;
        when(accounts.lockById(ACCOUNT)).thenReturn(account);
        when(parameters.prefetched("crs-1")).thenReturn(new LifeParameters(1, Math.min(3, maxLives), maxLives));
        when(repository.findReversalOfForUpdate(any())).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("Una pérdida vuelve como una vida cuando hay lugar hasta el máximo, y totalLivesLost baja 1")
    void aLostLifeComesBackWhileThereIsRoom() {
        theAccount(2, 0, 1, 3);
        LivesLedgerEntryEntity original = loss();

        service.reverseAttemptEntry(ACCOUNT, original, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(3, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(accounts).saveLocked(account);
        verify(writer).recordReversal(original, 1, 3, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");
    }

    @Test
    @DisplayName("En el máximo el asiento vale 0, nunca pasa de él, y totalLivesLost baja 1 igual")
    void atTheMaximumTheEntryIsZeroAndTheLossIsForgottenAnyway() {
        theAccount(3, 0, 1, 3);
        LivesLedgerEntryEntity original = loss();

        service.reverseAttemptEntry(ACCOUNT, original, ACTOR, ActorRole.ADMIN, "Apelación");

        assertEquals(3, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(writer).recordReversal(original, 0, 3, ACTOR, ActorRole.ADMIN, "Apelación");
    }

    @Test
    @DisplayName("Una cuenta por encima del máximo (porque bajó) no pierde vidas: el asiento vale 0")
    void anAccountAboveALoweredMaximumKeepsItsLives() {
        theAccount(4, 0, 2, 2);
        LivesLedgerEntryEntity original = loss();

        service.reverseAttemptEntry(ACCOUNT, original, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(4, account.getCurrentLives());
        assertEquals(1, account.getTotalLivesLost());
        verify(writer).recordReversal(original, 0, 4, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");
    }

    @Test
    @DisplayName("Una recuperación se quita entera y no toca totalLivesLost ni el máximo")
    void aRecoveredLifeIsTakenBackWholeWithoutAskingForTheMaximum() {
        theAccount(2, 1, 1, 3);
        LivesLedgerEntryEntity original = recovery();

        service.reverseAttemptEntry(ACCOUNT, original, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(1, account.getCurrentLives());
        assertEquals(initialLost, account.getTotalLivesLost());
        verify(writer).recordReversal(original, -1, 1, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");
        verifyNoInteractions(parameters);
    }

    @Test
    @DisplayName("No se quita la vida de una recuperación si un hold pendiente la necesita")
    void aRecoveredLifeANeededByAPendingHoldIsNotTakenBack() {
        theAccount(1, 1, 0, 3);

        assertThrows(LivesReversalBlockedByPendingHoldsException.class, () -> service.reverseAttemptEntry(ACCOUNT,
                recovery(), ACTOR, ActorRole.PROFESSOR, "Intento invalidado"));

        assertEquals(initialLives, account.getCurrentLives());
        verify(accounts, never()).saveLocked(any());
        verify(writer, never()).recordReversal(any(), anyInt(), anyInt(), any(), any(), anyString());
    }

    @Test
    @DisplayName("Tampoco si la cuenta se quedaría con vidas negativas, aunque no haya holds")
    void theLivesNeverGoBelowZero() {
        theAccount(0, 0, 0, 3);

        assertThrows(LivesReversalBlockedByPendingHoldsException.class, () -> service.reverseAttemptEntry(ACCOUNT,
                recovery(), ACTOR, ActorRole.PROFESSOR, "Intento invalidado"));
        verify(writer, never()).recordReversal(any(), anyInt(), anyInt(), any(), any(), anyString());
    }

    @Test
    @DisplayName("Un asiento ya revertido no se revierte otra vez")
    void anEntryThatWasAlreadyReversedIsRefused() {
        theAccount(2, 0, 1, 3);
        when(repository.findReversalOfForUpdate(any())).thenReturn(Optional.of(mock(LivesLedgerEntryEntity.class)));

        assertThrows(AttemptAlreadyReversedException.class, () -> service.reverseAttemptEntry(ACCOUNT, loss(),
                ACTOR, ActorRole.PROFESSOR, "Intento invalidado"));
        verify(writer, never()).recordReversal(any(), anyInt(), anyInt(), any(), any(), anyString());
    }

    @Test
    @DisplayName("Deja una línea de auditoría con el actor y su rol, sin el motivo")
    void leavesAnAuditLineWithTheActorButWithoutTheReason() {
        theAccount(2, 0, 1, 3);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            service.reverseAttemptEntry(ACCOUNT, loss(), ACTOR, ActorRole.PROFESSOR, "Texto libre con datos");

            String line = audit.lines("LIFE_REVERSAL").get(0);
            Map<String, String> fields = AuditLogCapture.fields(line);
            assertEquals("USER", fields.get("actorType"));
            assertEquals(ACTOR.toString(), fields.get("actor"));
            assertEquals("PROFESSOR", fields.get("role"));
            assertEquals(ACCOUNT.toString(), fields.get("accountId"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals(false, line.contains("Texto libre"), "the reason is stored in the ledger only");
        }
    }

    @Test
    @DisplayName("Busca el asiento que dejó el intento en el ledger de vidas")
    void findsTheEntryOfTheAttempt() {
        LivesLedgerEntryEntity original = loss();
        when(repository.findAttemptEntry(ACCOUNT, "att-1")).thenReturn(Optional.of(original));

        assertEquals(Optional.of(original), service.findAttemptEntry(ACCOUNT, "att-1"));
        verify(repository, never()).findAttemptEntry(eq(ACCOUNT), eq("other"));
    }

    @Test
    @DisplayName("Si totalLivesLost ya está en 0 mientras el ledger tiene la pérdida, es un fallo técnico nuestro")
    void aBrokenCounterOfLostLivesIsATechnicalFailure() {
        theAccount(2, 0, 0, 3);

        assertThrows(IllegalStateException.class, () -> service.reverseAttemptEntry(ACCOUNT, loss(), ACTOR,
                ActorRole.PROFESSOR, "Intento invalidado"));

        assertEquals(initialLives, account.getCurrentLives());
        verify(accounts, never()).saveLocked(any());
        verify(writer, never()).recordReversal(any(), anyInt(), anyInt(), any(), any(), anyString());
    }

    @Test
    @DisplayName("La pérdida vigente de un intento rectificado se revierte con el último asiento de pérdida")
    void theLossInForceOfARectifiedAttemptIsReversedThroughItsLatestEntry() {
        theAccount(2, 0, 1, 3);
        LivesLedgerEntryEntity latest = LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, -1, 2, "att-1", USER, 1);
        when(repository.findLatestLossEntry(ACCOUNT, "att-1")).thenReturn(Optional.of(latest));

        boolean reversed = service.reverseAttemptLife(ACCOUNT, "att-1", new AttemptState(true, false, false),
                ACTOR, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(true, reversed);
        assertEquals(3, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(writer).recordReversal(latest, 1, 3, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");
    }

    @Test
    @DisplayName("Una pérdida que el ajuste dejó en 0 (sin vidas) se revierte con un asiento de 0 y se olvida igual")
    void aLossThatTheAdjustmentLeftAtZeroIsForgottenWithAnEntryOfZero() {
        theAccount(2, 0, 1, 3);
        LivesLedgerEntryEntity latest = LivesLedgerEntryEntity.lossAdjustmentDebit(ACCOUNT, 0, 0, "att-1", USER, 1);
        when(repository.findLatestLossEntry(ACCOUNT, "att-1")).thenReturn(Optional.of(latest));

        service.reverseAttemptLife(ACCOUNT, "att-1", new AttemptState(true, false, false), ACTOR,
                ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(2, account.getCurrentLives());
        assertEquals(0, account.getTotalLivesLost());
        verify(writer).recordReversal(latest, 0, 2, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");
    }

    @Test
    @DisplayName("Con la pérdida marcada pero sin un débito en el ledger es un fallo técnico, no se escribe nada")
    void aLossWithoutADebitInTheLedgerIsATechnicalFailure() {
        theAccount(2, 0, 1, 3);
        when(repository.findLatestLossEntry(ACCOUNT, "att-1")).thenReturn(Optional.of(
                LivesLedgerEntryEntity.lossAdjustmentCredit(ACCOUNT, 1, 3, "att-1", USER, 1)));

        assertThrows(IllegalStateException.class, () -> service.reverseAttemptLife(ACCOUNT, "att-1",
                new AttemptState(true, false, false), ACTOR, ActorRole.PROFESSOR, "Intento invalidado"));
        verify(writer, never()).recordReversal(any(), anyInt(), anyInt(), any(), any(), anyString());
    }

    @Test
    @DisplayName("Una recuperación con crédito de +1 se revierte contra ese crédito")
    void aRecoveryWithACreditOfOneIsReversedAgainstIt() {
        theAccount(2, 0, 0, 3);
        LivesLedgerEntryEntity credit = recovery();
        when(repository.findLatestRecoveryEntry(ACCOUNT, "att-1")).thenReturn(Optional.of(credit));

        boolean reversed = service.reverseAttemptLife(ACCOUNT, "att-1", new AttemptState(false, false, true),
                ACTOR, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(true, reversed);
        verify(writer).recordReversal(credit, -1, 1, ACTOR, ActorRole.PROFESSOR, "Intento invalidado");
        verify(writer, never()).recordReversalWithoutOriginal(any(), anyInt(), anyString(), any(), any(),
                anyString());
    }

    @Test
    @DisplayName("Una recuperación que no dejó asiento (estaba en el máximo) quita una vida sin original")
    void aRecoveryThatLeftNoEntryTakesALifeWithoutAnOriginal() {
        theAccount(3, 0, 0, 3);
        when(repository.findLatestRecoveryEntry(ACCOUNT, "att-1")).thenReturn(Optional.empty());
        when(repository.existsReversalForAttempt(ACCOUNT, "att-1")).thenReturn(false);

        boolean reversed = service.reverseAttemptLife(ACCOUNT, "att-1", new AttemptState(false, false, true),
                ACTOR, ActorRole.PROFESSOR, "Intento invalidado");

        assertEquals(true, reversed);
        assertEquals(2, account.getCurrentLives());
        assertEquals(initialLost, account.getTotalLivesLost());
        verify(accounts).saveLocked(account);
        verify(writer).recordReversalWithoutOriginal(ACCOUNT, 2, "att-1", ACTOR, ActorRole.PROFESSOR,
                "Intento invalidado");
        verify(writer, never()).recordReversal(any(), anyInt(), anyInt(), any(), any(), anyString());
    }

    @Test
    @DisplayName("Un crédito de ajuste de 0 (estaba en el máximo) tampoco sirve de original: va sin original")
    void anAdjustmentCreditOfZeroIsNotAnOriginalEither() {
        theAccount(3, 0, 0, 3);
        when(repository.findLatestRecoveryEntry(ACCOUNT, "att-1")).thenReturn(Optional.of(
                LivesLedgerEntryEntity.recoveryAdjustmentCredit(ACCOUNT, 0, 3, "att-1", USER, 1)));

        service.reverseAttemptLife(ACCOUNT, "att-1", new AttemptState(false, false, true), ACTOR,
                ActorRole.PROFESSOR, "Intento invalidado");

        verify(writer).recordReversalWithoutOriginal(ACCOUNT, 2, "att-1", ACTOR, ActorRole.PROFESSOR,
                "Intento invalidado");
    }

    @Test
    @DisplayName("La vida de una recuperación sin asiento no se quita si un hold pendiente la necesita")
    void theLifeOfARecoveryWithoutEntryIsNotTakenIfAHoldNeedsIt() {
        theAccount(1, 1, 0, 3);
        when(repository.findLatestRecoveryEntry(ACCOUNT, "att-1")).thenReturn(Optional.empty());

        assertThrows(LivesReversalBlockedByPendingHoldsException.class, () -> service.reverseAttemptLife(ACCOUNT,
                "att-1", new AttemptState(false, false, true), ACTOR, ActorRole.PROFESSOR, "Intento invalidado"));

        assertEquals(initialLives, account.getCurrentLives());
        verify(writer, never()).recordReversalWithoutOriginal(any(), anyInt(), anyString(), any(), any(),
                anyString());
    }

    @Test
    @DisplayName("Un intento que ya tiene una reversión de vidas sin original no se revierte otra vez")
    void anAttemptAlreadyReversedWithoutAnOriginalIsNotReversedAgain() {
        theAccount(3, 0, 0, 3);
        when(repository.findLatestRecoveryEntry(ACCOUNT, "att-1")).thenReturn(Optional.empty());
        when(repository.existsReversalForAttempt(ACCOUNT, "att-1")).thenReturn(true);

        assertThrows(AttemptAlreadyReversedException.class, () -> service.reverseAttemptLife(ACCOUNT, "att-1",
                new AttemptState(false, false, true), ACTOR, ActorRole.PROFESSOR, "Intento invalidado"));
        verify(writer, never()).recordReversalWithoutOriginal(any(), anyInt(), anyString(), any(), any(),
                anyString());
    }

    @Test
    @DisplayName("Un intento que no tiene ni vida perdida ni recuperación no mueve vidas")
    void anAttemptWithoutLifeStateMovesNoLives() {
        assertEquals(false, service.reverseAttemptLife(ACCOUNT, "att-1", AttemptState.NONE, ACTOR,
                ActorRole.PROFESSOR, "Intento invalidado"));
        verifyNoInteractions(accounts, writer);
    }

    @Test
    @DisplayName("El intento está revertido si tiene un LIFE_REVERSAL, con o sin original")
    void theAttemptIsReversedWhenItHasAReversalWithOrWithoutOriginal() {
        when(repository.existsReversalForAttempt(ACCOUNT, "att-1")).thenReturn(true);
        assertEquals(true, service.isAttemptReversed(ACCOUNT, "att-1"));

        when(repository.existsReversalForAttempt(ACCOUNT, "att-1")).thenReturn(false);
        assertEquals(false, service.isAttemptReversed(ACCOUNT, "att-1"));
    }
}
