package ar.edu.utn.frc.tup.p4.challenges;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The revocation metric against the real application: a request that Market sends through the
 * common dispatcher, as the Kafka listener hands it over, counts once and by how it ended, and a
 * redelivery of the same event does not count again. The counters are global to the application,
 * so each test compares what they were before with what they are after.
 */
class ItemRevocationMetricsMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    @Autowired
    private MeterRegistry meters;

    /** An order revoked before its item leaves a row in revoked_orders, which points at the account. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        jdbcTemplate.update("DELETE FROM revoked_orders WHERE account_id = ?", accountId.toString());
        jdbcTemplate.update("DELETE FROM revoked_orders_audit WHERE account_id = ?", accountId.toString());
        super.deleteDomainData(accountId);
    }

    @Test
    void anItemThatIsTakenBackCountsAsRevokedAndARedeliveryDoesNotCountAgain() {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String order = orderOf(item);
        String eventId = UUID.randomUUID().toString();
        double before = count("revoked");
        double nothingBefore = count("nothing");

        revoke(account, order, eventId);
        revoke(account, order, eventId);

        assertEquals(before + 1, count("revoked"));
        assertEquals(nothingBefore, count("nothing"));
        assertEquals("REVOKED", itemStatus(item));
    }

    @Test
    void aSecondRequestForTheSameOrderWithAnotherEventCountsAsNothing() {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String order = orderOf(item);
        revoke(account, order, UUID.randomUUID().toString());
        double revokedBefore = count("revoked");
        double nothingBefore = count("nothing");

        revoke(account, order, UUID.randomUUID().toString());

        assertEquals(revokedBefore, count("revoked"));
        assertEquals(nothingBefore + 1, count("nothing"));
    }

    @Test
    void anOrderThatHasNoItemYetCountsAsNothing() {
        Fixture account = account(INITIAL_LIVES);
        double before = count("nothing");

        revoke(account, UUID.randomUUID().toString(), UUID.randomUUID().toString());

        assertEquals(before + 1, count("nothing"));
    }

    @Test
    void anItemInAChallengeInProgressCountsAsReservedAndStays() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        reserve(account, UUID.randomUUID().toString()).andExpect(status().isCreated());
        double before = count("reserved");

        revoke(account, orderOf(item), UUID.randomUUID().toString());

        assertEquals(before + 1, count("reserved"));
        assertEquals("RESERVED", itemStatus(item));
    }

    @Test
    void anItemThatWasAlreadyUsedUpCountsAsConsumedAndStays() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", item));
        assertEquals("CONSUMED", itemStatus(item));
        double before = count("consumed");

        revoke(account, orderOf(item), UUID.randomUUID().toString());

        assertEquals(before + 1, count("consumed"));
        assertEquals("CONSUMED", itemStatus(item));
    }

    @Test
    void aRevocationThatArrivesBeforeTheItemCountsAsNothing() {
        Fixture account = account(INITIAL_LIVES);
        String order = UUID.randomUUID().toString();
        double before = count("nothing");

        revoke(account, order, UUID.randomUUID().toString());

        assertEquals(before + 1, count("nothing"));
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?", Integer.class,
                account.id().toString(), order));
    }

    private void revoke(Fixture account, String order, String eventId) {
        dispatch(ACCOUNTING_EVENTS, "ITEM_REVOKE_REQUESTED", MARKET, account, """
                {"correlation_id": "%s", "order_id": "%s", "student_id": "%s", "course_id": "%s",
                 "revoke_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(eventId, order, account.student(), account.course()), eventId);
    }

    private String orderOf(UUID item) {
        return jdbcTemplate.queryForObject("SELECT order_id FROM inventory_items WHERE id = ?", String.class,
                item.toString());
    }

    private double count(String result) {
        return meters.get(InventoryMetrics.REVOCATION).tag("result", result).counter().count();
    }
}
