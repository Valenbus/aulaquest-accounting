package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeSettlementEntity;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadyAbortedException;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.AttemptAlreadySettledException;
import ar.edu.utn.frc.tup.p4.repositories.challenges.ChallengeSettlementRepository;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.IllegalTransactionStateException;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The registry of closures against MySQL: the unique key, the foreign key and the CHECK of
 * challenge_settlements, the audit trigger of an append-only table, the locking read of the first
 * closure and the service that rejects a second one. None of it exists in H2.
 */
class ChallengeSettlementRepositoryMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String COUNT_ROWS =
            "SELECT COUNT(*) FROM challenge_settlements WHERE account_id = ? AND challenge_id = ?";
    private static final String COUNT_AUDIT_ROWS =
            "SELECT COUNT(*) FROM challenge_settlements_audit WHERE account_id = ? AND challenge_id = ?";
    private static final String INSERT_RAW = "INSERT INTO challenge_settlements (id, account_id, challenge_id,"
            + " closure_type, challenge_type, verdict, event_id, created_user, last_updated_user)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";

    @Autowired
    private ChallengeSettlementRepository repository;

    @Autowired
    private ChallengeSettlementService service;

    @Override
    protected void deleteDomainData(UUID accountId) {
        jdbcTemplate.update("DELETE FROM challenge_settlements WHERE account_id = ?", accountId.toString());
    }

    @Test
    void aDuplicateOfTheSameAccountAndAttemptInsertsNothingAndKeepsTheFirstRow() {
        UUID account = newAccount();
        String attempt = id();
        String firstEvent = id();

        assertEquals(1, register(completed(account, attempt, firstEvent)));
        assertEquals(0, register(aborted(account, attempt, id())));

        assertEquals(1, rows(account, attempt));
        Map<String, Object> row = row(account, attempt);
        assertEquals("COMPLETED", row.get("closure_type"));
        assertEquals("NORMAL", row.get("challenge_type"));
        assertEquals("APPROVED", row.get("verdict"));
        assertEquals(firstEvent, row.get("event_id"));
        assertEquals(SystemActor.SYSTEM_USER_ID, row.get("created_user"));
        assertEquals(SystemActor.SYSTEM_USER_ID, row.get("last_updated_user"));
    }

    @Test
    void theSameAttemptInAnotherAccountIsAnotherRow() {
        String attempt = id();
        UUID first = newAccount();
        UUID second = newAccount();

        assertEquals(1, register(completed(first, attempt, id())));
        assertEquals(1, register(completed(second, attempt, id())));

        assertEquals(1, rows(first, attempt));
        assertEquals(1, rows(second, attempt));
    }

    @Test
    void anAbortIsStoredWithoutChallengeTypeNorVerdict() {
        UUID account = newAccount();
        String attempt = id();

        assertEquals(1, register(aborted(account, attempt, id())));

        Map<String, Object> row = row(account, attempt);
        assertEquals("ABORTED", row.get("closure_type"));
        assertNull(row.get("challenge_type"));
        assertNull(row.get("verdict"));
    }

    @Test
    void theForeignKeyRejectsARowForAnAccountThatDoesNotExist() {
        assertThrows(DataIntegrityViolationException.class,
                () -> register(completed(UUID.randomUUID(), id(), id())));
    }

    @Test
    void theCheckRejectsAnAbortWithAChallengeTypeAndACompletedClosureWithoutVerdict() {
        UUID account = newAccount();
        String attempt = id();

        assertThrows(DataAccessException.class, () -> insertRaw(account, attempt, "ABORTED", "NORMAL", null));
        assertThrows(DataAccessException.class, () -> insertRaw(account, attempt, "COMPLETED", "NORMAL", null));
        assertThrows(DataAccessException.class, () -> insertRaw(account, attempt, "COMPLETED", null, "APPROVED"));
        assertEquals(0, rows(account, attempt));
    }

    @Test
    void theInsertTriggerCopiesTheWholeRowToTheAuditTable() {
        UUID account = newAccount();
        String attempt = id();
        String event = id();
        register(completed(account, attempt, event));

        Map<String, Object> audit = jdbcTemplate.queryForMap("SELECT * FROM challenge_settlements_audit"
                + " WHERE account_id = ? AND challenge_id = ?", account.toString(), attempt);
        Map<String, Object> row = row(account, attempt);
        for (String column : row.keySet()) {
            assertEquals(row.get(column), audit.get(column), column);
        }
        assertEquals(event, audit.get("event_id"));
    }

    @Test
    void aDuplicateInsertLeavesNoNewAuditRow() {
        UUID account = newAccount();
        String attempt = id();
        register(completed(account, attempt, id()));

        // Its own committed transaction: in the real flow a duplicate always rolls back.
        assertEquals(0, register(aborted(account, attempt, id())));

        assertEquals(1, rows(account, attempt));
        assertEquals(1, jdbcTemplate.queryForObject(COUNT_AUDIT_ROWS, Integer.class, account.toString(), attempt));
        assertEquals("COMPLETED", row(account, attempt).get("closure_type"));
    }

    @Test
    void theLockedReadReturnsHowTheAttemptWasClosedOrNothing() {
        UUID account = newAccount();
        String settled = id();
        String aborted = id();
        register(completed(account, settled, id()));
        register(aborted(account, aborted, id()));

        assertEquals(Optional.of(ChallengeClosureType.COMPLETED), lockClosureType(account, settled));
        assertEquals(Optional.of(ChallengeClosureType.ABORTED), lockClosureType(account, aborted));
        assertEquals(Optional.empty(), lockClosureType(account, id()));
    }

    @Test
    void outsideATransactionTheRegistryFails() {
        UUID account = newAccount();

        assertThrows(IllegalTransactionStateException.class,
                () -> repository.registerIfAbsent(completed(account, id(), id())));
        assertThrows(IllegalTransactionStateException.class, () -> repository.lockClosureType(account, id()));
        assertThrows(IllegalTransactionStateException.class,
                () -> service.registerAborted(account, id(), id()));
    }

    @Test
    void requireNotClosedNeedsATransaction() {
        UUID account = newAccount();

        assertThrows(IllegalTransactionStateException.class, () -> service.requireNotClosed(account, id()));
    }

    @Test
    void requireNotClosedRejectsAccordingToHowTheFirstClosureEndedAndNeverWrites() {
        UUID account = newAccount();
        String settled = id();
        String aborted = id();
        String open = id();
        transactionTemplate.executeWithoutResult(status -> service.registerCompleted(account, settled,
                ChallengeType.NORMAL, AttemptStatus.APPROVED, id()));
        transactionTemplate.executeWithoutResult(status -> service.registerAborted(account, aborted, id()));

        assertThrows(AttemptAlreadySettledException.class, () -> transactionTemplate.executeWithoutResult(
                status -> service.requireNotClosed(account, settled)));
        assertThrows(AttemptAlreadyAbortedException.class, () -> transactionTemplate.executeWithoutResult(
                status -> service.requireNotClosed(account, aborted)));
        transactionTemplate.executeWithoutResult(status -> service.requireNotClosed(account, open));

        assertEquals(0, rows(account, open), "an attempt without a closure is not written by the read");
        assertEquals(1, rows(account, settled));
        assertEquals(1, rows(account, aborted));
    }

    @Test
    void theServiceRejectsASecondClosureAccordingToHowTheFirstOneEnded() {
        UUID account = newAccount();
        String settled = id();
        String aborted = id();
        transactionTemplate.executeWithoutResult(status -> service.registerCompleted(account, settled,
                ChallengeType.LIVES, AttemptStatus.DISAPPROVE, id()));
        transactionTemplate.executeWithoutResult(status -> service.registerAborted(account, aborted, id()));

        assertThrows(AttemptAlreadySettledException.class, () -> transactionTemplate.executeWithoutResult(
                status -> service.registerAborted(account, settled, id())));
        assertThrows(AttemptAlreadyAbortedException.class, () -> transactionTemplate.executeWithoutResult(
                status -> service.registerCompleted(account, aborted, ChallengeType.NORMAL,
                        AttemptStatus.APPROVED, id())));

        assertEquals("COMPLETED", row(account, settled).get("closure_type"));
        assertEquals("LIVES", row(account, settled).get("challenge_type"));
        assertEquals("ABORTED", row(account, aborted).get("closure_type"));
    }

    private UUID newAccount() {
        return createAccount(id(), id());
    }

    private int register(ChallengeSettlementEntity settlement) {
        return transactionTemplate.execute(status -> repository.registerIfAbsent(settlement));
    }

    private Optional<ChallengeClosureType> lockClosureType(UUID account, String attempt) {
        return transactionTemplate.execute(status -> repository.lockClosureType(account, attempt));
    }

    private void insertRaw(UUID account, String attempt, String closureType, String challengeType, String verdict) {
        jdbcTemplate.update(INSERT_RAW, id(), account.toString(), attempt, closureType, challengeType, verdict, id(),
                SystemActor.SYSTEM_USER_ID, SystemActor.SYSTEM_USER_ID);
    }

    private int rows(UUID account, String attempt) {
        return jdbcTemplate.queryForObject(COUNT_ROWS, Integer.class, account.toString(), attempt);
    }

    private Map<String, Object> row(UUID account, String attempt) {
        return jdbcTemplate.queryForMap("SELECT * FROM challenge_settlements WHERE account_id = ? AND challenge_id = ?",
                account.toString(), attempt);
    }

    private static ChallengeSettlementEntity completed(UUID account, String attempt, String event) {
        return ChallengeSettlementEntity.completed(UUID.randomUUID(), account, attempt, ChallengeType.NORMAL,
                AttemptStatus.APPROVED, event);
    }

    private static ChallengeSettlementEntity aborted(UUID account, String attempt, String event) {
        return ChallengeSettlementEntity.aborted(UUID.randomUUID(), account, attempt, event);
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }
}
