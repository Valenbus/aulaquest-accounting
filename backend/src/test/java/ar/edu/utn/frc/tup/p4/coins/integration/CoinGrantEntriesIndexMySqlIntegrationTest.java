package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * DB-06 (#528): the manual grants of an organization are read from the movement type index, not by
 * walking every entry of every account of the organization.
 *
 * <p>Runs against real MySQL 8 because the plan only exists there. The ledger holds many entries
 * that are not manual grants and a few that are, the shape of a real cohort; with fresh statistics
 * the optimizer has to pick the index.</p>
 *
 * <p>The MySQL container is shared: the test deletes every row it created.</p>
 */
class CoinGrantEntriesIndexMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String ADMIN = "33333333-3333-4333-8333-333333333333";
    private static final String INDEX = "idx_coins_ledgers_movement_created";
    private static final int ACCOUNTS = 40;
    /** Challenge credits per account: entries the listing must not read. */
    private static final int CREDITS_PER_ACCOUNT = 50;
    /** One manual grant every few accounts. */
    private static final int GRANT_EVERY = 4;
    private static final Instant START = Instant.parse("2026-11-01T10:00:00Z");

    /**
     * Same joins, filter and order as JpaCoinGrantEntriesRepository.findPage without filters: the
     * organization, both manual types, newest first.
     */
    private static final String GRANTS_PAGE = "EXPLAIN SELECT e.id FROM coins_ledgers e"
            + " JOIN student_accounts a ON a.id = e.account_id"
            + " LEFT JOIN coins_ledgers r ON r.reversion_of_id = e.id AND r.account_id = e.account_id"
            + " WHERE a.organization_id = ? AND e.movement_type IN ('MANUAL_GRANT_CREDIT', 'MANUAL_GRANT_DEBIT')"
            + " ORDER BY e.created_datetime DESC, e.id DESC LIMIT 10";

    @Autowired
    private JdbcTemplate jdbc;

    private final List<String> accounts = new ArrayList<>();

    /** Fixture-only DELETE: the application never deletes ledger entries or accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (String account : accounts) {
            LedgerCleanup.deleteAccountEntries(jdbc, "coins_ledgers", account);
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account);
        }
        accounts.clear();
    }

    @Test
    void theGrantsOfTheOrganizationAreReadFromTheMovementTypeIndex() {
        seedLedger();
        jdbc.execute("ANALYZE TABLE coins_ledgers, student_accounts");

        List<Map<String, Object>> plan = jdbc.queryForList(GRANTS_PAGE, TestOrganizations.TEST_ORGANIZATION_ID);

        Map<String, Object> grants = plan.stream().filter(row -> "e".equals(row.get("table"))).findFirst()
                .orElseThrow(() -> new AssertionError("no row for the grants, plan: " + plan));
        assertEquals(INDEX, grants.get("key"), "plan: " + plan);
    }

    private void seedLedger() {
        List<Object[]> credits = new ArrayList<>(ACCOUNTS * CREDITS_PER_ACCOUNT);
        List<Object[]> grants = new ArrayList<>();
        for (int i = 0; i < ACCOUNTS; i++) {
            String account = account();
            for (int j = 0; j < CREDITS_PER_ACCOUNT; j++) {
                credits.add(entry(account, "CHALLENGE_CREDIT", null, null, START.plusSeconds(i * 100L + j)));
            }
            if (i % GRANT_EVERY == 0) {
                grants.add(entry(account, "MANUAL_GRANT_CREDIT", ADMIN, "ADMIN", START.plusSeconds(i * 100L + 99)));
            }
        }
        String insert = "INSERT INTO coins_ledgers (id, account_id, amount, balance_after, movement_type,"
                + " source_reference_id, performed_by_actor_id, performed_by_actor_role, description,"
                + " created_datetime, created_user, last_updated_datetime, last_updated_user)"
                + " VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        jdbc.batchUpdate(insert, credits);
        jdbc.batchUpdate(insert, grants);
    }

    private String account() {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " total_balance, reserved_balance, current_lives, total_lives_lost, is_active, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, ?, ?, 0, 0, 3, 0, TRUE, ?, ?)",
                id, TestOrganizations.TEST_ORGANIZATION_ID, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), UUID.randomUUID().toString(), ADMIN, ADMIN);
        accounts.add(id);
        return id;
    }

    private static Object[] entry(String account, String type, String actor, String role, Instant at) {
        Timestamp when = Timestamp.from(at);
        return new Object[] {UUID.randomUUID().toString(), account, new BigDecimal("10.00"), type,
            UUID.randomUUID().toString(), actor, role, actor == null ? null : "Participación en clase", when, ADMIN,
            when, ADMIN};
    }
}
