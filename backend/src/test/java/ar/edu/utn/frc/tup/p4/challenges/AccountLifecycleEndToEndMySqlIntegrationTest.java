package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountEnrollmentConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.support.AccountInvariants;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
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
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The life cycle of accounts driven by courses.events, end to end (docs/test-plans/01 ACC-06 and 99 E2E-02,
 * E2E-03): a second enrollment of an active account, an unenrollment with everything in flight and the
 * re-enrollment that follows, and the archive of a whole cohort while other operations race it.
 * <p>E2E-03 does not repeat the restart of a pending archive job: {@code
 * partialArchiveResumesAfterRestartWithoutRepeatingCompletedAccount} already proves it.
 */
class AccountLifecycleEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    /** A MySQL lock wait only ends when innodb_lock_wait_timeout (50 s) expires. */
    private static final long WAIT_SECONDS = 120;

    // ACC-06: Courses repeats the enrollment of an active account with another event id.
    @Test
    void anotherEnrollmentOfAnActiveAccountChangesNothingAndDoesNotAskCourses() {
        String student = UUID.randomUUID().toString();
        String course = UUID.randomUUID().toString();
        Fixture account = enroll(ORG, student, course);
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        Map<String, Integer> before = outboxEventTypes(account);
        clearInvocations(lifeParameters);

        enrollThroughCourses(ORG, student, course);

        assertAll(
                () -> assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM student_accounts"
                        + " WHERE student_id = ? AND course_cohort_id = ?", Integer.class, student, course)),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "INITIAL_CREDIT")),
                () -> assertPublished(account, before, Map.of()),
                () -> verify(lifeParameters, never()).freshForCohort(anyString()));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);
    }

    // E2E-02: an unenrollment with a hold, a reserved life and a reserved item in flight, and the way back.
    @Test
    void anUnenrollmentWithEverythingInFlightReleasesItAllAndTheReenrollmentKeepsWhatTheStudentHad()
            throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "100.00");
        String bid = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "order_type": "AUCTION_BID",
                 "amount": 30.00, "ttl_seconds": 1800}
                """.formatted(account.student(), account.course(), bid));
        UUID item = buyAndEquipShield(account, ORG, "10.00", 1);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        assertAll("in flight",
                () -> assertEquals("RESERVED", itemStatus(item)),
                () -> assertEquals(1, intColumn(account, "reserved_lives")),
                () -> assertEquals(0, new BigDecimal("30.00").compareTo(reservedBalance(account))));
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        Map<String, Integer> before = outboxEventTypes(account);

        unenroll(ORG, account);

        assertAll("the unenrollment releases everything and writes no ledger entry",
                () -> assertEquals(Boolean.FALSE, jdbcTemplate.queryForObject("SELECT is_active FROM"
                        + " student_accounts WHERE id = ?", Boolean.class, account.id().toString())),
                () -> assertEquals("STUDENT_UNENROLLED", jdbcTemplate.queryForObject("SELECT deletion_reason FROM"
                        + " student_accounts WHERE id = ?", String.class, account.id().toString())),
                () -> assertEquals(0, reservedBalance(account).signum()),
                () -> assertEquals(0, intColumn(account, "reserved_lives")),
                () -> assertBalance(account, "90.00"),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals("AVAILABLE", itemStatus(item)),
                () -> assertEquals("RELEASED", holdStatus(account, attempt)),
                () -> assertPublished(account, before, Map.of("HOLD_RELEASED", 1, "LIFE_HOLD_RELEASED", 1)));
        JsonNode released = outboxPayload(account, "HOLD_RELEASED");
        assertAll(
                () -> assertEquals("ACCOUNT_DEACTIVATED", released.path("release_reason").asText()),
                () -> assertTrue(released.path("correlation_id").isNull(), "no command asked for it"));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);

        // What arrives later for the inactive account is rejected, never applied.
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", item));
        assertEquals("ACCOUNT_INACTIVE", rejectionReason(account, attempt));
        dispatch(ACCOUNTING_EVENTS, "HOLD_CONFIRM_REQUESTED", MARKET, account,
                "{\"hold_id\": \"" + holdOf(bid) + "\"}");
        assertEquals("INVALID_HOLD_STATE", outboxPayload(account, "HOLD_REJECTED").path("reason").asText());
        mvc.perform(asStudent(get(API + "/courses/{c}/accounts/me", account.course()), account.student(), ORG))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);

        // Re-enrollment: the same account comes back as it was, without new lives and without asking Courses.
        clearInvocations(lifeParameters);
        enrollThroughCourses(ORG, account.student(), account.course());
        assertAll("re-enrollment",
                () -> assertEquals(Boolean.TRUE, jdbcTemplate.queryForObject("SELECT is_active FROM"
                        + " student_accounts WHERE id = ?", Boolean.class, account.id().toString())),
                () -> assertEquals(null, jdbcTemplate.queryForObject("SELECT deletion_reason FROM"
                        + " student_accounts WHERE id = ?", String.class, account.id().toString())),
                () -> assertBalance(account, "90.00"),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "INITIAL_CREDIT")),
                () -> assertEquals("AVAILABLE", itemStatus(item)),
                () -> verify(lifeParameters, never()).freshForCohort(anyString()));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);
    }

    // E2E-03: a cohort of 120 is archived while holds are asked for in it and purchases go on in another one.
    @Test
    void aCohortArchivedWhileOperationsRaceItEndsWithNoReservationAndNeverTouchesAnotherCohort() throws Exception {
        String archived = UUID.randomUUID().toString();
        String untouched = UUID.randomUUID().toString();
        List<Fixture> cohort = new ArrayList<>();
        for (int index = 0; index < 120; index++) {
            cohort.add(enroll(ORG, UUID.randomUUID().toString(), archived));
        }
        List<Fixture> bidders = cohort.subList(0, 20);
        for (Fixture bidder : bidders.subList(0, 10)) {
            credit(bidder, "50.00");
            dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, bidder, holdCreate(bidder,
                    UUID.randomUUID().toString(), "20.00"));
        }
        for (Fixture bidder : bidders.subList(10, 20)) {
            credit(bidder, "50.00");
        }
        List<Fixture> others = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            Fixture other = enroll(ORG, UUID.randomUUID().toString(), untouched);
            credit(other, "50.00");
            others.add(other);
        }
        // The racing commands, with their event ids tracked here: the tracker is not thread-safe.
        List<String[]> racingHolds = new ArrayList<>();
        for (Fixture bidder : bidders.subList(10, 20)) {
            racingHolds.add(new String[] {trackEvent(UUID.randomUUID().toString()), UUID.randomUUID().toString()});
        }
        List<String[]> purchases = new ArrayList<>();
        for (int index = 0; index < others.size(); index++) {
            purchases.add(new String[] {trackEvent(UUID.randomUUID().toString()), UUID.randomUUID().toString()});
        }

        ExecutorService pool = Executors.newFixedThreadPool(3, TestOrganizations.TEST_ORGANIZATION_THREADS);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<?> archiving = pool.submit(() -> {
                await(go);
                archive(ORG, archived);
            });
            Future<?> holding = pool.submit(() -> {
                await(go);
                for (int index = 0; index < 10; index++) {
                    Fixture bidder = bidders.get(10 + index);
                    deliver(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, bidder,
                            holdCreate(bidder, racingHolds.get(index)[1], "20.00"), racingHolds.get(index)[0]);
                }
            });
            Future<?> buying = pool.submit(() -> {
                await(go);
                for (int index = 0; index < others.size(); index++) {
                    Fixture other = others.get(index);
                    deliver(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, other,
                            holdCreate(other, purchases.get(index)[1], "15.00"), purchases.get(index)[0]);
                }
            });
            go.countDown();
            archiving.get(WAIT_SECONDS, TimeUnit.SECONDS);
            holding.get(WAIT_SECONDS, TimeUnit.SECONDS);
            buying.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        awaitArchiveCompleted(archived);

        assertAll("the archived cohort",
                () -> assertEquals(120, count("SELECT COUNT(*) FROM student_accounts WHERE course_cohort_id = ?"
                        + " AND is_active = false AND deletion_reason = 'COURSE_ARCHIVED'", archived)),
                () -> assertEquals(0, count("SELECT COUNT(*) FROM coin_holds h JOIN student_accounts s"
                        + " ON s.id = h.account_id WHERE s.course_cohort_id = ? AND h.status = 'PENDING'", archived),
                        "a hold created before its account was archived was released, one asked after was refused"),
                () -> assertEquals(0, count("SELECT COUNT(*) FROM student_accounts WHERE course_cohort_id = ?"
                        + " AND (reserved_balance <> 0 OR reserved_lives <> 0)", archived)),
                () -> assertEquals("COMPLETED", jdbcTemplate.queryForObject("SELECT status FROM cohort_archive_jobs"
                        + " WHERE course_cohort_id = ?", String.class, archived)));
        // A snapshot taken now checks no delta: only the invariants that hold on their own (reservations equal
        // the PENDING holds, bounds, untouched ledgers, items, organization).
        for (Fixture bidder : bidders) {
            AccountInvariants.assertHoldSince(jdbcTemplate, AccountInvariants.snapshot(jdbcTemplate, bidder.id()));
        }
        assertAll("the other cohort",
                () -> assertEquals(5, count("SELECT COUNT(*) FROM student_accounts WHERE course_cohort_id = ?"
                        + " AND is_active = true", untouched)),
                () -> assertEquals(5, count("SELECT COUNT(*) FROM coin_holds h JOIN student_accounts s"
                        + " ON s.id = h.account_id WHERE s.course_cohort_id = ? AND h.status = 'PENDING'", untouched)));

        // The cohort is closed for good: a new enrollment in it is a definitive rejection (B18: the message goes
        // to the DLT on the first attempt, counted as rejected).
        RejectedInboundEventException refused = assertThrows(RejectedInboundEventException.class,
                () -> enrollThroughCourses(ORG, UUID.randomUUID().toString(), archived));
        assertEquals("COHORT_ARCHIVED", refused.getRejection());
        assertInstanceOf(AccountArchivedException.class, refused.getCause());
    }

    // ACC-11: the same pair with another enrollment id is a conflict, at the level of the service.
    @Test
    void anEnrollmentOfAnActiveAccountWithAnotherEnrollmentIdIsAConflictAndChangesNothing() {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        Map<String, Object> before = accountState(account);
        Map<String, Integer> published = outboxEventTypes(account);
        StudentEnrolledEvent other = new StudentEnrolledEvent(trackEvent(UUID.randomUUID().toString()),
                "STUDENT_ENROLLED", new AccountKey(account.student(), account.course()),
                UUID.randomUUID().toString(), COURSES, "ROSTER_VALIDATED", Instant.now());

        assertThrows(AccountEnrollmentConflictException.class, () -> accountLifecycle.enroll(other));

        assertEquals(before, accountState(account));
        assertPublished(account, published, Map.of());
        assertFalse(isRegistered(other.eventId()), "the rollback also undoes the claim of the event");
        AccountInvariants.assertHoldSince(jdbcTemplate, start);
    }

    // ACC-33: an unenrolled account reactivates with the new enrollment id, and an old unenrollment redelivered
    // after that no longer matches: it is a conflict, which ends in the DLT of courses.events.
    @Test
    void aReenrollmentWithAnotherEnrollmentIdReactivatesWithItAndAnOldUnenrollmentIsAConflict() {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        AccountKey key = new AccountKey(account.student(), account.course());
        String oldEnrollment = jdbcTemplate.queryForObject("SELECT enrollment_id FROM student_accounts WHERE id = ?",
                String.class, account.id().toString());
        unenroll(ORG, account);
        String newEnrollment = UUID.randomUUID().toString();

        assertEquals(AccountLifecycleResult.REACTIVATED, accountLifecycle.enroll(new StudentEnrolledEvent(
                trackEvent(UUID.randomUUID().toString()), "STUDENT_ENROLLED", key, newEnrollment, COURSES,
                "ROSTER_VALIDATED", Instant.now())));

        Map<String, Object> reactivated = jdbcTemplate.queryForMap(
                "SELECT enrollment_id, is_active FROM student_accounts WHERE id = ?", account.id().toString());
        assertEquals(newEnrollment, reactivated.get("enrollment_id"));
        assertEquals(Boolean.TRUE, reactivated.get("is_active"));

        Map<String, Object> before = accountState(account);
        assertThrows(AccountEnrollmentConflictException.class, () -> accountLifecycle.unenroll(
                new StudentUnenrolledEvent(trackEvent(UUID.randomUUID().toString()), "STUDENT_UNENROLLED", key,
                        oldEnrollment, COURSES, Instant.now())));
        assertEquals(before, accountState(account));
    }

    // ACC-22: Courses repeats the unenrollment with another event id (ALREADY_INACTIVE).
    @Test
    void anotherUnenrollmentOfAnInactiveAccountChangesNothing() {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        unenroll(ORG, account);
        Map<String, Object> afterFirst = accountState(account);
        Map<String, Integer> before = outboxEventTypes(account);

        unenroll(ORG, account);

        assertEquals(afterFirst, accountState(account));
        assertPublished(account, before, Map.of());
    }

    // ACC-42: the same archive redelivered (ALREADY_PROCESSED) and another one of the cohort (ALREADY_COMPLETED).
    @Test
    void aRedeliveredArchiveAndAnotherArchiveOfTheSameCohortLeaveOneCompletedJob() {
        String course = UUID.randomUUID().toString();
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), course);
        String eventId = trackEvent(UUID.randomUUID().toString());
        archive(ORG, course, eventId);
        awaitArchiveCompleted(course);
        Map<String, Object> archivedAccount = accountState(account);
        List<Map<String, Object>> jobs = archiveJobs(course);

        archive(ORG, course, eventId);
        archive(ORG, course);

        assertAll(
                () -> assertEquals(1, jobs.size()),
                () -> assertEquals("COMPLETED", jobs.get(0).get("status")),
                () -> assertEquals(jobs, archiveJobs(course), "one job, as it was"),
                () -> assertEquals(archivedAccount, accountState(account), "the account is not archived twice"));
    }

    // ---- helpers ---------------------------------------------------------------------------

    private BigDecimal reservedBalance(Fixture account) {
        return jdbcTemplate.queryForObject("SELECT reserved_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, account.id().toString());
    }

    private Map<String, Object> accountState(Fixture account) {
        return jdbcTemplate.queryForMap("SELECT is_active, deletion_reason, deleted_datetime, last_updated_datetime"
                + " FROM student_accounts WHERE id = ?", account.id().toString());
    }

    private List<Map<String, Object>> archiveJobs(String course) {
        return jdbcTemplate.queryForList("SELECT id, status, completed_datetime FROM cohort_archive_jobs"
                + " WHERE course_cohort_id = ?", course);
    }

    private void awaitArchiveCompleted(String course) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            List<Map<String, Object>> jobs = archiveJobs(course);
            if (jobs.size() == 1 && "COMPLETED".equals(jobs.get(0).get("status"))) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while awaiting cohort archive", exception);
            }
        }
        throw new AssertionError("Cohort archive did not complete within the test deadline: " + course);
    }

    private int count(String sql, Object... args) {
        return jdbcTemplate.queryForObject(sql, Integer.class, args);
    }

    private static void await(CountDownLatch go) {
        try {
            go.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
