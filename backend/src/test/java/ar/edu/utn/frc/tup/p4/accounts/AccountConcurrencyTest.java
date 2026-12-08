package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/** Tests actual separate threads, transactions and row locks in the configured H2 engine. */
@SpringJUnitConfig(AccountPersistenceConfiguration.class)
class AccountConcurrencyTest {
    private final StudentAccountRepository repository;
    private final AccountAccessService access;
    private final TransactionTemplate transaction;

    @Autowired
    AccountConcurrencyTest(StudentAccountRepository accountRepository, AccountAccessService accountAccess,
                           PlatformTransactionManager manager) {
        repository = accountRepository;
        access = accountAccess;
        transaction = new TransactionTemplate(manager);
    }

    @Test
    void sameAccountWaitsForTheFirstCommitAndReadsTheUpdatedBalance() throws Exception {
        UUID id = insert("shared-student", UUID.randomUUID().toString());
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch attempting = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> holdAndIncrement(id, locked, release));
            assertTrue(locked.await(3, TimeUnit.SECONDS));
            Future<?> second = executor.submit(() -> transaction.executeWithoutResult(status -> {
                attempting.countDown();
                StudentAccount account = access.lockById(id);
                entityOf(account).setTotalBalance(account.getTotalBalance().add(BigDecimal.ONE));
                access.saveLocked(account);
            }));
            assertTrue(attempting.await(3, TimeUnit.SECONDS));
            assertThrows(TimeoutException.class, () -> second.get(200, TimeUnit.MILLISECONDS));
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
            second.get(5, TimeUnit.SECONDS);
            assertEquals(new BigDecimal("2.00"), access.findById(id).getTotalBalance());
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void sameStudentInAnotherCohortCanCommitWhileFirstAccountRemainsLocked() throws Exception {
        String student = UUID.randomUUID().toString();
        UUID firstId = insert(student, UUID.randomUUID().toString());
        UUID secondId = insert(student, UUID.randomUUID().toString());
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> first = executor.submit(() -> holdAndIncrement(firstId, locked, release));
            assertTrue(locked.await(3, TimeUnit.SECONDS));
            Future<?> second = executor.submit(() -> transaction.executeWithoutResult(status -> {
                StudentAccount account = access.lockById(secondId);
                entityOf(account).setCurrentLives(2);
                access.saveLocked(account);
            }));
            second.get(3, TimeUnit.SECONDS);
            assertEquals(1L, release.getCount());
            assertEquals(2, access.findById(secondId).getCurrentLives());
            release.countDown();
            first.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private UUID insert(String student, String cohort) {
        StudentAccountEntity entity = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, new AccountKey(student, cohort),
                UUID.randomUUID().toString(), "test-actor");
        transaction.executeWithoutResult(status -> repository.insert(entity));
        return entity.getId();
    }

    private void holdAndIncrement(UUID id, CountDownLatch locked, CountDownLatch release) {
        transaction.executeWithoutResult(status -> {
            StudentAccount account = access.lockById(id);
            entityOf(account).setTotalBalance(account.getTotalBalance().add(BigDecimal.ONE));
            locked.countDown();
            try {
                if (!release.await(8, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting for test release");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while holding test lock", exception);
            }
            access.saveLocked(account);
        });
    }
}
