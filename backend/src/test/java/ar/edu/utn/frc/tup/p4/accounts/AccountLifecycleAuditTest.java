package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Fields of each account lifecycle audit line, as AuditLogger writes them. */
class AccountLifecycleAuditTest {
    private final AccountLifecycleAudit audit = new AccountLifecycleAudit(new AuditLogger());
    private final UUID accountId = UUID.randomUUID();
    private StudentAccount account;

    @BeforeEach
    void setUp() {
        account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(account.getEnrollmentId()).thenReturn("enrollment");
        when(account.getKey()).thenReturn(new AccountKey("student", "cohort"));
    }

    @Test
    void creationNamesCoursesAsActorAndTheEventAsReference() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            audit.created(account, "event-1", "courses", 3);

            Map<String, String> fields = single(capture, AccountLifecycleAudit.ACCOUNT_CREATED);
            assertEquals("SERVICE", fields.get("actorType"));
            assertEquals("courses", fields.get("actor"));
            assertEquals(accountId.toString(), fields.get("accountId"));
            assertEquals("event-1", fields.get("reference"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals("enrollment", fields.get("enrollmentId"));
            assertEquals("3", fields.get("initialLives"));
        }
    }

    @Test
    void reactivationAndDeactivationReferenceTheirEvent() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            audit.reactivated(account, "event-2", "courses");
            audit.deactivated(account, "event-3", "courses");

            assertEquals("event-2", single(capture, AccountLifecycleAudit.ACCOUNT_REACTIVATED).get("reference"));
            Map<String, String> deactivated = single(capture, AccountLifecycleAudit.ACCOUNT_DEACTIVATED);
            assertEquals("event-3", deactivated.get("reference"));
            assertEquals("STUDENT_UNENROLLED", deactivated.get("deletionReason"));
        }
    }

    @Test
    void archivingIsDoneBySystemAndReferencesTheCohort() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            audit.archived(account, false);
            audit.cohortArchived("cohort");

            Map<String, String> archived = single(capture, AccountLifecycleAudit.ACCOUNT_ARCHIVED);
            assertEquals("SYSTEM", archived.get("actorType"));
            assertEquals(SystemActor.systemUserId(), archived.get("actor"));
            assertEquals("cohort", archived.get("reference"));
            assertEquals("COURSE_ARCHIVED", archived.get("deletionReason"));
            assertEquals("false", archived.get("wasActive"));
            Map<String, String> cohort = single(capture, AccountLifecycleAudit.COHORT_ARCHIVED);
            assertEquals("cohort", cohort.get("reference"));
            assertEquals("-", cohort.get("accountId"));
            assertEquals("SUCCESS", cohort.get("result"));
        }
    }

    @Test
    void incompleteCohortIsRejectedWithItsReason() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            audit.cohortArchiveIncomplete("cohort", 3);

            Map<String, String> fields = single(capture, AccountLifecycleAudit.COHORT_ARCHIVED);
            assertEquals("REJECTED", fields.get("result"));
            assertEquals(AccountLifecycleAudit.ARCHIVE_INCOMPLETE, fields.get("reason"));
            assertEquals("3", fields.get("failedAccountCount"));
        }
    }

    private static Map<String, String> single(AuditLogCapture capture, String action) {
        assertEquals(1, capture.lines(action).size());
        return AuditLogCapture.fields(capture.lines(action).get(0));
    }
}
