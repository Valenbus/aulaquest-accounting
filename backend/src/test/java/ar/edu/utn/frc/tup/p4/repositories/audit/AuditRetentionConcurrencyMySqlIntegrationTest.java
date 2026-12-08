package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionParameters;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables;
import ar.edu.utn.frc.tup.p4.services.impl.audit.AuditRetentionJob;
import ar.edu.utn.frc.tup.p4.services.impl.audit.RetentionParametersClient;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.time.LocalDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

/**
 * RET-06 of docs/test-plans/11: the retention job takes no lock between instances, so two runs at once must only
 * compete for the same rows. Neither fails, nothing stays behind and no business table is touched. Backoffice is
 * the only double; {@code AuditRetentionJobTest} covers its answers.
 */
@TestPropertySource(properties = {
        "app.audit.retention.enabled=true",
        // Small batches, so both runs are really deleting at the same time.
        "app.audit.retention.batch-size=5"
})
class AuditRetentionConcurrencyMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String SYSTEM = "00000000-0000-0000-0000-000000000000";
    private static final int AUDIT_LINES = 60;
    private static final long WAIT_SECONDS = 120;

    private final String cohort = "ret-" + UUID.randomUUID().toString().substring(0, 8) + "-concurrent";
    private final String account = UUID.randomUUID().toString();

    @Autowired
    private AuditRetentionJob job;

    @Autowired
    private AuditLogger auditLogger;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private RetentionParametersClient parameters;

    @AfterEach
    void cleanUp() {
        // Fixture-only DELETEs: the job already emptied the audit rows of the account.
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            if (table.link() == AuditRetentionTables.Link.ACCOUNT_ID) {
                jdbc.update("DELETE FROM `" + table.name() + "` WHERE account_id = ?", account);
            }
        }
        jdbc.update("DELETE FROM audit_entries WHERE account_id = ?", account);
        jdbc.update("DELETE FROM student_accounts_audit WHERE id = ?", account);
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", account);
        jdbc.update("DELETE FROM cohort_archive_jobs_audit WHERE course_cohort_id = ?", cohort);
        jdbc.update("DELETE FROM cohort_archive_jobs WHERE course_cohort_id = ?", cohort);
    }

    @Test
    void twoRunsAtOnceDeleteEverythingOnceBetweenThemAndNeitherFails() throws Exception {
        when(parameters.fetch()).thenReturn(new RetentionParameters(1));
        archivedCohortWithAuditLines();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        long deleted;
        try {
            Future<Long> one = pool.submit(() -> run(go));
            Future<Long> other = pool.submit(() -> run(go));
            go.countDown();
            deleted = one.get(WAIT_SECONDS, TimeUnit.SECONDS) + other.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        assertTrue(deleted >= AUDIT_LINES, "the two runs deleted " + deleted);
        assertEquals(0, count("SELECT COUNT(*) FROM audit_entries WHERE account_id = ?"), "audit lines left");
        assertEquals(0, count("SELECT COUNT(*) FROM student_accounts_audit WHERE id = ?"), "mirror rows left");
        assertEquals(1, count("SELECT COUNT(*) FROM student_accounts WHERE id = ?"), "business rows stay");
    }

    private long run(CountDownLatch go) throws InterruptedException {
        go.await(WAIT_SECONDS, TimeUnit.SECONDS);
        return job.run();
    }

    private void archivedCohortWithAuditLines() {
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, "
                + "enrollment_id, total_balance, reserved_balance, current_lives, reserved_lives, "
                + "total_lives_lost, is_active, created_datetime, last_updated_datetime, created_user, "
                + "last_updated_user) "
                + "VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, ?, ?, 0, 0, 3, 0, 0, false, "
                + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, ?)",
                account, UUID.randomUUID().toString(), cohort, UUID.randomUUID().toString(), SYSTEM, SYSTEM);
        jdbc.update("INSERT INTO cohort_archive_jobs (id, organization_id, course_cohort_id, status, "
                + "archive_event_id, requested_datetime, completed_datetime, created_user, last_updated_user) "
                + "VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, 'COMPLETED', ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), cohort, UUID.randomUUID().toString(),
                LocalDateTime.of(2020, 1, 1, 0, 0), LocalDateTime.of(2020, 1, 2, 0, 0), SYSTEM, SYSTEM);
        for (int line = 0; line < AUDIT_LINES; line++) {
            auditLogger.recordNow(AuditEvent.of("AUDIT_RETENTION_PROBE", AuditActor.system(), AuditResult.SUCCESS)
                    .accountId(UUID.fromString(account)).build());
        }
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class, account);
    }
}
