package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryExpirationRun;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The expiry job of time based items (tpi-accounting#447, PR C) against a real MySQL.
 * The scheduler is off in tests, so each run is triggered by hand. The container is
 * shared, so every assertion looks only at the items and the account of its own test.
 * Ends are set three days away from now in both directions, so the time zone of the
 * database and the one of the JVM can never change the side an item falls on.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "app.inventory.expiration.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryExpirationMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";
    private static final String PAST = "DATE_SUB(NOW(6), INTERVAL 3 DAY)";
    private static final String FUTURE = "DATE_ADD(NOW(6), INTERVAL 3 DAY)";

    @Autowired
    private InventoryExpirationScheduler job;
    @Autowired
    private ObjectMapper mapper;
    @Autowired
    private InventoryAccountLifecycleService inventoryLifecycle;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_type = 'INVENTORY_ITEM' AND aggregate_id IN"
                + " (SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("an AVAILABLE and an EQUIPPED item that ended expire, with a transition and one event each")
    void endedItemsExpireWithTheirTransitionAndEvent() throws Exception {
        UUID account = createAccount(acc -> { }).accountId();
        String available = insertTimeBased(account, "AVAILABLE", null, PAST);
        String equipped = insertTimeBased(account, "EQUIPPED", "PRACTICAL", PAST);

        job.expireDueItems();

        for (String item : List.of(available, equipped)) {
            assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'CONSUMED' "
                    + "AND consumed_challenge_id IS NULL AND consumed_datetime IS NOT NULL "
                    + "AND remaining_uses IS NULL AND equipped_row IS NULL", item));
            assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ? "
                    + "AND transition_type = 'EXPIRED' AND challenge_id IS NULL AND charge_spent = 0 "
                    + "AND remaining_uses_after IS NULL AND to_status = 'CONSUMED'", item));
            assertEquals(List.of("ITEM_CONSUMED"), eventTypesOf(item));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ? "
                + "AND from_status = 'AVAILABLE'", available));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ? "
                + "AND from_status = 'EQUIPPED'", equipped));
        JsonNode payload = mapper.readTree(jdbcTemplate.queryForObject("SELECT payload FROM outbox_events "
                + "WHERE aggregate_type = 'INVENTORY_ITEM' AND aggregate_id = ?", String.class, available));
        assertEquals("EXPIRED", payload.get("reason").asText());
        assertTrue(payload.has("challenge_id") && payload.get("challenge_id").isNull());
    }

    @Test
    @DisplayName("an item that has not ended, one unactivated, one that is RESERVED and one with charges are left as they were")
    void whatMustNotExpireIsLeftAlone() {
        UUID account = createAccount(acc -> { }).accountId();
        String notDue = insertTimeBased(account, "AVAILABLE", null, FUTURE);
        String unactivated = insertTimeBased(account, "AVAILABLE", null, null);
        String reserved = insertTimeBased(account, "RESERVED", "PRACTICAL", PAST);
        String shield = insertWithCharges(account);

        InventoryExpirationRun run = job.expireDueItems();

        assertTrue(run.listed() >= 0);
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'AVAILABLE'", notDue));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'AVAILABLE' AND expires_datetime IS NULL", unactivated));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'RESERVED'",
                reserved));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'AVAILABLE' "
                + "AND remaining_uses = 2", shield));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE account_id = ?",
                account.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'INVENTORY_ITEM' "
                + "AND aggregate_id IN (?, ?, ?, ?)", notDue, unactivated, reserved, shield));
    }

    @Test
    @DisplayName("an inactive account does not stop it: its ended item expires as well")
    void anInactiveAccountsItemExpires() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertTimeBased(account, "AVAILABLE", null, PAST);
        jdbcTemplate.update("UPDATE student_accounts SET is_active = 0 WHERE id = ?", account.toString());

        job.expireDueItems();

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'CONSUMED'", item));
        assertEquals(List.of("ITEM_CONSUMED"), eventTypesOf(item));
    }

    @Test
    @DisplayName("INV-01: an item left inactive by the real unenrollment of its account expires too")
    void anItemOfAnUnenrolledAccountExpires() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertTimeBased(account, "EQUIPPED", "ALL_CHALLENGES", PAST);
        // The real unenrollment: the account and every one of its items become inactive.
        transactionTemplate.executeWithoutResult(status -> inventoryLifecycle.deactivateInventoryForAccount(account));
        jdbcTemplate.update("UPDATE student_accounts SET is_active = 0 WHERE id = ?", account.toString());
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND is_active = 0", item));

        job.expireDueItems();

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'CONSUMED'", item));
        assertEquals(List.of("ITEM_CONSUMED"), eventTypesOf(item));
    }

    @Test
    @DisplayName("a second run finds nothing left: one transition and one event per item")
    void aSecondRunDoesNothing() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertTimeBased(account, "AVAILABLE", null, PAST);

        job.expireDueItems();
        job.expireDueItems();

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ?", item));
        assertEquals(List.of("ITEM_CONSUMED"), eventTypesOf(item));
    }

    @Test
    @DisplayName("items of accounts in different organizations expire, each under its own organization")
    void itemsOfDifferentOrganizationsExpire() throws Exception {
        UUID first = createAccount(acc -> { }).accountId();
        UUID second = createAccount(acc -> { }).accountId();
        jdbcTemplate.update("UPDATE student_accounts SET organization_id = ? WHERE id = ?",
                UUID.randomUUID().toString(), second.toString());
        String one = insertTimeBased(first, "AVAILABLE", null, PAST);
        String two = insertTimeBased(second, "AVAILABLE", null, PAST);

        runWithoutOrganization();

        for (String item : List.of(one, two)) {
            assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'CONSUMED'",
                    item));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events o JOIN student_accounts a ON a.id = ? "
                + "WHERE o.aggregate_id = ? AND o.organization_id = a.organization_id", second.toString(), two));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events o JOIN student_accounts a ON a.id = ? "
                + "WHERE o.aggregate_id = ? AND o.organization_id = a.organization_id", first.toString(), one));
    }

    @Test
    @DisplayName("a reserve that wins the lock of the account first keeps the item: it stays RESERVED")
    void aReserveThatCommitsFirstKeepsTheItem() throws Exception {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertTimeBased(account, "EQUIPPED", "PRACTICAL", PAST);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch jobStarted = new CountDownLatch(1);

        CompletableFuture<Void> reserve = CompletableFuture.runAsync(() -> transactionTemplate.executeWithoutResult(
                status -> {
                    accountAccess.lockById(account);
                    locked.countDown();
                    await(jobStarted);
                    sleep(700);
                    jdbcTemplate.update("UPDATE inventory_items SET status = 'RESERVED', "
                            + "reserved_challenge_id = 'attempt-1' WHERE id = ?", item);
                }));
        assertTrue(locked.await(10, TimeUnit.SECONDS));
        CompletableFuture<InventoryExpirationRun> running = CompletableFuture.supplyAsync(() -> {
            jobStarted.countDown();
            return job.expireDueItems();
        });
        reserve.get(30, TimeUnit.SECONDS);
        running.get(30, TimeUnit.SECONDS);

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'RESERVED'", item));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE item_id = ?", item));
        assertEquals(List.of(), eventTypesOf(item));
    }

    /**
     * The job runs with no organization open, as in production. The test thread
     * has a default one (TestOrganizationExtension), which would hide the account
     * of any other organization from the lookup by id.
     */
    private void runWithoutOrganization() throws Exception {
        CompletableFuture.supplyAsync(job::expireDueItems).get(30, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String insertTimeBased(UUID account, String status, String row, String end) {
        String id = UUID.randomUUID().toString();
        String reserved = "RESERVED".equals(status) ? "'attempt-0'" : "NULL";
        String expires = end == null ? "NULL" : end;
        jdbcTemplate.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, "
                + "item_effect, applicable_challenge_scope, order_id, status, equipped_row, reserved_challenge_id, max_charges, remaining_uses, "
                + "duration_minutes, expires_datetime, created_datetime, created_user, last_updated_datetime, "
                + "last_updated_user, is_active) VALUES (?, ?, 'cat', 'Boost', 'BOOST_XP', 'BOOST_XP', 'ALL', ?, ?, ?, "
                + reserved + ", NULL, NULL, 60, " + expires + ", NOW(6), '" + SYSTEM_USER + "', NOW(6), '"
                + SYSTEM_USER + "', 1)", id, account.toString(), UUID.randomUUID().toString(), status, row);
        return id;
    }

    private String insertWithCharges(UUID account) {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, "
                + "item_effect, applicable_challenge_scope, order_id, status, max_charges, remaining_uses, created_datetime, created_user, "
                + "last_updated_datetime, last_updated_user, is_active) VALUES (?, ?, 'cat', 'Shield', 'SHIELD', "
                + "'ABSORB_FAILURE', 'ALL', ?, 'AVAILABLE', 2, 2, NOW(6), '" + SYSTEM_USER + "', NOW(6), '"
                + SYSTEM_USER + "', 1)", id, account.toString(), UUID.randomUUID().toString());
        return id;
    }

    private List<String> eventTypesOf(String item) {
        return jdbcTemplate.queryForList("SELECT event_type FROM outbox_events WHERE aggregate_type = "
                + "'INVENTORY_ITEM' AND aggregate_id = ? ORDER BY id", String.class, item);
    }

    private int count(String sql, Object... args) {
        Integer total = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return total == null ? 0 : total;
    }
}
