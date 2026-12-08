package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.JpaStudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveUnit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.listeners.accounts.CoursesEventsListener;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/** Real account deactivation and archive with all three resource owners in one MySQL transaction. */
@TestPropertySource(properties = {
        "app.accounts.lifecycle-enabled=true",
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class AccountDeactivationMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {
    private static final BigDecimal BALANCE = new BigDecimal("1000.00");
    private static final BigDecimal HELD_COINS = new BigDecimal("125.50");
    private static final int LIVES = 3;
    private static final String LIFE_HOLDS_RELEASED = "LIFE_HOLDS_RELEASED_BY_DEACTIVATION";
    private static final String RACE_THREAD = "account-lifecycle-race";

    @Autowired
    private CoursesEventsListener coursesEvents;
    @Autowired
    private CoinHoldRepository coinHolds;
    @Autowired
    private AccountLifecycleService lifecycle;
    @Autowired
    private AccountArchiveUnit archiveUnit;
    @MockitoSpyBean
    private JpaStudentAccountRepository accountRepository;
    @Autowired
    private LifeHoldTransactionService lifeHolds;
    @Autowired
    private InventoryItemService items;
    @Autowired
    private InventoryItemTransactionService equipment;
    @MockitoSpyBean
    private InventoryAccountLifecycleService inventoryLifecycle;

    private final List<String> archivedCohorts = new ArrayList<>();

    @AfterEach
    void deleteArchiveJobs() {
        for (String cohort : archivedCohorts) {
            jdbcTemplate.update("DELETE FROM cohort_archive_jobs WHERE course_cohort_id = ?", cohort);
        }
        archivedCohorts.clear();
    }

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id IN"
                + " (SELECT id FROM coin_holds WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_type = 'LIFE_HOLD' AND aggregate_id IN"
                + " (SELECT id FROM life_holds WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM coin_holds WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM life_holds WHERE account_id = ?", id);
        InventoryItemFixtures.deleteItemsOf(jdbcTemplate, accountId);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ?", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id);
    }

    @Test
    void unenrollmentReleasesCoinsLivesAndItemsTogether() {
        Fixture fixture = accountWithPendingResources();
        String eventId = trackEvent(UUID.randomUUID().toString());

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            coursesEvents.onCourseEvent(unenrolled(fixture, eventId), TestOrganizations.TEST_ORGANIZATION_ID);
            lines = audit.lines(LIFE_HOLDS_RELEASED);
        }

        assertReleased(fixture, "STUDENT_UNENROLLED");
        assertEquals(1, lines.size(), "una linea por baja");
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("SERVICE", fields.get("actorType"));
        assertEquals("courses", fields.get("actor"), "el producer del STUDENT_UNENROLLED");
        assertEquals(fixture.account().accountId().toString(), fields.get("accountId"));
        assertEquals(eventId, fields.get("reference"));
        assertEquals("STUDENT_UNENROLLED", fields.get("deletionReason"));
        assertEquals("1", fields.get("released"));
    }

    @Test
    void unenrollmentSeesHoldCommittedAfterItsFirstAccountRead() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(locked -> entityOf(locked).setTotalBalance(BALANCE));
        String eventId = trackEvent(UUID.randomUUID().toString());
        String enrollment = value("SELECT enrollment_id FROM student_accounts WHERE id = ?", String.class,
                account.accountId().toString());
        runHoldRace(account, false, () -> assertEquals(AccountLifecycleResult.DEACTIVATED,
                lifecycle.unenroll(new StudentUnenrolledEvent(
                        eventId, "STUDENT_UNENROLLED", account.key(), enrollment, "courses", Instant.now()))));
        assertRaceReleased(account, "STUDENT_UNENROLLED");
    }

    @Test
    void archiveSeesHoldCommittedAfterItsFirstAccountRead() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(locked -> entityOf(locked).setTotalBalance(BALANCE));
        runHoldRace(account, true, () -> archiveUnit.archive(account.accountId(), Instant.now()));
        assertRaceReleased(account, "COURSE_ARCHIVED");
    }

    @Test
    void reenrollmentSeesUnenrollmentCommittedAfterItsFirstAccountRead() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(locked -> entityOf(locked).setTotalBalance(BALANCE));
        // El alta crea la fila de control de su cohorte: se borra con las de los archivados.
        archivedCohorts.add(account.key().courseCohortId());
        String id = account.accountId().toString();
        String oldEnrollment = value("SELECT enrollment_id FROM student_accounts WHERE id = ?", String.class, id);
        String newEnrollment = UUID.randomUUID().toString();
        StudentEnrolledEvent enrolled = new StudentEnrolledEvent(trackEvent(UUID.randomUUID().toString()),
                "STUDENT_ENROLLED", account.key(), newEnrollment, "courses", null, Instant.now());
        StudentUnenrolledEvent unenrolled = new StudentUnenrolledEvent(trackEvent(UUID.randomUUID().toString()),
                "STUDENT_UNENROLLED", account.key(), oldEnrollment, "courses", Instant.now());
        CountDownLatch accountRead = new CountDownLatch(1);
        CountDownLatch unenrollmentCommitted = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            awaitAccountRead(accountRead, unenrollmentCommitted);
            return result;
        }).when(accountRepository).findByKey(account.key());
        ExecutorService worker = Executors.newSingleThreadExecutor(
                task -> new Thread(TestOrganizations.inTestOrganization(task), RACE_THREAD));
        try {
            Future<AccountLifecycleResult> enrollment = worker.submit(
                    () -> TestOrganizations.inTestOrganization(() -> lifecycle.enroll(enrolled)));
            assertTrue(accountRead.await(10, TimeUnit.SECONDS), "enrollment did not read the active account");
            assertEquals(AccountLifecycleResult.DEACTIVATED, lifecycle.unenroll(unenrolled));
            unenrollmentCommitted.countDown();
            assertEquals(AccountLifecycleResult.REACTIVATED, enrollment.get(20, TimeUnit.SECONDS));
        } finally {
            unenrollmentCommitted.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
        }
        assertEquals(Boolean.TRUE, value("SELECT is_active FROM student_accounts WHERE id = ?", Boolean.class, id));
        assertEquals(newEnrollment, value("SELECT enrollment_id FROM student_accounts WHERE id = ?", String.class, id));
        assertNull(value("SELECT deletion_reason FROM student_accounts WHERE id = ?", String.class, id));
    }

    private void runHoldRace(StudentAccountFixtures.CreatedAccount account, boolean archive,
                             Runnable deactivate) throws Exception {
        CountDownLatch accountRead = new CountDownLatch(1);
        CountDownLatch holdCommitted = new CountDownLatch(1);
        if (archive) {
            doAnswer(invocation -> {
                Object result = invocation.callRealMethod();
                awaitAccountRead(accountRead, holdCommitted);
                return result;
            }).when(accountRepository).findById(account.accountId());
        } else {
            doAnswer(invocation -> {
                Object result = invocation.callRealMethod();
                awaitAccountRead(accountRead, holdCommitted);
                return result;
            }).when(accountRepository).findByKey(account.key());
        }
        ExecutorService worker = Executors.newSingleThreadExecutor(
                task -> new Thread(TestOrganizations.inTestOrganization(task), RACE_THREAD));
        try {
            Future<?> deactivation = worker.submit(deactivate);
            assertTrue(accountRead.await(10, TimeUnit.SECONDS), "deactivation did not read the old account");
            transactionTemplate.executeWithoutResult(status -> {
                HoldTransactionServiceImpl holds = new HoldTransactionServiceImpl(accountAccess, coinHolds,
                        mock(LedgerWriteService.class), new HoldsProperties(300L, 1_382_400L, 5_443_200L), Clock.systemUTC());
                holds.createHold(account.key().studentId(), account.key().courseCohortId(),
                        UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE, HELD_COINS, 300L);
            });
            holdCommitted.countDown();
            deactivation.get(20, TimeUnit.SECONDS);
        } finally {
            holdCommitted.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private void awaitAccountRead(CountDownLatch accountRead, CountDownLatch otherCommitted)
            throws InterruptedException {
        if (RACE_THREAD.equals(Thread.currentThread().getName())) {
            accountRead.countDown();
            assertTrue(otherCommitted.await(10, TimeUnit.SECONDS), "the concurrent transaction did not commit");
        }
    }

    private void assertRaceReleased(StudentAccountFixtures.CreatedAccount account, String reason) {
        String id = account.accountId().toString();
        assertEquals(Boolean.FALSE, value("SELECT is_active FROM student_accounts WHERE id = ?", Boolean.class, id));
        assertEquals(reason, value("SELECT deletion_reason FROM student_accounts WHERE id = ?", String.class, id));
        assertEquals(0, BigDecimal.ZERO.compareTo(value("SELECT reserved_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, id)));
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ? AND status = 'RELEASED'"
                + " AND release_reason = 'ACCOUNT_DEACTIVATED'", id));
    }

    @Test
    void aFailureAfterAllReleasesRollsBackTheAccountAndEveryResource() throws Exception {
        Fixture fixture = accountWithPendingResources();
        InventoryAccountLifecycleService target = AopTestUtils.getUltimateTargetObject(inventoryLifecycle);
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("inventory failure after update");
        }).when(target).deactivateInventoryForAccount(fixture.account().accountId());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class,
                    () -> coursesEvents.onCourseEvent(unenrolled(fixture), TestOrganizations.TEST_ORGANIZATION_ID));
            assertTrue(audit.lines(LIFE_HOLDS_RELEASED).isEmpty(), "la baja se revirtio: sin linea");
        }

        String id = fixture.account().accountId().toString();
        assertEquals(Boolean.TRUE, value("SELECT is_active FROM student_accounts WHERE id = ?", Boolean.class, id));
        assertEquals(0, HELD_COINS.compareTo(value("SELECT reserved_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, id)));
        assertEquals(1, count("SELECT reserved_lives FROM student_accounts WHERE id = ?", id));
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ? AND status = 'PENDING'", id));
        assertEquals(1, count("SELECT COUNT(*) FROM life_holds WHERE account_id = ? AND status = 'PENDING'", id));
        assertEquals("RESERVED", value("SELECT status FROM inventory_items WHERE id = ?", String.class,
                fixture.itemId().toString()));
        assertEquals(0, releaseEvents(id));
    }

    @Test
    void archiveAcrossCursorBatchesReleasesTheRealResources() {
        Fixture fixture = accountWithPendingResources();
        String cohort = fixture.account().key().courseCohortId();
        archivedCohorts.add(cohort);
        for (int index = 0; index < 50; index++) {
            createAccount(new AccountKey(UUID.randomUUID().toString(), cohort), account -> { });
        }
        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            coursesEvents.onCourseEvent(archived(cohort), TestOrganizations.TEST_ORGANIZATION_ID);
            awaitArchiveCompleted(cohort);
            lines = audit.lines(LIFE_HOLDS_RELEASED);
        }

        assertReleased(fixture, "COURSE_ARCHIVED");
        assertEquals(1, lines.size(), "solo la cuenta que tenia un hold");
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("SYSTEM", fields.get("actorType"), "el archivado lo corre un job");
        assertEquals(fixture.account().accountId().toString(), fields.get("accountId"));
        assertEquals("COURSE_ARCHIVED", fields.get("deletionReason"));
        assertEquals(51, count("SELECT COUNT(*) FROM student_accounts WHERE course_cohort_id = ?"
                + " AND deletion_reason = 'COURSE_ARCHIVED' AND is_active = false", cohort));
        assertEquals("COMPLETED", value("SELECT status FROM cohort_archive_jobs WHERE course_cohort_id = ?",
                String.class, cohort));
    }

    private void awaitArchiveCompleted(String cohort) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            String status = value("SELECT status FROM cohort_archive_jobs WHERE course_cohort_id = ?",
                    String.class, cohort);
            if ("COMPLETED".equals(status)) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while awaiting cohort archive", exception);
            }
        }
        throw new AssertionError("Cohort archive did not complete within 20 seconds: " + cohort);
    }

    private Fixture accountWithPendingResources() {
        StudentAccountFixtures.CreatedAccount account = createAccount(locked -> {
            entityOf(locked).setTotalBalance(BALANCE);
            entityOf(locked).setCurrentLives(LIVES);
        });
        String challenge = UUID.randomUUID().toString();
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount locked = accountAccess.lockById(account.accountId());
            CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(account.accountId(),
                    account.key().studentId(), account.key().courseCohortId()),
                    new HoldOrder(UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE, HELD_COINS),
                    Instant.now().plusSeconds(300), SystemActor.systemUserId());
            coinHolds.insert(hold);
            entityOf(locked).setReservedBalance(HELD_COINS);
            lifeHolds.createLifeHold(locked, challenge);
            accountAccess.saveLocked(locked);
        });
        UUID itemId = InventoryItemFixtures.createEquipped(transactionTemplate, items, equipment, account.key(),
                UUID.randomUUID().toString());
        InventoryItemFixtures.reserve(transactionTemplate, items, account.accountId(), itemId, challenge);
        return new Fixture(account, itemId);
    }

    private String unenrolled(Fixture fixture) {
        return unenrolled(fixture, trackEvent(UUID.randomUUID().toString()));
    }

    private String unenrolled(Fixture fixture, String eventId) {
        String enrollment = value("SELECT enrollment_id FROM student_accounts WHERE id = ?", String.class,
                fixture.account().accountId().toString());
        return """
                {"event_id":"%s","event_type":"STUDENT_UNENROLLED","event_version":1,"producer":"courses",
                 "payload":{"student_id":"%s","course_cohort_id":"%s","enrollment_id":"%s",
                            "unenrolled_at":"%s"}}
                """.formatted(eventId, fixture.account().key().studentId(),
                fixture.account().key().courseCohortId(), enrollment, Instant.now());
    }

    private String archived(String cohort) {
        return """
                {"event_id":"%s","event_type":"COURSE_COHORT_ARCHIVED","event_version":1,"producer":"courses",
                 "payload":{"course_cohort_id":"%s","archived_at":"%s"}}
                """.formatted(trackEvent(UUID.randomUUID().toString()), cohort, Instant.now());
    }

    private void assertReleased(Fixture fixture, String reason) {
        String id = fixture.account().accountId().toString();
        assertEquals(Boolean.FALSE, value("SELECT is_active FROM student_accounts WHERE id = ?", Boolean.class, id));
        assertEquals(reason, value("SELECT deletion_reason FROM student_accounts WHERE id = ?", String.class, id));
        assertEquals(0, BigDecimal.ZERO.compareTo(value("SELECT reserved_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, id)));
        assertEquals(0, count("SELECT reserved_lives FROM student_accounts WHERE id = ?", id));
        assertEquals(0, BALANCE.compareTo(value("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, id)));
        assertEquals(LIVES, count("SELECT current_lives FROM student_accounts WHERE id = ?", id));
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ? AND status = 'RELEASED'"
                + " AND release_reason = 'ACCOUNT_DEACTIVATED'", id));
        assertEquals(1, count("SELECT COUNT(*) FROM life_holds WHERE account_id = ? AND status = 'RELEASED'"
                + " AND release_reason = 'ACCOUNT_DEACTIVATED'", id));
        assertEquals("AVAILABLE", value("SELECT status FROM inventory_items WHERE id = ?", String.class,
                fixture.itemId().toString()));
        assertEquals(Boolean.FALSE, value("SELECT is_active FROM inventory_items WHERE id = ?", Boolean.class,
                fixture.itemId().toString()));
        // The reserved item goes back by the deactivation, and the registry says so.
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE account_id = ?"
                + " AND item_id = ? AND transition_type = 'RELEASED'", id, fixture.itemId().toString()));
        assertEquals(2, releaseEvents(id));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", id));
        assertEquals(0, count("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?", id));
    }

    private int releaseEvents(String accountId) {
        return count("SELECT COUNT(*) FROM outbox_events WHERE event_type IN ('HOLD_RELEASED', 'LIFE_HOLD_RELEASED')"
                + " AND aggregate_id IN (SELECT id FROM coin_holds WHERE account_id = ? UNION"
                + " SELECT id FROM life_holds WHERE account_id = ?)", accountId, accountId);
    }

    private int count(String sql, Object... arguments) {
        Integer result = value(sql, Integer.class, arguments);
        return result == null ? 0 : result;
    }

    private <T> T value(String sql, Class<T> type, Object... arguments) {
        return jdbcTemplate.queryForObject(sql, type, arguments);
    }

    private record Fixture(StudentAccountFixtures.CreatedAccount account, UUID itemId) {
    }
}
