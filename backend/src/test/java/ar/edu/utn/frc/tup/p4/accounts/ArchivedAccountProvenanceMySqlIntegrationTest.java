package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the production audit triggers and the archived account provenance query. */
class ArchivedAccountProvenanceMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private final List<UUID> accountIds = new ArrayList<>();

    @Autowired
    private StudentAccountRepository accounts;

    @Autowired
    private JdbcTemplate jdbc;

    @AfterEach
    void cleanFixtures() {
        for (UUID accountId : accountIds) {
            jdbc.update("delete from student_accounts_audit where id = ?", accountId.toString());
            jdbc.update("delete from student_accounts where id = ?", accountId.toString());
        }
        accountIds.clear();
    }

    @Test
    void onlyAccountsActiveImmediatelyBeforeArchivalProveHistoricalParticipation() {
        UUID enrolledAtArchive = insertAccount();
        UUID unenrolledBeforeArchive = insertAccount();

        archive(enrolledAtArchive);
        deactivate(unenrolledBeforeArchive, "STUDENT_UNENROLLED");
        archive(unenrolledBeforeArchive);

        assertTrue(accounts.wasActiveWhenArchived(enrolledAtArchive));
        assertFalse(accounts.wasActiveWhenArchived(unenrolledBeforeArchive));
    }

    @Test
    void missingPrearchiveAuditStateDeniesHistoricalAccess() {
        UUID accountId = insertAccount();
        archive(accountId);
        jdbc.update("delete from student_accounts_audit where id = ? and deletion_reason is null",
                accountId.toString());

        assertFalse(accounts.wasActiveWhenArchived(accountId));
    }

    private UUID insertAccount() {
        UUID accountId = UUID.randomUUID();
        String sql = "insert into student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id, "
                + "created_user, last_updated_user) values (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, ?, ?, ?, ?)";
        jdbc.update(sql, accountId.toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        accountIds.add(accountId);
        return accountId;
    }

    private void archive(UUID accountId) {
        deactivate(accountId, "COURSE_ARCHIVED");
    }

    private void deactivate(UUID accountId, String reason) {
        jdbc.update("update student_accounts set is_active = 0, deletion_reason = ?, "
                + "deleted_datetime = current_timestamp(6) where id = ?", reason, accountId.toString());
    }
}
