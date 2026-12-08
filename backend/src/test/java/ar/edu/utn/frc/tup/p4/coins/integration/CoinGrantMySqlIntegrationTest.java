package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantSkipReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortArchiveJobRepository;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantService;
import ar.edu.utn.frc.tup.p4.services.coins.CourseBalanceService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantWriter;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.when;

/** Coins moved by hand against MySQL: all or nothing, once per operation and per account. */
@TestPropertySource(properties = {"app.coins.writer.enabled=true", "app.coins.grant.enabled=true",
    "app.coins.grant.allowed-roles=PROFESSOR,ADMIN", "app.coins.grant.allowed-targets=SINGLE,SELECTED,ALL_ACTIVE",
    "app.coins.grant.debit-enabled=true", "app.coins.grant.max-students=3"})
// This test drives the writer: authorization and the shape of the request are in CoinGrantServiceImplTest.
@MockitoBean(types = {CoinGrantService.class, CoinGrantOrganizationService.class, CourseBalanceService.class})
// Lives in the configuration of the holds, off here: the real one is in HoldParametersCacheTest.
@MockitoBean(types = CoinGrantLimits.class)
class CoinGrantMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final BigDecimal AMOUNT = new BigDecimal("50.50");

    @Autowired
    private CoinGrantLimits limits;

    @BeforeEach
    void noPracticalLimit() {
        when(limits.maxAmount()).thenReturn(new BigDecimal("1000000"));
    }
    private static final String REASON = "Clase 12";
    private static final UUID ACTOR = UUID.fromString(USER);

    @Autowired
    private CoinGrantWriter writer;
    @Autowired
    private CoinsLedgerRepository ledgerRepository;
    @Autowired
    private CohortArchiveJobRepository archives;
    @MockitoSpyBean
    private LedgerWriteService ledgerWriteService;

    private final String cohort = UUID.randomUUID().toString();

    private String newStudent() {
        String student = UUID.randomUUID().toString();
        createAccount(student, cohort);
        return student;
    }

    private CoinGrantCommand command(UUID grant, CoinGrantOperation operation, BigDecimal amount,
                                     CoinGrantTarget target, String... students) {
        return new CoinGrantCommand(grant, cohort, operation, amount, REASON, target, List.of(students), ACTOR,
                ActorRole.PROFESSOR);
    }

    private CoinGrantCommand credit(CoinGrantTarget target, String... students) {
        return command(UUID.randomUUID(), CoinGrantOperation.CREDIT, AMOUNT, target, students);
    }

    private void setBalance(UUID account, String total, String reserved) {
        jdbcTemplate.update("UPDATE student_accounts SET total_balance = ?, reserved_balance = ? WHERE id = ?",
                new BigDecimal(total), new BigDecimal(reserved), account.toString());
    }

    private void assertRejected(CoinGrantRejection expected, CoinGrantCommand command) {
        CoinGrantRejectedException rejected = assertThrows(CoinGrantRejectedException.class,
                () -> writer.apply(command));
        assertEquals(expected, rejected.getRejection());
    }

    private int processedRows(UUID grant) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, grant.toString());
    }

    private UUID accountOf(String student) {
        return UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM student_accounts WHERE student_id = ? AND course_cohort_id = ?",
                String.class, student, cohort));
    }

    @Test
    @DisplayName("a credit writes the entry with who and why, moves the balance and leaves the event")
    void aCreditIsWritten() {
        String student = newStudent();
        UUID account = accountOf(student);

        CoinGrantOutcome outcome = writer.apply(credit(CoinGrantTarget.SINGLE, student));

        assertFalse(outcome.replayed());
        assertEquals(1, outcome.response().appliedCount());
        assertEquals(0, AMOUNT.compareTo(persistedBalance(account)));
        assertEquals("BALANCE_CREDITED", jdbcTemplate.queryForObject(
                "SELECT event_type FROM outbox_events WHERE aggregate_id = ?", String.class, account.toString()));
        CoinsLedgerEntryEntity entry = transactionTemplate.execute(status -> ledgerRepository
                .findById(outcome.response().applied().get(0).ledgerEntryId()).orElseThrow());
        assertEquals(CoinMovementType.MANUAL_GRANT_CREDIT, entry.getMovementType());
        assertEquals(ACTOR, entry.getPerformedByActorId());
        assertEquals(ActorRole.PROFESSOR, entry.getPerformedByActorRole());
        assertEquals(REASON, entry.getDescription());
    }

    @Test
    @DisplayName("ALL_ACTIVE reaches every active account and leaves out the inactive one, unreported")
    void allActiveTakesOnlyActiveAccounts() {
        String first = newStudent();
        String second = newStudent();
        String gone = newStudent();
        jdbcTemplate.update("UPDATE student_accounts SET is_active = FALSE WHERE id = ?", accountOf(gone).toString());

        CoinGrantResponse response = writer.apply(credit(CoinGrantTarget.ALL_ACTIVE)).response();

        assertEquals(2, response.appliedCount());
        assertEquals(0, response.skippedCount());
        assertEquals(0, new BigDecimal("101.00").compareTo(response.totalAmount()));
        assertEquals(1, ledgerRows(accountOf(first)));
        assertEquals(1, ledgerRows(accountOf(second)));
        assertEquals(0, ledgerRows(accountOf(gone)));
    }

    @Test
    @DisplayName("an inactive or unknown student stays in skipped and the rest go ahead")
    void invalidStudentsStayOut() {
        String valid = newStudent();
        String gone = newStudent();
        String unknown = UUID.randomUUID().toString();
        jdbcTemplate.update("UPDATE student_accounts SET is_active = FALSE WHERE id = ?", accountOf(gone).toString());

        CoinGrantResponse response = writer.apply(credit(CoinGrantTarget.SELECTED, valid, gone, unknown)).response();

        assertEquals(1, response.appliedCount());
        assertEquals(2, response.skippedCount());
        assertTrue(response.skipped().stream().anyMatch(entry -> entry.studentId().equals(gone)
                && entry.reason() == CoinGrantSkipReason.ACCOUNT_INACTIVE));
        assertTrue(response.skipped().stream().anyMatch(entry -> entry.studentId().equals(unknown)
                && entry.reason() == CoinGrantSkipReason.ACCOUNT_NOT_FOUND));
    }

    @Test
    @DisplayName("the actor enrolled in the cohort stays in skipped as SELF_GRANT and the rest go ahead")
    void theActorIsSkippedFromAList() {
        createAccount(ACTOR.toString(), cohort);
        String other = newStudent();

        CoinGrantResponse response = writer.apply(credit(CoinGrantTarget.SELECTED, ACTOR.toString(), other))
                .response();

        assertEquals(1, response.appliedCount());
        assertEquals(1, response.skippedCount());
        assertEquals(ACTOR.toString(), response.skipped().get(0).studentId());
        assertEquals(CoinGrantSkipReason.SELF_GRANT, response.skipped().get(0).reason());
        assertEquals(0, ledgerRows(accountOf(ACTOR.toString())));
        assertEquals(1, ledgerRows(accountOf(other)));
    }

    @Test
    @DisplayName("the actor as the only recipient leaves nobody eligible and writes nothing")
    void theActorAloneIsRefused() {
        createAccount(ACTOR.toString(), cohort);
        UUID grant = UUID.randomUUID();

        assertRejected(CoinGrantRejection.NO_ELIGIBLE_STUDENTS, command(grant, CoinGrantOperation.CREDIT, AMOUNT,
                CoinGrantTarget.SINGLE, ACTOR.toString()));

        assertEquals(0, processedRows(grant));
        assertEquals(0, ledgerRows(accountOf(ACTOR.toString())));
    }

    @Test
    @DisplayName("ALL_ACTIVE leaves out the account of the actor and reports it")
    void allActiveLeavesOutTheActor() {
        createAccount(ACTOR.toString(), cohort);
        String student = newStudent();

        CoinGrantResponse response = writer.apply(credit(CoinGrantTarget.ALL_ACTIVE)).response();

        assertEquals(1, response.appliedCount());
        assertEquals(1, response.skippedCount());
        assertEquals(CoinGrantSkipReason.SELF_GRANT, response.skipped().get(0).reason());
        assertEquals(0, ledgerRows(accountOf(ACTOR.toString())));
        assertEquals(1, ledgerRows(accountOf(student)));
    }

    @Test
    @DisplayName("a debit never takes coins from the actor either")
    void aDebitLeavesOutTheActor() {
        createAccount(ACTOR.toString(), cohort);
        setBalance(accountOf(ACTOR.toString()), "100.00", "0.00");
        String student = newStudent();
        setBalance(accountOf(student), "100.00", "0.00");

        CoinGrantResponse response = writer.apply(command(UUID.randomUUID(), CoinGrantOperation.DEBIT, AMOUNT,
                CoinGrantTarget.SELECTED, ACTOR.toString(), student)).response();

        assertEquals(1, response.appliedCount());
        assertEquals(CoinGrantSkipReason.SELF_GRANT, response.skipped().get(0).reason());
        assertEquals(0, new BigDecimal("100.00").compareTo(persistedBalance(accountOf(ACTOR.toString()))));
    }

    @Test
    @DisplayName("nobody eligible rolls back and leaves the grant id free")
    void nobodyEligibleWritesNothing() {
        UUID grant = UUID.randomUUID();

        assertRejected(CoinGrantRejection.NO_ELIGIBLE_STUDENTS, command(grant, CoinGrantOperation.CREDIT, AMOUNT,
                CoinGrantTarget.SINGLE, UUID.randomUUID().toString()));

        assertEquals(0, processedRows(grant));
    }

    @Test
    @DisplayName("a failure on the second account undoes the first, and the same grant id runs again")
    void aFailureAfterTheFirstEntryRollsEverythingBack() {
        String first = newStudent();
        String second = newStudent();
        CoinGrantCommand command = credit(CoinGrantTarget.SELECTED, first, second);
        // The target of the proxy: stubbing through it would ask for a transaction.
        LedgerWriteService spy = AopTestUtils.getUltimateTargetObject(ledgerWriteService);
        doCallRealMethod().doThrow(new IllegalStateException("second entry failed")).when(spy).recordEntry(any());

        assertThrows(IllegalStateException.class, () -> writer.apply(command));

        for (String student : List.of(first, second)) {
            assertEquals(0, ledgerRows(accountOf(student)));
            assertEquals(0, outboxRows(accountOf(student)));
            assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(accountOf(student))));
        }
        assertEquals(0, processedRows(command.grantId()));

        Mockito.reset(spy);
        CoinGrantOutcome retry = writer.apply(command);

        assertFalse(retry.replayed());
        assertEquals(2, retry.response().appliedCount());
    }

    @Test
    @DisplayName("a retry answers the first result, also its skipped, and writes nothing")
    void aRetryAnswersTheFirstResult() {
        String student = newStudent();
        String unknown = UUID.randomUUID().toString();
        UUID account = accountOf(student);
        CoinGrantCommand command = command(UUID.randomUUID(), CoinGrantOperation.CREDIT, AMOUNT,
                CoinGrantTarget.SELECTED, student, unknown);
        CoinGrantResponse first = writer.apply(command).response();

        CoinGrantOutcome retry = writer.apply(command(command.grantId(), CoinGrantOperation.CREDIT, AMOUNT,
                CoinGrantTarget.SELECTED, unknown, student));

        assertTrue(retry.replayed());
        assertEquals(first.applied().get(0).ledgerEntryId(), retry.response().applied().get(0).ledgerEntryId());
        assertEquals(1, retry.response().skippedCount());
        assertEquals(1, ledgerRows(account));
        assertEquals(0, AMOUNT.compareTo(persistedBalance(account)));
    }

    @Test
    @DisplayName("the grant id with another amount is a conflict")
    void aReusedGrantIdIsAConflict() {
        String student = newStudent();
        UUID grant = UUID.randomUUID();
        writer.apply(command(grant, CoinGrantOperation.CREDIT, AMOUNT, CoinGrantTarget.SINGLE, student));

        assertRejected(CoinGrantRejection.ID_CONFLICT, command(grant, CoinGrantOperation.CREDIT,
                new BigDecimal("1.00"), CoinGrantTarget.SINGLE, student));

        assertEquals(1, ledgerRows(accountOf(student)));
    }

    @Test
    @DisplayName("concurrent requests of one operation write it once")
    void concurrentRequestsApplyOnce() throws Exception {
        String student = newStudent();
        UUID account = accountOf(student);
        CoinGrantCommand command = credit(CoinGrantTarget.SINGLE, student);
        int requests = 6;
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        try {
            List<Callable<CoinGrantOutcome>> calls = new ArrayList<>();
            for (int i = 0; i < requests; i++) {
                calls.add(() -> {
                    try (OrganizationContext.Scope ignored = OrganizationContext.open(
                            TestOrganizations.TEST_ORGANIZATION_ID)) {
                        return writer.apply(command);
                    }
                });
            }
            int applied = 0;
            for (Future<CoinGrantOutcome> result : pool.invokeAll(calls)) {
                if (!result.get().replayed()) {
                    applied++;
                }
            }
            assertEquals(1, applied);
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, ledgerRows(account));
        assertEquals(0, AMOUNT.compareTo(persistedBalance(account)));
    }

    @Test
    @DisplayName("one balance over the maximum refuses everybody and leaves the grant id free")
    void anOverflowRefusesTheWholeOperation() {
        String rich = newStudent();
        String other = newStudent();
        setBalance(accountOf(rich), "9999999999.00", "0.00");
        UUID grant = UUID.randomUUID();

        assertRejected(CoinGrantRejection.BALANCE_OVERFLOW, command(grant, CoinGrantOperation.CREDIT,
                new BigDecimal("1.00"), CoinGrantTarget.SELECTED, rich, other));

        assertEquals(0, ledgerRows(accountOf(rich)));
        assertEquals(0, ledgerRows(accountOf(other)));
        assertEquals(0, outboxRows(accountOf(other)));
        assertEquals(0, processedRows(grant));
    }

    @Test
    @DisplayName("reaching exactly the maximum balance is allowed")
    void theMaximumBalanceIsReachable() {
        String student = newStudent();
        setBalance(accountOf(student), "9999999998.99", "0.00");

        writer.apply(command(UUID.randomUUID(), CoinGrantOperation.CREDIT, new BigDecimal("1.00"),
                CoinGrantTarget.SINGLE, student));

        assertEquals(0, new BigDecimal("9999999999.99").compareTo(persistedBalance(accountOf(student))));
    }

    @Test
    @DisplayName("an archived cohort refuses the operation")
    void anArchivedCohortIsRefused() {
        String student = newStudent();
        transactionTemplate.executeWithoutResult(status -> archives.lockOrCreate(cohort)
                .accept(UUID.randomUUID().toString(), Instant.now()));

        assertRejected(CoinGrantRejection.COHORT_ARCHIVED, credit(CoinGrantTarget.SINGLE, student));

        assertEquals(0, ledgerRows(accountOf(student)));
    }

    @Test
    @DisplayName("the limit of students counts the listed ones and the active ones of the cohort")
    void theLimitOfStudentsIsEnforced() {
        String[] students = {newStudent(), newStudent(), newStudent(), newStudent()};

        assertRejected(CoinGrantRejection.TOO_MANY_STUDENTS, credit(CoinGrantTarget.SELECTED, students));
        assertRejected(CoinGrantRejection.TOO_MANY_STUDENTS, credit(CoinGrantTarget.ALL_ACTIVE));

        assertEquals(0, ledgerRows(accountOf(students[0])));
    }

    @Test
    @DisplayName("an inactive account does not count against the limit of the whole cohort")
    void theLimitOfTheCohortCountsOnlyActiveAccounts() {
        String[] students = {newStudent(), newStudent(), newStudent(), newStudent()};
        jdbcTemplate.update("UPDATE student_accounts SET is_active = FALSE WHERE id = ?",
                accountOf(students[3]).toString());

        assertEquals(3, writer.apply(credit(CoinGrantTarget.ALL_ACTIVE)).response().appliedCount());
    }

    @Test
    @DisplayName("a debit takes coins and leaves the debit event")
    void aDebitIsWritten() {
        String student = newStudent();
        UUID account = accountOf(student);
        setBalance(account, "100.00", "0.00");

        CoinGrantResponse response = writer.apply(command(UUID.randomUUID(), CoinGrantOperation.DEBIT, AMOUNT,
                CoinGrantTarget.SINGLE, student)).response();

        assertEquals(0, new BigDecimal("49.50").compareTo(response.applied().get(0).totalBalance()));
        assertEquals(0, new BigDecimal("49.50").compareTo(persistedBalance(account)));
        assertEquals("BALANCE_DEBITED", jdbcTemplate.queryForObject(
                "SELECT event_type FROM outbox_events WHERE aggregate_id = ?", String.class, account.toString()));
    }

    @Test
    @DisplayName("a debit never touches reserved coins: that student stays out and the rest go ahead")
    void aDebitRespectsWhatIsReserved() {
        String reserved = newStudent();
        String free = newStudent();
        setBalance(accountOf(reserved), "100.00", "60.00");
        setBalance(accountOf(free), "100.00", "0.00");

        CoinGrantResponse response = writer.apply(command(UUID.randomUUID(), CoinGrantOperation.DEBIT, AMOUNT,
                CoinGrantTarget.SELECTED, reserved, free)).response();

        assertEquals(1, response.appliedCount());
        assertEquals(CoinGrantSkipReason.INSUFFICIENT_AVAILABLE_BALANCE, response.skipped().get(0).reason());
        assertEquals(0, new BigDecimal("100.00").compareTo(persistedBalance(accountOf(reserved))));
    }

    @Test
    @DisplayName("nobody with enough coins refuses the debit")
    void aDebitWithNobodyEligibleIsRefused() {
        assertRejected(CoinGrantRejection.NO_ELIGIBLE_STUDENTS, command(UUID.randomUUID(), CoinGrantOperation.DEBIT,
                AMOUNT, CoinGrantTarget.SINGLE, newStudent()));
    }

    @Test
    @DisplayName("the account of another organization reads as not found")
    void anotherOrganizationReadsAsMissing() {
        String student = newStudent();
        UUID account = accountOf(student);

        try (OrganizationContext.Scope ignored = OrganizationContext.open(
                "99999999-9999-4999-8999-999999999999")) {
            assertRejected(CoinGrantRejection.NO_ELIGIBLE_STUDENTS, credit(CoinGrantTarget.SINGLE, student));
        }

        assertEquals(0, ledgerRows(account));
    }

    @Test
    @DisplayName("the unique index allows one entry per operation and account")
    void theIndexIsTheLastDefense() {
        UUID first = accountOf(newStudent());
        UUID second = accountOf(newStudent());
        String grant = UUID.randomUUID().toString();
        insert(first, grant);
        insert(second, grant);

        assertThrows(DataIntegrityViolationException.class, () -> insert(first, grant));
    }

    private void insert(UUID account, String grant) {
        transactionTemplate.executeWithoutResult(status -> ledgerRepository.insert(CoinsLedgerEntryEntity.record(
                UUID.randomUUID(), account, AMOUNT, AMOUNT, CoinMovementType.MANUAL_GRANT_CREDIT, grant, null,
                ACTOR, ActorRole.PROFESSOR, REASON, USER)));
    }
}
