package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortArchivedEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.CohortArchiveIncompleteException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveWorker;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAcceptance;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CohortEnrollmentGuardPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CurrentEnrollmentPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveUnitImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveWorkerImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountLifecycleServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountDeactivationResourcesImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.CohortArchiveControlService;
import ar.edu.utn.frc.tup.p4.repositories.accounts.JpaCohortArchiveJobRepository;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.support.TestOrganizationExtension;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/** Real H2 account/control transactions; other modules are represented only by test doubles. */
@SpringJUnitConfig({AccountPersistenceConfiguration.class, CohortArchivePersistenceTest.ArchiveBeans.class})
@TestPropertySource(properties = "app.accounts.lifecycle-enabled=true")
@ExtendWith(TestOrganizationExtension.class)
class CohortArchivePersistenceTest {
    private final AccountAccessService accounts;
    private final CohortEnrollmentGuardPort guard;
    private final CohortArchiveControl control;
    private final AccountArchiveWorker worker;
    private final AccountLifecycleService lifecycle;
    private final AccountCoinReservationsPort coins;
    private final AccountLifeReservationsPort lives;
    private final AccountInventoryPort inventory;
    private final InitialLivesPort initialLives;
    private final AccountEventClaimPort claims;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    @Autowired
    CohortArchivePersistenceTest(AccountAccessService accountAccess, CohortEnrollmentGuardPort cohortGuard,
                                 CohortArchiveControl archiveControl, AccountArchiveWorker archiveWorker,
                                 AccountLifecycleService accountLifecycle, AccountCoinReservationsPort coinHolds,
                                 AccountLifeReservationsPort lifeHolds, AccountInventoryPort accountInventory,
                                 InitialLivesPort initialCredits, AccountEventClaimPort eventClaims,
                                 PlatformTransactionManager manager, DataSource source) {
        accounts = accountAccess;
        guard = cohortGuard;
        control = archiveControl;
        worker = archiveWorker;
        lifecycle = accountLifecycle;
        coins = coinHolds;
        lives = lifeHolds;
        inventory = accountInventory;
        initialLives = initialCredits;
        claims = eventClaims;
        transaction = new TransactionTemplate(manager);
        jdbc = new JdbcTemplate(source);
    }

    @BeforeEach
    void configureClaims() {
        reset(coins, lives, inventory, initialLives, claims);
        when(claims.claim(any(), any(), any())).thenReturn(true);
    }

    @Test
    void allAccountsIncludingUnenrolledAreArchivedAcrossCursorBatches() {
        String cohort = UUID.randomUUID().toString();
        List<AccountKey> keys = new ArrayList<>();
        for (int index = 0; index < 55; index++) {
            AccountKey key = new AccountKey(UUID.randomUUID().toString(), cohort);
            create(key, index < 5);
            keys.add(key);
        }
        assertEquals(CohortArchiveAcceptance.ACCEPTED, control.accept(archived(cohort)));
        assertThrows(AccountArchivedException.class,
                () -> transaction.executeWithoutResult(status -> guard.requireOpen(cohort)));
        worker.runCohort(cohort);
        for (AccountKey key : keys) {
            StudentAccount account = accounts.findByKey(key);
            assertFalse(account.isActive());
            assertEquals(AccountDeletionReason.COURSE_ARCHIVED, account.getDeletionReason());
            assertEquals(new BigDecimal("12.50"), account.getTotalBalance());
            assertEquals(2, account.getCurrentLives());
            assertEquals(1, account.getTotalLivesLost());
        }
        assertEquals("COMPLETED", status(cohort));
        verify(coins, times(50)).releaseForDeactivation(any(), any());
        verify(lives, times(50)).releaseForDeactivation(any(), any());
        verify(inventory, times(50)).deactivate(any());
        worker.runCohort(cohort);
        verify(coins, times(50)).releaseForDeactivation(any(), any());
    }

    @Test
    void failedAccountLeavesCommittedPredecessorAndRecoveryFinishesPendingWork() {
        String cohort = UUID.randomUUID().toString();
        AccountKey first = new AccountKey(UUID.randomUUID().toString(), cohort);
        AccountKey second = new AccountKey(UUID.randomUUID().toString(), cohort);
        AccountKey third = new AccountKey(UUID.randomUUID().toString(), cohort);
        create(first, false);
        create(second, false);
        create(third, false);
        List<UUID> ordered = accounts.findAccountIdsByCohort(cohort, null, 50);
        assertEquals(3, ordered.size());
        UUID failingId = ordered.get(1);
        doAnswer(invocation -> {
            StudentAccount account = invocation.getArgument(0);
            if (account.getAccountId().equals(failingId)) {
                throw new IllegalStateException("collaborator unavailable");
            }
            return null;
        }).when(lives).releaseForDeactivation(any(), any());
        control.accept(archived(cohort));
        assertThrows(CohortArchiveIncompleteException.class, () -> worker.runCohort(cohort));
        assertEquals("PENDING", status(cohort));
        assertEquals(AccountDeletionReason.COURSE_ARCHIVED,
                accounts.findById(ordered.get(0)).getDeletionReason());
        assertTrue(accounts.findById(failingId).isActive());
        assertEquals(AccountDeletionReason.COURSE_ARCHIVED,
                accounts.findById(ordered.get(2)).getDeletionReason());
        reset(lives);
        // What the recovery does after a restart: run every durable PENDING job again.
        control.pendingWork().forEach(work -> worker.runCohort(work.courseCohortId()));
        assertEquals("COMPLETED", status(cohort));
        assertEquals(AccountDeletionReason.COURSE_ARCHIVED,
                accounts.findById(failingId).getDeletionReason());
    }

    @Test
    void archiveAcceptanceWaitsForInFlightEnrollmentThenArchivesIt() throws Exception {
        String cohort = UUID.randomUUID().toString();
        AccountKey key = new AccountKey(UUID.randomUUID().toString(), cohort);
        CountDownLatch enteredCredit = new CountDownLatch(1);
        CountDownLatch releaseCredit = new CountDownLatch(1);
        doAnswer(invocation -> {
            enteredCredit.countDown();
            if (!releaseCredit.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for test release");
            }
            return null;
        }).when(initialLives).initialize(any(), any(), any());
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> enrollment = threads.submit(() -> TestOrganizations.inTestOrganization(() -> lifecycle.enroll(enrolled(key))));
            assertTrue(enteredCredit.await(10, TimeUnit.SECONDS));
            CourseCohortArchivedEvent request = archived(cohort);
            Future<?> acceptance = threads.submit(() -> TestOrganizations.inTestOrganization(() -> control.accept(request)));
            assertThrows(java.util.concurrent.TimeoutException.class,
                    () -> acceptance.get(200, TimeUnit.MILLISECONDS));
            releaseCredit.countDown();
            enrollment.get(10, TimeUnit.SECONDS);
            CohortArchiveAcceptance result;
            try {
                result = (CohortArchiveAcceptance) acceptance.get(10, TimeUnit.SECONDS);
            } catch (ExecutionException exception) {
                assertTrue(hasUniqueConstraintCause(exception));
                result = control.accept(request);
            }
            assertEquals(CohortArchiveAcceptance.ACCEPTED, result);
            assertThrows(AccountArchivedException.class, () -> lifecycle.enroll(enrolled(key)));
            worker.runCohort(cohort);
            assertFalse(accounts.findByKey(key).isActive());
            assertEquals("COMPLETED", status(cohort));
        } finally {
            releaseCredit.countDown();
            threads.shutdownNow();
            assertTrue(threads.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private UUID create(AccountKey key, boolean inactive) {
        return transaction.execute(status -> {
            guard.requireOpen(key.courseCohortId());
            StudentAccount account = accounts.create(key, UUID.randomUUID().toString(), "courses");
            entityOf(account).setTotalBalance(new BigDecimal("12.50"));
            entityOf(account).setCurrentLives(2);
            entityOf(account).setTotalLivesLost(1);
            if (inactive) {
                account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
            }
            accounts.saveLocked(account);
            return account.getAccountId();
        });
    }

    private String status(String cohort) {
        return jdbc.queryForObject("SELECT status FROM cohort_archive_jobs WHERE course_cohort_id = ?",
                String.class, cohort);
    }

    private boolean hasUniqueConstraintCause(Throwable failure) {
        Throwable cause = failure;
        while (cause != null) {
            if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
                return true;
            }
            cause = cause.getCause();
        }
        return false;
    }

    private CourseCohortArchivedEvent archived(String cohort) {
        return new CourseCohortArchivedEvent(UUID.randomUUID().toString(), "COURSE_COHORT_ARCHIVED", cohort,
                "courses", Instant.parse("2026-12-20T20:00:00Z"));
    }

    private StudentEnrolledEvent enrolled(AccountKey key) {
        return new StudentEnrolledEvent(UUID.randomUUID().toString(), "STUDENT_ENROLLED", key,
                UUID.randomUUID().toString(), "courses", "ROSTER_VALIDATED", Instant.now());
    }

    @Configuration
    @Import({JpaCohortArchiveJobRepository.class, CohortArchiveControlService.class,
            AccountArchiveUnitImpl.class, AccountArchiveWorkerImpl.class, AccountLifecycleServiceImpl.class,
            AccountDeactivationResourcesImpl.class, AccountLifecycleAudit.class, AccountLifecycleMetrics.class, AuditLogger.class})
    static class ArchiveBeans {
        @Bean
        MeterRegistry meterRegistry() { return new SimpleMeterRegistry(); }
        @Bean
        LifeParametersProvider parameters() {
            LifeParametersProvider parameters = org.mockito.Mockito.mock(LifeParametersProvider.class);
            ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters snapshot =
                    new ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters(1, 2, 3);
            org.mockito.Mockito.when(parameters.forCohort(org.mockito.ArgumentMatchers.anyString())).thenReturn(snapshot);
            org.mockito.Mockito.when(parameters.freshForCohort(org.mockito.ArgumentMatchers.anyString()))
                    .thenReturn(snapshot);
            return parameters;
        }
        @Bean
        InitialLivesPort initialLives() { return org.mockito.Mockito.mock(InitialLivesPort.class); }
        @Bean
        AccountCoinReservationsPort coins() { return org.mockito.Mockito.mock(AccountCoinReservationsPort.class); }
        @Bean
        AccountLifeReservationsPort lives() { return org.mockito.Mockito.mock(AccountLifeReservationsPort.class); }
        @Bean
        AccountInventoryPort inventory() { return org.mockito.Mockito.mock(AccountInventoryPort.class); }
        @Bean
        AccountEventClaimPort claims() { return org.mockito.Mockito.mock(AccountEventClaimPort.class); }
        @Bean
        CurrentEnrollmentPort currentEnrollment() { return org.mockito.Mockito.mock(CurrentEnrollmentPort.class); }
    }
}
