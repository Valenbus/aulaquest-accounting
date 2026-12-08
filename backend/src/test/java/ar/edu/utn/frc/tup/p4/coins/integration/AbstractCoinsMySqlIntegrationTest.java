package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Shared fixture for the coins tests that run the real adapters against MySQL.
 * Accounts are created through Persona 1's own contract, never with SQL. The
 * container is shared, so each test deletes what it created; those DELETEs are
 * exclusive to the fixture: the application never deletes ledger entries.
 */
abstract class AbstractCoinsMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    protected static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";

    @Autowired
    protected AccountAccessService accountAccess;

    @Autowired
    protected TransactionTemplate transactionTemplate;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    private final List<UUID> createdAccounts = new ArrayList<>();
    private final List<String> registeredEvents = new ArrayList<>();

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : registeredEvents) {
            jdbcTemplate.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        for (UUID account : createdAccounts) {
            String id = account.toString();
            jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
            // Reversals first: reversion_of_id points to the same table.
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ?", id);
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id);
        }
        registeredEvents.clear();
        createdAccounts.clear();
    }

    /**
     * @param studentId external student id, at most 36 characters
     * @param cohort external cohort id, at most 36 characters
     * @return the id of a new active account with zero balances
     */
    protected UUID createAccount(String studentId, String cohort) {
        UUID id = transactionTemplate.execute(status -> accountAccess
                .create(new AccountKey(studentId, cohort), UUID.randomUUID().toString(), USER)
                .getAccountId());
        createdAccounts.add(id);
        return id;
    }

    /**
     * @param eventId an event id the test registers in processed_events, deleted afterwards
     * @return the same event id
     */
    protected String trackEvent(String eventId) {
        registeredEvents.add(eventId);
        return eventId;
    }

    protected BigDecimal persistedBalance(UUID accountId) {
        return jdbcTemplate.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
    }

    protected int ledgerRows(UUID accountId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?",
                Integer.class, accountId.toString());
    }

    protected int outboxRows(UUID accountId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?",
                Integer.class, accountId.toString());
    }
}
