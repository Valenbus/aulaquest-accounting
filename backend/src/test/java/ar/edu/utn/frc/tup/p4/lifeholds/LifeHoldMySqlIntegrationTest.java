package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * life_holds against real MySQL 8, migrated by Flyway from db/migration.
 * The context starts with ddl-auto=validate against the real V6 schema, and every
 * status and release reason round-trips through the native ENUM columns, FK, UNIQUE
 * and CHECK constraints. The H2 tests cannot prove that.
 * The MySQL container is shared: each test deletes the rows it created.
 */
class LifeHoldMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private LifeHoldRepository repository;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> createdAccounts = new ArrayList<>();

    /** Fixture-only DELETE: the application never deletes holds nor accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM life_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
    }

    @Test
    void pendingHoldRoundTripsWithItsNativeEnumStatus() {
        UUID account = account();
        String challenge = id();
        LifeHoldEntity created = insert(LifeHoldEntity.open(UUID.randomUUID(), account, id(), id(),
                challenge, USER));

        LifeHoldEntity read = repository.findByAccountAndChallenge(account, challenge).orElseThrow();
        assertEquals(created.getId(), read.getId());
        assertEquals(LifeHoldStatus.PENDING, read.getStatus());
        assertNull(read.getReleaseReason());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM life_holds WHERE id = ?",
                String.class, created.getId().toString()));
    }

    @ParameterizedTest
    @EnumSource(LifeHoldReleaseReason.class)
    void everyReleaseReasonIsAcceptedByTheNativeEnum(LifeHoldReleaseReason reason) {
        UUID account = account();
        String challenge = id();
        insert(hold(account, challenge));

        transaction.executeWithoutResult(status -> repository.lockByAccountAndChallenge(account, challenge)
                .orElseThrow().release(reason, USER));

        LifeHoldEntity read = repository.findByAccountAndChallenge(account, challenge).orElseThrow();
        assertEquals(LifeHoldStatus.RELEASED, read.getStatus());
        assertEquals(reason, read.getReleaseReason());
    }

    @Test
    void committedHoldIsStoredWithoutReleaseReason() {
        UUID account = account();
        String challenge = id();
        insert(hold(account, challenge));

        transaction.executeWithoutResult(status -> repository.lockByAccountAndChallenge(account, challenge)
                .orElseThrow().commit(USER));

        LifeHoldEntity read = repository.findByAccountAndChallenge(account, challenge).orElseThrow();
        assertEquals(LifeHoldStatus.COMMITTED, read.getStatus());
        assertNull(read.getReleaseReason());
    }

    @Test
    void uniqueKeyAllowsOneHoldPerAccountAndChallengeForever() {
        UUID account = account();
        String challenge = id();
        insert(hold(account, challenge));
        transaction.executeWithoutResult(status -> repository.lockByAccountAndChallenge(account, challenge)
                .orElseThrow().release(LifeHoldReleaseReason.CHALLENGE_ABORTED, USER));

        assertThrows(DataIntegrityViolationException.class, () -> insert(hold(account, challenge)));
    }

    @Test
    void foreignKeyRejectsAHoldWithoutAccount() {
        assertThrows(DataIntegrityViolationException.class, () -> insert(hold(UUID.randomUUID(), id())));
    }

    @Test
    void checksRejectAReleaseReasonThatDoesNotMatchTheStatusOrAnUnknownValue() {
        UUID account = account();
        String id = insert(hold(account, id())).getId().toString();

        assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE life_holds SET status = 'RELEASED' WHERE id = ?", id));
        assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE life_holds SET release_reason = 'CHALLENGE_ABORTED' WHERE id = ?", id));
        assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE life_holds SET quantity = 2 WHERE id = ?", id));
        assertThrows(DataAccessException.class,
                () -> jdbc.update("UPDATE life_holds SET status = 'DELETED' WHERE id = ?", id));
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM life_holds WHERE id = ?",
                String.class, id));
    }

    @Test
    void theTablesHaveNoExpirationAndRejectTheRetiredReasons() {
        UUID account = account();
        String challenge = id();
        String id = insert(hold(account, challenge)).getId().toString();
        transaction.executeWithoutResult(status -> repository.lockByAccountAndChallenge(account, challenge)
                .orElseThrow().release(LifeHoldReleaseReason.CHALLENGE_ABORTED, USER));

        for (String retired : List.of("TTL_EXPIRED", "CHALLENGE_CANCELLED")) {
            assertThrows(DataAccessException.class,
                    () -> jdbc.update("UPDATE life_holds SET release_reason = ? WHERE id = ?", retired, id));
            assertThrows(DataAccessException.class,
                    () -> jdbc.update("UPDATE life_holds_audit SET release_reason = ? WHERE id = ?", retired, id));
        }
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS"
                + " WHERE TABLE_SCHEMA = DATABASE() AND COLUMN_NAME = 'expires_at'"
                + " AND TABLE_NAME IN ('life_holds', 'life_holds_audit')", Integer.class));
        assertEquals("CHALLENGE_ABORTED", jdbc.queryForObject("SELECT release_reason FROM life_holds_audit"
                + " WHERE id = ? ORDER BY version DESC LIMIT 1", String.class, id));
    }

    @Test
    void lockPendingByAccountReturnsOnlyPendingHoldsOfThatAccount() {
        UUID account = account();
        LifeHoldEntity pending = insert(hold(account, id()));
        String resolved = id();
        insert(hold(account, resolved));
        insert(hold(account(), id()));
        transaction.executeWithoutResult(status -> repository.lockByAccountAndChallenge(account, resolved)
                .orElseThrow().commit(USER));

        List<LifeHoldEntity> locked = transaction.execute(status -> repository.lockPendingByAccount(account));

        assertEquals(1, locked.size());
        assertEquals(pending.getId(), locked.get(0).getId());
        assertTrue(locked.get(0).isPending());
    }

    private LifeHoldEntity insert(LifeHoldEntity hold) {
        transaction.executeWithoutResult(status -> repository.insert(hold));
        return hold;
    }

    private UUID account() {
        UUID account = UUID.randomUUID();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " created_user, last_updated_user) VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, ?, ?, ?, ?)",
                account.toString(), id(), id(), id(), USER, USER);
        createdAccounts.add(account);
        return account;
    }

    private static LifeHoldEntity hold(UUID account, String challenge) {
        return LifeHoldEntity.open(UUID.randomUUID(), account, id(), id(), challenge, USER);
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
