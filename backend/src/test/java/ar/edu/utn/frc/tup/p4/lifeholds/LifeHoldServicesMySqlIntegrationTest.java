package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeResolution;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

/**
 * Life hold services against real MySQL 8, with the module turned on.
 * Proves the wiring of LifeHoldsConfiguration and that every change of an
 * operation commits or rolls back together with the account row.
 * The MySQL container is shared: each test deletes the rows it created.
 * Person 5's inventory writer has no real account port yet, so its service
 * is a mock here.
 */
@TestPropertySource(properties = {"app.lifeholds.enabled=true", "app.lives.writer.enabled=true"})
class LifeHoldServicesMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private LifeHoldTransactionService service;

    @Autowired
    private AccountLifeReservationsPort deactivation;

    @MockitoBean
    private InventoryItemService inventory;

    /** Spy over person 3's real writer, to make it fail inside the liquidation. */
    @MockitoSpyBean
    private LivesLedgerWriteService livesLedger;

    @Autowired
    private AccountAccessService accounts;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> createdAccounts = new ArrayList<>();

    /** Fixture-only DELETE: the application never deletes holds nor accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'LIFE_HOLD' AND aggregate_id IN"
                    + " (SELECT id FROM life_holds WHERE account_id = ?)", account.toString());
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id = ?", account.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM lives_ledgers WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM life_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
    }

    @Test
    void createLifeHoldPersistsThePendingHoldAndTheReservedLife() {
        Fixture account = account(3, true);

        LifeHoldEntity hold = transaction.execute(status ->
                openHold(account, "chl-1"));

        assertEquals(LifeHoldStatus.PENDING.name(), jdbc.queryForObject(
                "SELECT status FROM life_holds WHERE id = ?", String.class, hold.getId().toString()));
        assertEquals(1, reservedLives(account.id()));
        assertEquals(3, currentLives(account.id()));
    }

    @Test
    void createLifeHoldRollsBackWithTheCallerTransaction() {
        Fixture account = account(3, true);

        transaction.executeWithoutResult(status -> {
            openHold(account, "chl-1");
            status.setRollbackOnly();
        });

        assertEquals(0, holdCount(account.id()));
        assertEquals(0, reservedLives(account.id()));
    }

    @Test
    void createLifeHoldRejectsTheSecondHoldAndTheMissingLifeWithoutWriting() {
        Fixture account = account(1, true);
        transaction.executeWithoutResult(status ->
                openHold(account, "chl-1"));

        assertThrows(LifeHoldAlreadyExistsException.class, () -> transaction.executeWithoutResult(status ->
                openHold(account, "chl-1")));
        assertThrows(InsufficientLivesException.class, () -> transaction.executeWithoutResult(status ->
                openHold(account, "chl-2")));

        assertEquals(1, holdCount(account.id()));
        assertEquals(1, reservedLives(account.id()));
    }

    @Test
    void deactivationReleasesEveryPendingHoldAndWritesOneEventEach() {
        Fixture account = account(3, true);
        LifeHoldEntity first = transaction.execute(status ->
                openHold(account, "chl-1"));
        transaction.executeWithoutResult(status ->
                openHold(account, "chl-2"));

        transaction.executeWithoutResult(status -> {
            StudentAccount locked = accounts.lockById(account.id());
            deactivation.releaseForDeactivation(locked, AccountDeactivationContext.archived());
            accounts.saveLocked(locked);
        });

        assertEquals(0, reservedLives(account.id()));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ?"
                + " AND status = 'RELEASED' AND release_reason = 'ACCOUNT_DEACTIVATED'", Integer.class,
                account.id().toString()));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'LIFE_HOLD'"
                + " AND event_type = 'LIFE_HOLD_RELEASED' AND aggregate_id IN"
                + " (SELECT id FROM life_holds WHERE account_id = ?)", Integer.class, account.id().toString()));
        assertEquals(account.student() + ":" + account.course(), jdbc.queryForObject(
                "SELECT partition_key FROM outbox_events WHERE aggregate_id = ?", String.class,
                first.getId().toString()));
    }

    @Test
    void aFailedChallengeCommitsTheHoldTakesTheLifeAndWritesTheDeductTogether() throws Exception {
        Fixture account = account(3, true);
        LifeHoldEntity hold = transaction.execute(status ->
                openHold(account, "chl-1"));

        transaction.executeWithoutResult(status -> service.resolveLifeHold("evt-1", account.id(), "chl-1",
                LifeResolution.CHALLENGE_FAILED));

        assertEquals(LifeHoldStatus.COMMITTED.name(), jdbc.queryForObject(
                "SELECT status FROM life_holds WHERE id = ?", String.class, hold.getId().toString()));
        assertEquals(0, reservedLives(account.id()));
        assertEquals(2, currentLives(account.id()));
        assertEquals(1, jdbc.queryForObject("SELECT total_lives_lost FROM student_accounts WHERE id = ?",
                Integer.class, account.id().toString()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'CHALLENGE_DEDUCT' AND source_reference_id = 'chl-1'", Integer.class,
                account.id().toString()));
        List<String> debited = lifeDebitedPayloads(account.id());
        assertEquals(1, debited.size());
        assertEquals(1, new MappersConfig().objectMapper().readTree(debited.get(0)).get("quantity").asInt(),
                "the contract asks for a positive quantity");
    }

    @Test
    void aResolutionRollsBackWithTheLiquidationOfTheCaller() {
        Fixture account = account(3, true);
        transaction.executeWithoutResult(status ->
                openHold(account, "chl-1"));

        transaction.executeWithoutResult(status -> {
            service.resolveLifeHold("evt-1", account.id(), "chl-1", LifeResolution.CHALLENGE_FAILED);
            status.setRollbackOnly();
        });

        assertEquals(LifeHoldStatus.PENDING.name(), jdbc.queryForObject(
                "SELECT status FROM life_holds WHERE account_id = ?", String.class, account.id().toString()));
        assertEquals(1, reservedLives(account.id()));
        assertEquals(3, currentLives(account.id()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'CHALLENGE_DEDUCT'", Integer.class, account.id().toString()));
        assertEquals(0, totalLivesLost(account.id()));
        assertEquals(0, lifeDebitedPayloads(account.id()).size());
    }

    @Test
    void aLedgerFailureRollsBackTheHoldAndTheCountersWithTheLiquidation() {
        Fixture account = account(3, true);
        transaction.executeWithoutResult(status ->
                openHold(account, "chl-1"));
        // Stubbed behind the transactional proxy: through it, MANDATORY would run before the stub.
        LivesLedgerWriteService spy = AopTestUtils.getUltimateTargetObject(livesLedger);
        doThrow(new IllegalStateException("ledger down")).when(spy)
                .recordChallengeDeduct(any(), anyInt(), anyString(), anyString());

        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
                service.resolveLifeHold("evt-1", account.id(), "chl-1", LifeResolution.CHALLENGE_FAILED)));

        assertEquals(LifeHoldStatus.PENDING.name(), jdbc.queryForObject(
                "SELECT status FROM life_holds WHERE account_id = ?", String.class, account.id().toString()));
        assertEquals(1, reservedLives(account.id()));
        assertEquals(3, currentLives(account.id()));
        assertEquals(0, totalLivesLost(account.id()));
        assertEquals(0, lifeDebitedPayloads(account.id()).size());
    }

    @Test
    void aShieldReleasesTheLifeWithoutLedgerEntry() {
        Fixture account = account(3, true);
        transaction.executeWithoutResult(status ->
                openHold(account, "chl-1"));

        transaction.executeWithoutResult(status -> service.resolveLifeHold("evt-1", account.id(), "chl-1",
                LifeResolution.SHIELD_APPLIED));

        assertEquals("SHIELD_APPLIED", jdbc.queryForObject("SELECT release_reason FROM life_holds"
                + " WHERE account_id = ?", String.class, account.id().toString()));
        assertEquals(0, reservedLives(account.id()));
        assertEquals(3, currentLives(account.id()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'CHALLENGE_DEDUCT'", Integer.class, account.id().toString()));
    }

    /**
     * Locks the account and reserves one life, as every caller of createLifeHold
     * does. Runs inside the caller's transaction.
     */
    private LifeHoldEntity openHold(Fixture account, String challengeId) {
        return service.createLifeHold(accounts.lockById(account.id()), challengeId);
    }

    @Test
    void anAbortedAttemptReleasesTheHoldAndALateLiquidationIsRejected() {
        Fixture account = account(3, true);
        LifeHoldEntity hold = transaction.execute(status ->
                openHold(account, "chl-1"));

        transaction.executeWithoutResult(status ->
                service.releaseForChallengeCancellation(account.id(), "chl-1"));

        assertEquals("CHALLENGE_ABORTED", jdbc.queryForObject(
                "SELECT release_reason FROM life_holds WHERE id = ?", String.class, hold.getId().toString()));
        assertEquals(0, reservedLives(account.id()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?"
                + " AND event_type = 'LIFE_HOLD_RELEASED'", Integer.class, hold.getId().toString()));
        verify(inventory).releaseReservedItemsForChallenge(account.id(), "chl-1");
        assertThrows(LifeHoldInvalidStateException.class, () -> transaction.executeWithoutResult(status ->
                service.resolveLifeHold("evt-late", account.id(), "chl-1", LifeResolution.CHALLENGE_FAILED)));
        assertEquals(3, currentLives(account.id()));
    }

    private Fixture account(int currentLives, boolean active) {
        Fixture account = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString());
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id, current_lives,"
                        + " is_active, created_user, last_updated_user) VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', "
                            + "?, ?, ?, ?, ?, ?, ?)",
                account.id().toString(), account.student(), account.course(), UUID.randomUUID().toString(),
                currentLives, active, USER, USER);
        createdAccounts.add(account.id());
        return account;
    }

    private int reservedLives(UUID account) {
        return jdbc.queryForObject("SELECT reserved_lives FROM student_accounts WHERE id = ?", Integer.class,
                account.toString());
    }

    private int currentLives(UUID account) {
        return jdbc.queryForObject("SELECT current_lives FROM student_accounts WHERE id = ?", Integer.class,
                account.toString());
    }

    private int totalLivesLost(UUID account) {
        return jdbc.queryForObject("SELECT total_lives_lost FROM student_accounts WHERE id = ?", Integer.class,
                account.toString());
    }

    private List<String> lifeDebitedPayloads(UUID account) {
        return jdbc.queryForList("SELECT payload FROM outbox_events WHERE aggregate_id = ?"
                + " AND event_type = 'LIFE_DEBITED'", String.class, account.toString());
    }

    private int holdCount(UUID account) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ?", Integer.class,
                account.toString());
    }

    /** Account inserted as a fixture. */
    private record Fixture(UUID id, String student, String course) {
    }
}
