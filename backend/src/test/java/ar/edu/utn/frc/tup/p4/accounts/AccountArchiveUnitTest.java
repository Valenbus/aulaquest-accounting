package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationResources;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveUnitImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** One-account archiving uses the same person-1 release coordinator as individual deletion. */
class AccountArchiveUnitTest {
    private AccountAccessService accounts;
    private AccountDeactivationResources resources;
    private AccountArchiveUnitImpl unit;
    private AccountLifecycleAudit audit;
    private AccountLifecycleMetrics metrics;
    private StudentAccount account;
    private UUID accountId;
    private Instant archivedAt;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountAccessService.class);
        resources = mock(AccountDeactivationResources.class);
        audit = mock(AccountLifecycleAudit.class);
        metrics = mock(AccountLifecycleMetrics.class);
        unit = new AccountArchiveUnitImpl(accounts, resources, audit, metrics);
        account = mock(StudentAccount.class);
        accountId = UUID.randomUUID();
        archivedAt = Instant.parse("2026-12-20T20:00:00Z");
        when(accounts.lockById(accountId)).thenReturn(account);
    }

    @Test
    void activeAccountReleasesResourcesBeforePermanentDeactivation() {
        when(account.isActive()).thenReturn(true);
        unit.archive(accountId, archivedAt);
        org.mockito.InOrder order = inOrder(accounts, resources, account);
        order.verify(accounts).lockById(accountId);
        order.verify(resources).release(account, AccountDeactivationContext.archived());
        order.verify(account).deactivate(AccountDeletionReason.COURSE_ARCHIVED, archivedAt);
        order.verify(accounts).saveLocked(account);
    }

    @Test
    void previouslyUnenrolledAccountBecomesArchivedWithoutRepeatingReleases() {
        when(account.getDeletionReason()).thenReturn(AccountDeletionReason.STUDENT_UNENROLLED);
        unit.archive(accountId, archivedAt);
        verify(account).deactivate(AccountDeletionReason.COURSE_ARCHIVED, archivedAt);
        verify(accounts).saveLocked(account);
        verifyNoInteractions(resources);
    }

    @Test
    void alreadyArchivedAccountHasNoAdditionalEffect() {
        when(account.getDeletionReason()).thenReturn(AccountDeletionReason.COURSE_ARCHIVED);
        unit.archive(accountId, archivedAt);
        verify(accounts, never()).saveLocked(account);
        verifyNoInteractions(resources);
    }

    @Test
    void failedReleaseStopsThisAccount() {
        when(account.isActive()).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("release failed")).when(resources).release(account, AccountDeactivationContext.archived());
        assertThrows(IllegalStateException.class, () -> unit.archive(accountId, archivedAt));
        verify(account, never()).deactivate(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
        verify(accounts, never()).saveLocked(account);
    }

    @Test
    void invalidInactiveStateDoesNotCommit() {
        assertThrows(IllegalStateException.class, () -> unit.archive(accountId, archivedAt));
        verifyNoInteractions(resources);
        verify(accounts, never()).saveLocked(account);
    }

    @Test
    void archivedAccountIsAuditedWithItsPreviousStateAndCounted() {
        when(account.isActive()).thenReturn(true);
        unit.archive(accountId, archivedAt);
        verify(audit).archived(account, true);
        verify(metrics).processed(AccountLifecycleMetrics.Action.ARCHIVE, AccountLifecycleResult.ARCHIVED);
    }

    @Test
    void previouslyUnenrolledAccountIsAuditedAsInactive() {
        when(account.getDeletionReason()).thenReturn(AccountDeletionReason.STUDENT_UNENROLLED);
        unit.archive(accountId, archivedAt);
        verify(audit).archived(account, false);
    }

    @Test
    void alreadyArchivedAccountIsNeitherAuditedNorCounted() {
        when(account.getDeletionReason()).thenReturn(AccountDeletionReason.COURSE_ARCHIVED);
        unit.archive(accountId, archivedAt);
        verifyNoInteractions(audit, metrics);
    }

    @Test
    void failedArchiveIsNeitherAuditedNorCounted() {
        assertThrows(IllegalStateException.class, () -> unit.archive(accountId, archivedAt));
        verifyNoInteractions(audit, metrics);
    }
}
