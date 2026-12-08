package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountRankingValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/** Real H2 tests for the account DDL, queries, managed handles and transaction boundaries. */
@SpringJUnitConfig(AccountPersistenceConfiguration.class)
class AccountPersistenceTest {
    private final StudentAccountRepository repository;
    private final AccountAccessService access;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final EntityManagerFactory entityManagerFactory;

    @Autowired
    AccountPersistenceTest(StudentAccountRepository accountRepository, AccountAccessService accountAccess,
                           PlatformTransactionManager manager, DataSource dataSource,
                           EntityManagerFactory factory) {
        repository = accountRepository;
        access = accountAccess;
        transaction = new TransactionTemplate(manager);
        jdbc = new JdbcTemplate(dataSource);
        entityManagerFactory = factory;
    }

    @Test
    void databaseEnforcesStudentCohortUniqueness() {
        AccountKey key = key();
        insert(key, "first");
        assertThrows(DataIntegrityViolationException.class, () -> insert(key, "second"));
        assertEquals(1, access.findAccountIdsByCohort(key.courseCohortId(), null, 10).size());
    }

    @Test
    void sameStudentInTwoCohortsHasIndependentAccountsAndProjections() {
        AccountKey first = key();
        AccountKey second = new AccountKey(first.studentId(), UUID.randomUUID().toString());
        UUID firstId = insert(first, "enrollment");
        UUID secondId = insert(second, "other-enrollment");
        transaction.executeWithoutResult(status -> {
            StudentAccount account = access.lockById(firstId);
            entityOf(account).setTotalBalance(new BigDecimal("12345678.91"));
            entityOf(account).setTotalLivesLost(7);
            access.saveLocked(account);
        });
        assertNotEquals(firstId, secondId);
        assertEquals(new BigDecimal("12345678.91"), access.findByKey(first).getTotalBalance());
        assertEquals(new BigDecimal("0.00"), access.findByKey(second).getTotalBalance());
        transaction.executeWithoutResult(status -> {
            assertEquals(7, repository.findValues(first).orElseThrow().totalLivesLost());
            assertEquals(0, repository.findValues(second).orElseThrow().totalLivesLost());
            assertEquals(List.of(new AccountRankingValues(first.studentId(), 7)),
                    repository.findRankingValues(first.courseCohortId(), 0, 10));
            assertEquals(List.of(), repository.findRankingValues("missing-cohort", 0, 10));
        });
    }

    @Test
    void anAccountOfAnotherOrganizationIsReadExactlyAsAMissingOne() {
        AccountKey key = key();
        UUID id = insert(TestOrganizations.OTHER, key, "enrollment");
        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            transaction.executeWithoutResult(status -> {
                assertTrue(repository.findByKey(key).isEmpty());
                assertTrue(repository.findById(id).isEmpty());
                assertTrue(repository.lockByKey(key).isEmpty());
                assertTrue(repository.lockById(id).isEmpty());
                assertTrue(repository.findValues(key).isEmpty());
                assertEquals(List.of(), repository.findRankingValues(key.courseCohortId(), 0, 10));
                assertEquals(List.of(), repository.findAccountIds(key.courseCohortId(), null, 10));
                assertFalse(repository.hasUnarchivedAccounts(key.courseCohortId()));
            });
        }
        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.OTHER)) {
            transaction.executeWithoutResult(status -> {
                assertEquals(id, repository.findByKey(key).orElseThrow().getId());
                assertEquals(id, repository.findById(id).orElseThrow().getId());
                assertEquals(List.of(new AccountRankingValues(key.studentId(), 0)),
                        repository.findRankingValues(key.courseCohortId(), 0, 10));
            });
        }
    }

    // #590: the two reads of the reconciliation see every organization only as
    // global work; inside one they filter like every other read.
    @Test
    void theReconciliationReadsSeeEveryOrganizationOnlyAsGlobalWork() {
        UUID own = insert(key(), "enrollment");
        UUID other = insert(TestOrganizations.OTHER, key(), "enrollment");
        List<UUID> both = List.of(own, other);
        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            transaction.executeWithoutResult(status -> {
                List<UUID> visible = allAccountIds();
                assertTrue(visible.contains(own));
                assertFalse(visible.contains(other));
                assertEquals(List.of(own), repository.findReconciliationSnapshots(both).stream()
                        .map(AccountReconciliationSnapshot::accountId).toList());
            });
        }
        try (OrganizationContext.Scope ignored = OrganizationContext.withoutOrganization()) {
            transaction.executeWithoutResult(status -> {
                assertTrue(allAccountIds().containsAll(both));
                assertEquals(2, repository.findReconciliationSnapshots(both).size());
            });
        }
    }

    // Other tests of the class leave accounts: the whole cursor, not one page.
    private List<UUID> allAccountIds() {
        List<UUID> ids = new ArrayList<>();
        List<UUID> page;
        do {
            page = repository.findAllAccountIds(ids.isEmpty() ? null : ids.getLast(), 500);
            ids.addAll(page);
        } while (page.size() == 500);
        return ids;
    }

    @Test
    void anAccountIsBornInTheOrganizationOfItsScopeAndNeverOutsideOne() {
        AccountKey key = key();
        UUID id;
        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.OTHER)) {
            id = transaction.execute(status ->
                    access.create(key, UUID.randomUUID().toString(), "test-actor").getAccountId());
        }
        assertEquals(TestOrganizations.OTHER,
                transaction.execute(status -> repository.findById(id).orElseThrow().getOrganizationId()));
        assertEquals(TestOrganizations.OTHER, jdbc.queryForObject(
                "select organization_id from student_accounts where id = ?", String.class, id.toString()));
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
                access.create(key(), UUID.randomUUID().toString(), "test-actor")));
    }

    @Test
    void rankingPagesWithTiedLivesVisitEachActiveAccountOnceInOneQuery() {
        String cohort = UUID.randomUUID().toString();
        for (int index = 0; index < 5; index++) {
            insert(new AccountKey("rank-" + index, cohort), "enrollment-" + index);
        }
        List<AccountRankingValues> whole = transaction.execute(status -> repository.findRankingValues(cohort, 0, 10));
        assertEquals(5, whole.size());
        assertTrue(whole.stream().allMatch(row -> row.totalLivesLost() == 0));

        List<AccountRankingValues> first = transaction.execute(status -> repository.findRankingValues(cohort, 0, 2));
        List<AccountRankingValues> second = transaction.execute(status -> repository.findRankingValues(cohort, 1, 2));
        List<AccountRankingValues> third = transaction.execute(status -> repository.findRankingValues(cohort, 2, 2));
        List<AccountRankingValues> visited = new ArrayList<>();
        visited.addAll(first.subList(0, 2));
        visited.addAll(second.subList(0, 2));
        visited.addAll(third);
        assertEquals(whole, visited);
        assertEquals(3, first.size());
        assertEquals(3, second.size());
        assertEquals(1, third.size());

        org.hibernate.stat.Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        boolean previouslyEnabled = statistics.isStatisticsEnabled();
        try {
            statistics.setStatisticsEnabled(true);
            statistics.clear();
            transaction.executeWithoutResult(status -> repository.findRankingValues(cohort, 0, 2));
            assertEquals(1, statistics.getQueryExecutionCount());
            assertEquals(0, statistics.getEntityLoadCount());
        } finally {
            statistics.setStatisticsEnabled(previouslyEnabled);
        }
    }

    @Test
    void logicalDeletionAndReactivationPreserveIdentityAndHistoricalValues() {
        AccountKey key = key();
        UUID id = insert(key, "original-enrollment");
        transaction.executeWithoutResult(status -> {
            StudentAccountEntity entity = repository.lockById(id).orElseThrow();
            entity.setTotalBalance(new BigDecimal("-12.34"));
            entity.setCurrentLives(5);
            entity.setTotalLivesLost(8);
            entity.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
            repository.flushLocked(entity);
        });
        StudentAccount inactive = access.findByKey(key);
        assertFalse(inactive.isActive());
        assertThrows(AccountInactiveException.class, inactive::requireActive);
        assertEquals(new BigDecimal("-12.34"), inactive.getTotalBalance());
        assertEquals(5, inactive.getCurrentLives());
        assertEquals(8, inactive.getTotalLivesLost());
        transaction.executeWithoutResult(status -> {
            assertFalse(repository.findValues(key).orElseThrow().active());
            StudentAccountEntity entity = repository.lockById(id).orElseThrow();
            assertEquals(AccountDeletionReason.STUDENT_UNENROLLED, entity.getDeletionReason());
            entity.reactivate("new-enrollment");
            repository.flushLocked(entity);
        });
        assertEquals(id, access.findByKey(key).getAccountId());
        assertEquals(new BigDecimal("-12.34"), access.findById(id).getTotalBalance());
        assertTrue(access.findById(id).isActive());
    }

    @ParameterizedTest
    @ValueSource(strings = {"reserved_balance", "current_lives", "reserved_lives", "total_lives_lost"})
    void ddlRejectsNegativeCountersEvenOutsideTheEntity(String column) {
        UUID id = insert(key(), "enrollment");
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update student_accounts set " + column + " = -1 where id = ?", id));
    }

    @Test
    void ddlAllowsDebtAndRejectsUnknownDeletionReason() {
        UUID id = insert(key(), "enrollment");
        jdbc.update("update student_accounts set total_balance = -10.15, reserved_balance = 2.01 where id = ?", id);
        assertEquals(new BigDecimal("-10.15"), access.findById(id).getTotalBalance());
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update student_accounts set deletion_reason = 'UNKNOWN' where id = ?", id));
    }

    @Test
    void availableBalanceHasNoPersistentColumnAndRepositoryOffersNoPhysicalDeletion() {
        List<String> columns = jdbc.queryForList("select column_name from information_schema.columns "
                + "where table_name = 'STUDENT_ACCOUNTS'", String.class);
        assertFalse(columns.contains("AVAILABLE_BALANCE"));
        assertTrue(columns.contains("TOTAL_BALANCE"));
        for (java.lang.reflect.Method method : StudentAccountRepository.class.getMethods()) {
            assertFalse(method.getName().toLowerCase().startsWith("delete"));
        }
    }

    @Test
    void cohortCursorIncludesInactiveAccountsAndDoesNotSkipAfterStateChanges() {
        String cohort = UUID.randomUUID().toString();
        List<UUID> expected = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            expected.add(insert(new AccountKey("student-" + index, cohort), "enrollment-" + index));
        }
        List<UUID> visited = new ArrayList<>();
        UUID cursor = null;
        while (true) {
            List<UUID> batch = access.findAccountIdsByCohort(cohort, cursor, 2);
            if (batch.isEmpty()) {
                break;
            }
            for (UUID id : batch) {
                transaction.executeWithoutResult(status -> repository.lockById(id).orElseThrow()
                        .deactivate(AccountDeletionReason.COURSE_ARCHIVED, Instant.now()));
            }
            visited.addAll(batch);
            cursor = batch.getLast();
        }
        assertEquals(expected.size(), visited.size());
        assertEquals(new HashSet<>(expected), new HashSet<>(visited));
        assertEquals(5, access.findAccountIdsByCohort(cohort, null, 10).size());
        transaction.executeWithoutResult(status -> assertTrue(repository.findRankingValues(cohort, 0, 10).isEmpty()));
    }

    @Test
    void globalCursorVisitsEveryCohortOnceIncludingInactiveAccounts() {
        List<UUID> expected = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            expected.add(insert(key(), "enrollment-" + index));
        }
        UUID inactive = expected.getFirst();
        transaction.executeWithoutResult(status -> repository.lockById(inactive).orElseThrow()
                .deactivate(AccountDeletionReason.COURSE_ARCHIVED, Instant.now()));
        List<UUID> visited = new ArrayList<>();
        UUID cursor = null;
        List<UUID> batch;
        do {
            batch = access.findAccountIds(cursor, 2);
            visited.addAll(batch);
            cursor = batch.isEmpty() ? cursor : batch.getLast();
        } while (batch.size() == 2);
        // Otras pruebas de la clase dejan cuentas: se verifica que esten las propias, sin repetir ninguna.
        assertTrue(visited.containsAll(expected));
        assertEquals(visited.size(), new HashSet<>(visited).size());
    }

    @Test
    void activeAccountWithArchivedReasonStillPreventsCohortCompletion() {
        AccountKey key = key();
        UUID id = insert(key, "enrollment");
        jdbc.update("UPDATE student_accounts SET deletion_reason = 'COURSE_ARCHIVED', deleted_datetime = ?"
                + " WHERE id = ?", Instant.now(), id.toString());

        transaction.executeWithoutResult(status -> assertTrue(repository.hasUnarchivedAccounts(
                key.courseCohortId())));

        jdbc.update("UPDATE student_accounts SET is_active = false WHERE id = ?", id.toString());
        transaction.executeWithoutResult(status -> assertFalse(repository.hasUnarchivedAccounts(
                key.courseCohortId())));
    }

    @Test
    void missingLookupsAndLocksUseCanonicalErrors() {
        AccountKey missing = key();
        UUID id = UUID.randomUUID();
        assertThrows(AccountNotFoundException.class, () -> access.findByKey(missing));
        assertThrows(AccountNotFoundException.class, () -> access.findById(id));
        assertThrows(AccountNotFoundException.class, () -> transaction.execute(status -> access.lockByKey(missing)));
        assertThrows(AccountNotFoundException.class, () -> transaction.execute(status -> access.lockById(id)));
    }

    @Test
    void lockingByStudentAndCohortUpdatesOnlyThatAccountAndCanReadInactiveState() {
        AccountKey key = key();
        UUID id = insert(key, "enrollment");
        transaction.executeWithoutResult(status -> {
            StudentAccount account = access.lockByKey(key);
            account.requireActive();
            entityOf(account).setCurrentLives(3);
            access.saveLocked(account);
        });
        assertEquals(3, access.findById(id).getCurrentLives());
        transaction.executeWithoutResult(status -> repository.lockById(id).orElseThrow()
                .deactivate(AccountDeletionReason.COURSE_ARCHIVED, Instant.now()));
        transaction.executeWithoutResult(status -> {
            StudentAccount account = access.lockByKey(key);
            assertFalse(account.isActive());
            assertThrows(AccountInactiveException.class, account::requireActive);
        });
    }

    @Test
    void lockingAndSavingRequireAnExistingWritableTransaction() {
        UUID id = insert(key(), "enrollment");
        StudentAccount read = access.findById(id);
        assertThrows(IllegalTransactionStateException.class, () -> access.lockById(id));
        assertThrows(IllegalTransactionStateException.class, () -> access.saveLocked(read));
        TransactionTemplate readOnly = new TransactionTemplate(transaction.getTransactionManager());
        readOnly.setReadOnly(true);
        assertThrows(IllegalTransactionStateException.class, () -> readOnly.execute(status -> access.lockById(id)));
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> access.saveLocked(read)));
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
                repository.flushLocked(repository.findById(id).orElseThrow())));
    }

    @Test
    void handlesCannotMutateOrSaveAfterTheirTransactionEnds() {
        UUID id = insert(key(), "enrollment");
        StudentAccount handle = transaction.execute(status -> access.lockById(id));
        assertThrows(IllegalStateException.class, () -> handle.countLifeLost());
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> access.saveLocked(handle)));
        assertEquals(0, access.findById(id).getCurrentLives());
    }

    @Test
    void saveDoesNotCommitIndependentlyAndFailureRollsBackEvenFlushedChanges() {
        UUID id = insert(key(), "enrollment");
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
            StudentAccount account = access.lockById(id);
            entityOf(account).setTotalBalance(new BigDecimal("44.55"));
            access.saveLocked(account);
            throw new IllegalStateException("Simulated caller failure");
        }));
        assertEquals(new BigDecimal("0.00"), access.findById(id).getTotalBalance());
    }

    @Test
    void lockRefreshesAnEarlierUnlockedReadButRepeatedLockPreservesOwnChanges() {
        UUID id = insert(key(), "enrollment");
        transaction.executeWithoutResult(status -> {
            access.findById(id);
            TransactionTemplate other = new TransactionTemplate(transaction.getTransactionManager());
            other.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            other.executeWithoutResult(inner -> entityOf(access.lockById(id)).setCurrentLives(4));
            StudentAccount locked = access.lockById(id);
            assertEquals(4, locked.getCurrentLives());
            entityOf(locked).setCurrentLives(6);
            assertEquals(6, access.lockById(id).getCurrentLives());
        });
        assertEquals(6, access.findById(id).getCurrentLives());
    }

    private AccountKey key() {
        return new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    private UUID insert(AccountKey key, String enrollment) {
        return insert(TestOrganizations.TEST_ORGANIZATION_ID, key, enrollment);
    }

    private UUID insert(String organizationId, AccountKey key, String enrollment) {
        String uniqueEnrollment = UUID.nameUUIDFromBytes((key.studentId() + key.courseCohortId() + enrollment)
                .getBytes(StandardCharsets.UTF_8)).toString();
        StudentAccountEntity entity = StudentAccountEntity.create(organizationId, key, uniqueEnrollment, "test-actor");
        transaction.executeWithoutResult(status -> repository.insert(entity));
        return entity.getId();
    }
}
