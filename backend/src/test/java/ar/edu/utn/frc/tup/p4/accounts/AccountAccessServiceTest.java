package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountAccessServiceImpl;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Collections;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/** Service and handle behavior with mocked persistence; real transaction tests are separate. */
@ExtendWith(MockitoExtension.class)
class AccountAccessServiceTest {
    @Mock
    private StudentAccountRepository repository;
    private AccountAccessServiceImpl service;
    private final AccountKey key = new AccountKey("452", "125");
    private StudentAccountEntity entity;

    @BeforeEach
    void setUp() {
        service = new AccountAccessServiceImpl(repository);
        entity = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, key, "987", "creator");
    }

    @Test
    void readsIncludeInactiveAccountsButCannotMutateOrSaveThem() {
        entity.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
        when(repository.findByKey(key)).thenReturn(Optional.of(entity));
        StudentAccount account = service.findByKey(key);
        assertFalse(account.isActive());
        assertEquals(key, account.getKey());
        assertEquals("987", account.getEnrollmentId());
        assertThrows(AccountInactiveException.class, account::requireActive);
        assertThrows(IllegalStateException.class, () -> account.moveBalance(BigDecimal.ONE));
        assertThrows(IllegalStateException.class, () -> service.saveLocked(account));
    }

    @Test
    void readsByIdReturnStableIdentityWithoutAcquiringALock() {
        when(repository.findById(entity.getId())).thenReturn(Optional.of(entity));
        StudentAccount account = service.findById(entity.getId());
        assertEquals(entity.getId(), account.getAccountId());
        assertDoesNotThrow(account::requireActive);
        verify(repository).findById(entity.getId());
    }

    @Test
    void allMissingLookupsThrowTheSameCanonicalType() {
        UUID id = entity.getId();
        assertThrows(AccountNotFoundException.class, () -> service.findByKey(key));
        assertThrows(AccountNotFoundException.class, () -> service.findById(id));
        assertThrows(AccountNotFoundException.class, () -> service.lockByKey(key));
        assertThrows(AccountNotFoundException.class, () -> service.lockById(id));
    }

    @Test
    void lockedHandleWritesOnlyWhileTheRepositoryConfirmsTheCurrentLock() {
        when(repository.lockByKey(key)).thenReturn(Optional.of(entity));
        when(repository.hasWriteLock(entity)).thenReturn(true);
        StudentAccount account = service.lockByKey(key);
        entityOf(account).setTotalBalance(new BigDecimal("-2.75"));
        entityOf(account).setReservedBalance(new BigDecimal("1.25"));
        entityOf(account).setCurrentLives(4);
        entityOf(account).setReservedLives(1);
        entityOf(account).setTotalLivesLost(3);
        assertEquals(new BigDecimal("-2.75"), account.getTotalBalance());
        assertEquals(new BigDecimal("1.25"), account.getReservedBalance());
        assertEquals(4, account.getCurrentLives());
        assertEquals(1, account.getReservedLives());
        assertEquals(3, account.getTotalLivesLost());
        service.saveLocked(account);
        verify(repository).flushLocked(entity);
        when(repository.hasWriteLock(entity)).thenReturn(false);
        assertThrows(IllegalStateException.class, () -> account.countLifeLost());
        assertThrows(IllegalStateException.class, () -> service.saveLocked(account));
    }

    @Test
    void severalLockedHandlesAreSavedWithOneFlushAndAForeignOneSavesNothing() {
        when(repository.lockById(entity.getId())).thenReturn(Optional.of(entity));
        when(repository.hasWriteLock(entity)).thenReturn(true);
        StudentAccount account = service.lockById(entity.getId());

        service.saveAllLocked(List.of(account, account));
        verify(repository).flushAllLocked(List.of(entity, entity));

        assertThrows(IllegalStateException.class,
                () -> service.saveAllLocked(List.of(account, mock(StudentAccount.class))));
        verify(repository, never()).flushLocked(any());
        verify(repository).flushAllLocked(any());
    }

    @Test
    void theDomainOperationsWriteOnlyThroughALockedHandle() {
        when(repository.findByKey(key)).thenReturn(Optional.of(entity));
        StudentAccount read = service.findByKey(key);
        assertThrows(IllegalStateException.class, () -> read.moveBalance(BigDecimal.ONE));
        assertThrows(IllegalStateException.class, () -> read.reserveBalance(BigDecimal.ONE));
        assertThrows(IllegalStateException.class, () -> read.creditLives(1, 3));
        assertThrows(IllegalStateException.class, read::reserveLife);
        assertFalse(read.wouldUncoverReservedBalance(BigDecimal.ZERO));
        assertFalse(read.wouldUncoverReservedLives(0));

        when(repository.lockByKey(key)).thenReturn(Optional.of(entity));
        when(repository.hasWriteLock(entity)).thenReturn(true);
        StudentAccount account = service.lockByKey(key);
        assertEquals(new BigDecimal("5.00"), account.moveBalance(new BigDecimal("5")));
        account.reserveBalance(new BigDecimal("2"));
        assertEquals(new BigDecimal("3.00"), account.chargeReservedBalance(new BigDecimal("2")));
        assertEquals(2, account.creditLives(2, 3));
        account.reserveLife();
        account.chargeReservedLife();
        account.restoreLifeLost();
        assertEquals(new BigDecimal("3.00"), entity.getTotalBalance());
        assertEquals(new BigDecimal("0.00"), entity.getReservedBalance());
        assertEquals(1, entity.getCurrentLives());
        assertEquals(0, entity.getTotalLivesLost());
    }

    @Test
    void lockingByIdDoesNotRequireAnActiveAccount() {
        entity.deactivate(AccountDeletionReason.COURSE_ARCHIVED, Instant.now());
        when(repository.lockById(entity.getId())).thenReturn(Optional.of(entity));
        StudentAccount account = service.lockById(entity.getId());
        assertFalse(account.isActive());
        assertThrows(AccountInactiveException.class, account::requireActive);
    }

    @Test
    void foreignOrFabricatedHandlesAreRejected() {
        when(repository.lockById(entity.getId())).thenReturn(Optional.of(entity));
        StudentAccount account = service.lockById(entity.getId());
        AccountAccessServiceImpl anotherService = new AccountAccessServiceImpl(mock(StudentAccountRepository.class));
        assertThrows(IllegalStateException.class, () -> anotherService.saveLocked(account));
        assertThrows(IllegalStateException.class, () -> service.saveLocked(mock(StudentAccount.class)));
        assertThrows(IllegalStateException.class, () -> service.saveLocked(null));
    }

    @Test
    void cohortBatchesPassAnExclusiveCursorAndBoundTheSize() {
        UUID cursor = UUID.randomUUID();
        when(repository.findAccountIds("125", cursor, 20)).thenReturn(List.of(entity.getId()));
        assertEquals(List.of(entity.getId()), service.findAccountIdsByCohort("125", cursor, 20));
        assertThrows(IllegalArgumentException.class, () -> service.findAccountIdsByCohort("125", null, 0));
        assertThrows(IllegalArgumentException.class, () -> service.findAccountIdsByCohort("125", null, 501));
        assertThrows(IllegalArgumentException.class, () -> service.findAccountIdsByCohort(" ", null, 20));
        assertThrows(IllegalArgumentException.class, () -> service.findAccountIdsByCohort(null, null, 20));
    }

    @Test
    void globalBatchesPassAnExclusiveCursorAndBoundTheSize() {
        UUID cursor = UUID.randomUUID();
        when(repository.findAllAccountIds(cursor, 20)).thenReturn(List.of(entity.getId()));
        assertEquals(List.of(entity.getId()), service.findAccountIds(cursor, 20));
        assertThrows(IllegalArgumentException.class, () -> service.findAccountIds(null, 0));
        assertThrows(IllegalArgumentException.class, () -> service.findAccountIds(null, 501));
    }

    @Test
    void reconciliationSnapshotsReadOneBatchAndBoundTheSize() {
        List<UUID> batch = List.of(entity.getId());
        AccountReconciliationSnapshot snapshot = new AccountReconciliationSnapshot(entity.getId(), "452", "125",
                BigDecimal.TEN, 3, 0);
        when(repository.findReconciliationSnapshots(batch)).thenReturn(List.of(snapshot));
        assertEquals(List.of(snapshot), service.findReconciliationSnapshots(batch));
        assertEquals(new AccountKey("452", "125"), snapshot.key());
        assertThrows(IllegalArgumentException.class, () -> service.findReconciliationSnapshots(null));
        assertThrows(IllegalArgumentException.class, () -> service.findReconciliationSnapshots(List.of()));
        assertThrows(IllegalArgumentException.class,
                () -> service.findReconciliationSnapshots(Collections.nCopies(501, entity.getId())));
    }

    @Test
    void nullLookupIdentitiesAreRejected() {
        assertThrows(NullPointerException.class, () -> service.findByKey(null));
        assertThrows(NullPointerException.class, () -> service.findById(null));
        assertThrows(NullPointerException.class, () -> service.lockByKey(null));
        assertThrows(NullPointerException.class, () -> service.lockById(null));
    }
}
