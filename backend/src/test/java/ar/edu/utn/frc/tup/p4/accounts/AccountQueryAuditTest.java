package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryAudit;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Fields of the ACCOUNT_QUERY audit line, as AuditLogger writes them. */
class AccountQueryAuditTest {
    private final AccountQueryAudit audit = new AccountQueryAudit(new AuditLogger());
    private final AccountKey key = new AccountKey("student", "cohort");

    @Test
    void successNamesThePersonWithTheirStaffRole() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            audit.succeeded(new AuthenticatedActor("professor-id", Set.of("PROFESSOR")), key);

            Map<String, String> fields = single(capture);
            assertEquals("USER", fields.get("actorType"));
            assertEquals("professor-id", fields.get("actor"));
            assertEquals("PROFESSOR", fields.get("role"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals("-", fields.get("reason"));
            assertEquals("student", fields.get("studentId"));
            assertEquals("cohort", fields.get("courseCohortId"));
        }
    }

    @Test
    void adminIsReportedBeforeOtherRoles() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            audit.succeeded(new AuthenticatedActor("admin-id", Set.of("GESTOR", "ADMIN")), key);

            assertEquals("ADMIN", single(capture).get("role"));
        }
    }

    @Test
    void rejectionCarriesItsReason() {
        try (AuditLogCapture capture = AuditLogCapture.start()) {
            audit.rejected(new AuthenticatedActor("gestor-id", Set.of("GESTOR")), key,
                    AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE);

            Map<String, String> fields = single(capture);
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("DEPENDENCY_UNAVAILABLE", fields.get("reason"));
            assertEquals("GESTOR", fields.get("role"));
        }
    }

    private static Map<String, String> single(AuditLogCapture capture) {
        assertEquals(1, capture.lines(AccountQueryAudit.ACCOUNT_QUERY).size());
        return AuditLogCapture.fields(capture.lines(AccountQueryAudit.ACCOUNT_QUERY).get(0));
    }
}
