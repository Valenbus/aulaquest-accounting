package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.lives.RecoveryCreditResult;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.AccountDouble;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LifeCreditServiceImplTest {

    private static final String EVENT_ID = "evt-recovery-1";
    private static final String CHALLENGE_ID = "chl-999";
    private static final String COHORT_ID = "6b1f0f0e-3c55-4b55-9a39-5d7e1f6f2a10";

    private final AccountAccessService accountAccessService = mock(AccountAccessService.class);
    private final LifeParametersProvider lifeParametersProvider = mock(LifeParametersProvider.class);
    private final LivesLedgerWriteService livesLedgerWriteService = mock(LivesLedgerWriteService.class);

    private final LifeCreditServiceImpl service = new LifeCreditServiceImpl(accountAccessService,
            lifeParametersProvider, livesLedgerWriteService);

    @Test
    void appliesOneLifeAndReturnsTheRecoveryCreditEntryWhenCurrentLivesIsZero() {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = account(accountId, 0, 3);
        LivesLedgerEntryEntity entry = mock(LivesLedgerEntryEntity.class);
        when(livesLedgerWriteService.recordCreditEntry(accountId, 1, 1, LifeMovementType.CHALLENGE_RECOVERY_CREDIT,
                CHALLENGE_ID, SystemActor.SYSTEM_USER_ID)).thenReturn(entry);

        List<String> lines;
        RecoveryCreditResult returned;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            returned = service.applyRecoveryCredit(EVENT_ID, accountId, CHALLENGE_ID);
            lines = audit.lines("LIFE_RECOVERY_CREDITED");
        }

        verify(account).requireActive();
        assertEquals(1, account.getCurrentLives());
        verify(accountAccessService).saveLocked(account);
        verify(livesLedgerWriteService).recordCreditEntry(accountId, 1, 1,
                LifeMovementType.CHALLENGE_RECOVERY_CREDIT, CHALLENGE_ID, SystemActor.SYSTEM_USER_ID);
        assertTrue(returned.credited());
        assertSame(entry, returned.entry().orElseThrow(), "the orchestrator audits with this entry");
        assertEquals(0, returned.currentLives(), "the lives read under the lock, before crediting");
        assertEquals(3, returned.maxLives());
        assertTrue(lines.isEmpty(), "the audit line belongs to the orchestrator, which knows the producer");
    }

    @Test
    void appliesOneLifeBetweenZeroAndTheMaximum() {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = account(accountId, 1, 3);
        LivesLedgerEntryEntity entry = mock(LivesLedgerEntryEntity.class);
        when(livesLedgerWriteService.recordCreditEntry(accountId, 1, 2, LifeMovementType.CHALLENGE_RECOVERY_CREDIT,
                CHALLENGE_ID, SystemActor.SYSTEM_USER_ID)).thenReturn(entry);

        RecoveryCreditResult returned = service.applyRecoveryCredit(EVENT_ID, accountId, CHALLENGE_ID);

        assertEquals(2, account.getCurrentLives());
        verify(accountAccessService).saveLocked(account);
        assertTrue(returned.credited());
        assertSame(entry, returned.entry().orElseThrow());
        assertEquals(1, returned.currentLives());
        assertEquals(3, returned.maxLives());
    }

    @Test
    void doesNotCreditAtTheMaximum() {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = account(accountId, 3, 3);

        RecoveryCreditResult returned = service.applyRecoveryCredit(EVENT_ID, accountId, CHALLENGE_ID);

        assertNothingWritten(account, returned, 3, 3);
    }

    @Test
    void doesNotCreditAboveTheMaximumAndKeepsTheLives() {
        UUID accountId = UUID.randomUUID();
        // Backoffice lowered the maximum below what the student already has.
        StudentAccount account = account(accountId, 5, 3);

        RecoveryCreditResult returned = service.applyRecoveryCredit(EVENT_ID, accountId, CHALLENGE_ID);

        assertNothingWritten(account, returned, 5, 3);
    }

    @Test
    void doesNotCreditWhenMaxLivesIsZero() {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = account(accountId, 0, 0);

        RecoveryCreditResult returned = service.applyRecoveryCredit(EVENT_ID, accountId, CHALLENGE_ID);

        assertNothingWritten(account, returned, 0, 0);
    }

    @Test
    void propagatesAccountInactiveExceptionWithoutTouchingLedger() {
        UUID accountId = UUID.randomUUID();
        StudentAccount account = mock(StudentAccount.class);
        doThrow(new AccountInactiveException(accountId)).when(account).requireActive();
        when(accountAccessService.lockById(accountId)).thenReturn(account);

        assertThatThrownBy(() -> service.applyRecoveryCredit(EVENT_ID, accountId, CHALLENGE_ID))
                .isInstanceOf(AccountInactiveException.class);

        verify(account, never()).creditLives(anyInt(), anyInt());
        verify(livesLedgerWriteService, never()).recordCreditEntry(any(), anyInt(), anyInt(), any(), any(), any());
    }

    private StudentAccount account(UUID accountId, int currentLives, int maxLives) {
        StudentAccount account = spy(AccountDouble.withLives(accountId,
                new AccountKey(UUID.randomUUID().toString(), COHORT_ID), currentLives, 0, 0));
        when(accountAccessService.lockById(accountId)).thenReturn(account);
        when(lifeParametersProvider.prefetched(COHORT_ID)).thenReturn(new LifeParameters(1, maxLives, maxLives));
        return account;
    }

    private void assertNothingWritten(StudentAccount account, RecoveryCreditResult returned, int lives, int max) {
        assertFalse(returned.credited());
        assertTrue(returned.entry().isEmpty());
        assertEquals(lives, returned.currentLives());
        assertEquals(max, returned.maxLives());
        verify(account).requireActive();
        assertEquals(lives, account.getCurrentLives());
        verify(accountAccessService, never()).saveLocked(any());
        verify(livesLedgerWriteService, never()).recordCreditEntry(any(), anyInt(), anyInt(), any(), any(), any());
    }
}
