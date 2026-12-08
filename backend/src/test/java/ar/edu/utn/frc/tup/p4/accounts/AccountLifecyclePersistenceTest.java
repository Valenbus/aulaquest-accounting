package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CohortEnrollmentGuardPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CurrentEnrollmentPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountLifecycleServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountDeactivationResourcesImpl;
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

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/** Real account transactions with explicit collaborator doubles; no other module tables. */
@SpringJUnitConfig({AccountPersistenceConfiguration.class, AccountLifecyclePersistenceTest.Collaborators.class})
@TestPropertySource(properties = "app.accounts.lifecycle-enabled=true")
@ExtendWith(TestOrganizationExtension.class)
class AccountLifecyclePersistenceTest {
    private final AccountLifecycleService lifecycle;
    private final AccountAccessService accounts;
    private final LifeParametersProvider parameters;
    private final InitialLivesPort initialLives;
    private final AccountCoinReservationsPort coins;
    private final AccountLifeReservationsPort lives;
    private final AccountInventoryPort inventory;
    private final AccountEventClaimPort claims;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    @Autowired
    AccountLifecyclePersistenceTest(AccountLifecycleService accountLifecycle, AccountAccessService accountAccess,
                                    LifeParametersProvider lifeParameters, InitialLivesPort initialLifeCredits,
                                    AccountCoinReservationsPort coinHolds, AccountLifeReservationsPort lifeHolds,
                                    AccountInventoryPort accountInventory, AccountEventClaimPort eventClaims,
                                    PlatformTransactionManager manager, DataSource source) {
        lifecycle = accountLifecycle;
        accounts = accountAccess;
        parameters = lifeParameters;
        initialLives = initialLifeCredits;
        coins = coinHolds;
        lives = lifeHolds;
        inventory = accountInventory;
        claims = eventClaims;
        transaction = new TransactionTemplate(manager);
        jdbc = new JdbcTemplate(source);
    }

    @BeforeEach
    void configureCollaborators() {
        reset(parameters, initialLives, coins, lives, inventory, claims);
        when(claims.claim(any(), any(), any())).thenReturn(true);
        when(parameters.freshForCohort(anyString())).thenReturn(new LifeParameters(1, 3, 4));
        doAnswer(invocation -> {
            StudentAccount account = invocation.getArgument(0);
            LifeParameters snapshot = invocation.getArgument(1);
            entityOf(account).setCurrentLives(snapshot.initialLives());
            return null;
        }).when(initialLives).initialize(any(), any(), any());
    }

    @Test
    void creationAndReactivationPreserveAccountIdentityAndHistoricalValues() {
        AccountKey key = key();
        assertEquals(AccountLifecycleResult.CREATED, lifecycle.enroll(enrolled(key, "first")));
        UUID accountId = accounts.findByKey(key).getAccountId();
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockByKey(key);
            entityOf(locked).setTotalBalance(new BigDecimal("12.50"));
            entityOf(locked).setTotalLivesLost(2);
            accounts.saveLocked(locked);
        });
        assertEquals(AccountLifecycleResult.DEACTIVATED, lifecycle.unenroll(unenrolled(key, "first")));
        assertEquals(AccountLifecycleResult.REACTIVATED, lifecycle.enroll(enrolled(key, "second")));
        StudentAccount restored = accounts.findByKey(key);
        assertEquals(accountId, restored.getAccountId());
        assertEquals(enrollmentId(key, "second"), restored.getEnrollmentId());
        assertTrue(restored.isActive());
        assertEquals(null, restored.getDeletionReason());
        assertEquals(null, restored.getDeletedDatetime());
        assertEquals(new BigDecimal("12.50"), restored.getTotalBalance());
        assertEquals(3, restored.getCurrentLives());
        assertEquals(2, restored.getTotalLivesLost());
        verify(initialLives).initialize(any(), any(), any());
        verify(inventory).reactivate(any());
    }

    @Test
    void failedInitialCreditRollsBackInsertedAccount() {
        AccountKey key = key();
        doThrow(new IllegalStateException("ledger failure")).when(initialLives).initialize(any(), any(), any());
        assertThrows(IllegalStateException.class, () -> lifecycle.enroll(enrolled(key, "first")));
        assertThrows(AccountNotFoundException.class, () -> accounts.findByKey(key));
    }

    @Test
    void failedInventoryReactivationRollsBackEnrollmentChange() {
        AccountKey key = key();
        lifecycle.enroll(enrolled(key, "first"));
        lifecycle.unenroll(unenrolled(key, "first"));
        doThrow(new IllegalStateException("inventory failure")).when(inventory).reactivate(any());
        assertThrows(IllegalStateException.class, () -> lifecycle.enroll(enrolled(key, "second")));
        StudentAccount unchanged = accounts.findByKey(key);
        assertFalse(unchanged.isActive());
        assertEquals(enrollmentId(key, "first"), unchanged.getEnrollmentId());
        assertEquals(AccountDeletionReason.STUDENT_UNENROLLED, unchanged.getDeletionReason());
    }

    @Test
    void failedLifeReleaseRollsBackEarlierCoinReleaseAndDeactivation() {
        AccountKey key = key();
        lifecycle.enroll(enrolled(key, "first"));
        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockByKey(key);
            entityOf(locked).setReservedBalance(new BigDecimal("2.00"));
            entityOf(locked).setReservedLives(1);
            accounts.saveLocked(locked);
        });
        doAnswer(invocation -> {
            StudentAccount account = invocation.getArgument(0);
            entityOf(account).setReservedBalance(BigDecimal.ZERO);
            return null;
        }).when(coins).releaseForDeactivation(any(), any());
        doThrow(new IllegalStateException("life hold failure")).when(lives).releaseForDeactivation(any(), any());
        assertThrows(IllegalStateException.class, () -> lifecycle.unenroll(unenrolled(key, "first")));
        StudentAccount unchanged = accounts.findByKey(key);
        assertTrue(unchanged.isActive());
        assertEquals(new BigDecimal("2.00"), unchanged.getReservedBalance());
        assertEquals(1, unchanged.getReservedLives());
    }

    @Test
    void concurrentEnrollmentsLeaveOneAccountAndOneInitialCredit() throws Exception {
        AccountKey key = key();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService workers = Executors.newFixedThreadPool(2);
        try {
            Future<AccountLifecycleResult> first = workers.submit(() -> {
                start.await();
                return TestOrganizations.inTestOrganization(() -> lifecycle.enroll(enrolled(key, "first")));
            });
            Future<AccountLifecycleResult> second = workers.submit(() -> {
                start.await();
                return TestOrganizations.inTestOrganization(() -> lifecycle.enroll(enrolled(key, "first")));
            });
            start.countDown();
            assertCreationOrUniqueConflict(first);
            assertCreationOrUniqueConflict(second);
            assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM student_accounts "
                    + "WHERE student_id = ? AND course_cohort_id = ?", Integer.class,
                    key.studentId(), key.courseCohortId()));
            verify(initialLives).initialize(any(), any(), any());
        } finally {
            workers.shutdownNow();
            assertTrue(workers.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private void assertCreationOrUniqueConflict(Future<AccountLifecycleResult> future) throws Exception {
        try {
            AccountLifecycleResult result = future.get(10, TimeUnit.SECONDS);
            assertTrue(result == AccountLifecycleResult.CREATED || result == AccountLifecycleResult.ALREADY_ACTIVE);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            while (cause != null) {
                if (cause instanceof java.sql.SQLException sql && "23505".equals(sql.getSQLState())) {
                    return;
                }
                cause = cause.getCause();
            }
            throw exception;
        }
    }

    private AccountKey key() {
        return new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    private StudentEnrolledEvent enrolled(AccountKey key, String enrollment) {
        return new StudentEnrolledEvent(UUID.randomUUID().toString(), "STUDENT_ENROLLED", key,
                enrollmentId(key, enrollment),
                "courses", "ROSTER_VALIDATED", Instant.parse("2026-09-13T23:35:00Z"));
    }

    private StudentUnenrolledEvent unenrolled(AccountKey key, String enrollment) {
        return new StudentUnenrolledEvent(UUID.randomUUID().toString(), "STUDENT_UNENROLLED", key,
                enrollmentId(key, enrollment),
                "courses", Instant.parse("2026-09-13T23:40:00Z"));
    }

    private String enrollmentId(AccountKey key, String enrollment) {
        return UUID.nameUUIDFromBytes((key.studentId() + key.courseCohortId() + enrollment)
                .getBytes(StandardCharsets.UTF_8)).toString();
    }

    @Configuration
    @Import({AccountLifecycleServiceImpl.class, AccountDeactivationResourcesImpl.class,
            AccountLifecycleAudit.class, AccountLifecycleMetrics.class, AuditLogger.class})
    static class Collaborators {
        @Bean
        MeterRegistry meterRegistry() { return new SimpleMeterRegistry(); }
        @Bean
        LifeParametersProvider parameters() { return mock(LifeParametersProvider.class); }
        @Bean
        InitialLivesPort initialLives() { return mock(InitialLivesPort.class); }
        @Bean
        AccountCoinReservationsPort coins() { return mock(AccountCoinReservationsPort.class); }
        @Bean
        AccountLifeReservationsPort lives() { return mock(AccountLifeReservationsPort.class); }
        @Bean
        AccountInventoryPort inventory() { return mock(AccountInventoryPort.class); }
        @Bean
        AccountEventClaimPort claims() { return mock(AccountEventClaimPort.class); }
        @Bean
        CohortEnrollmentGuardPort cohorts() { return mock(CohortEnrollmentGuardPort.class); }
        @Bean
        CurrentEnrollmentPort enrollments() { return mock(CurrentEnrollmentPort.class); }
    }
}
