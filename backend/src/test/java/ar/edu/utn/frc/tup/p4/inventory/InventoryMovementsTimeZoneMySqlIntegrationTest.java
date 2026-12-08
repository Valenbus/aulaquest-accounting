package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The item history on a JVM that does not run in UTC (tpi-accounting#532, INV-04). The ledger rows
 * are written by NOW(6) in a UTC session, and the window and the instant of each movement are read
 * through the JVM zone: the driver converts between the two, so the history must be the same on any
 * zone. A shift would be the JVM offset, three hours in Argentina, much more than the window.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryMovementsTimeZoneMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");
    private static final TimeZone ARGENTINA = TimeZone.getTimeZone("America/Argentina/Buenos_Aires");
    /** Half of the window asked for, well under the three hours of Argentina. */
    private static final Duration WINDOW = Duration.ofHours(1);
    /** How far the clock of the MySQL container may be from the JVM's. */
    private static final Duration CLOCK_TOLERANCE = Duration.ofMinutes(1);

    @Autowired
    private ItemConfirmedHandler handler;
    @Autowired
    private InventoryItemRepository items;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("a window around the purchase finds it, with its real instant, on a UTC and on an Argentina JVM")
    void theHistoryIsTheSameOnAnyJvmZone() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        Instant bought = Instant.now();
        credit(account);

        for (TimeZone zone : List.of(UTC, ARGENTINA)) {
            inZone(zone, () -> {
                Instant from = bought.minus(WINDOW);
                Instant to = bought.plus(WINDOW);
                List<ItemMovementEntryResponse> movements = items.findMovements(account.accountId(), from, to, 0, 20);

                assertEquals(1, movements.size(), zone.getID());
                assertEquals(ItemTransitionType.ACQUIRED, movements.get(0).movementType(), zone.getID());
                assertEquals(1, items.countMovements(account.accountId(), from, to), zone.getID());
                Duration gap = Duration.between(bought, movements.get(0).createdDatetime()).abs();
                assertTrue(gap.compareTo(CLOCK_TOLERANCE) < 0,
                        zone.getID() + ": the movement is " + gap + " away from the purchase");
            });
        }
    }

    @Test
    @DisplayName("a window from four to two hours before the purchase leaves it out, on a UTC and on an Argentina JVM")
    void aWindowBeforeThePurchaseIsEmptyOnAnyJvmZone() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        Instant bought = Instant.now();
        credit(account);

        for (TimeZone zone : List.of(UTC, ARGENTINA)) {
            inZone(zone, () -> {
                // Shifted by the three hours of Argentina, this window would cover the purchase.
                Instant from = bought.minus(WINDOW.multipliedBy(4));
                Instant to = bought.minus(WINDOW.multipliedBy(2));

                assertTrue(items.findMovements(account.accountId(), from, to, 0, 20).isEmpty(), zone.getID());
                assertEquals(0, items.countMovements(account.accountId(), from, to), zone.getID());
            });
        }
    }

    private void credit(StudentAccountFixtures.CreatedAccount account) {
        ItemConfirmed confirmed = new ItemConfirmed(account.key().studentId(), account.key().courseCohortId(),
                UUID.randomUUID().toString(), InventoryItemFixtures.SINGLE_CHARGE_ITEM,
                InventoryItemFixtures.defaultItemName(InventoryItemFixtures.SHIELD), InventoryItemFixtures.SHIELD,
                InventoryItemFixtures.ABSORB_FAILURE, 1, "ALL", null, null, null, null, null, BooleanNode.TRUE);
        handler.handle(trackEvent(UUID.randomUUID().toString()), "ITEM_CONFIRMED",
                InventoryItemFixtures.MARKET_PRODUCER, confirmed);
    }

    private static void inZone(TimeZone zone, Runnable action) {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(zone);
        try {
            action.run();
        } finally {
            TimeZone.setDefault(previous);
        }
    }
}
