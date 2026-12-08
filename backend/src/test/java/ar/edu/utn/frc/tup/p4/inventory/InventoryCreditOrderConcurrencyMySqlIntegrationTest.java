package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An order of Mercado credits one item per account even when two ITEM_CONFIRMED
 * with different eventId arrive together, against a real MySQL.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryCreditOrderConcurrencyMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final long WAIT_SECONDS = 30;

    @Autowired
    private InventoryItemService items;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("dos ITEM_CONFIRMED de la misma orden en paralelo dejan una sola instancia")
    void twoConfirmationsOfTheSameOrderInParallelCreateOneInstance() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String orderId = UUID.randomUUID().toString();
        ItemConfirmed confirmed = new ItemConfirmed(account.key().studentId(), account.key().courseCohortId(),
                orderId, "cat-1", "Escudo", "SHIELD", "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            List<Future<ItemCreditResult>> credits = new ArrayList<>();
            for (int n = 1; n <= 2; n++) {
                String eventId = "evt-" + n + "-" + UUID.randomUUID();
                credits.add(pool.submit(() -> {
                    start.await();
                    return transactionTemplate.execute(status -> items.creditItem(eventId, confirmed));
                }));
            }
            start.countDown();

            List<ItemCreditResult.Outcome> outcomes = new ArrayList<>();
            for (Future<ItemCreditResult> credit : credits) {
                outcomes.add(credit.get(WAIT_SECONDS, TimeUnit.SECONDS).outcome());
            }

            assertThat(outcomes).containsExactlyInAnyOrder(ItemCreditResult.Outcome.CREDITED,
                    ItemCreditResult.Outcome.DUPLICATE);
            Integer rows = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                    Integer.class, account.accountId().toString(), orderId);
            assertThat(rows).isEqualTo(1);
            Integer answers = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events "
                    + "WHERE event_type = 'ITEM_CREDITED' AND aggregate_id IN "
                    + "(SELECT id FROM inventory_items WHERE account_id = ?)", Integer.class,
                    account.accountId().toString());
            assertThat(answers).as("one ITEM_CREDITED per confirmation, both for the same instance").isEqualTo(2);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("la base rechaza una segunda instancia de la misma orden aunque se saltee el servicio")
    void theDatabaseRejectsASecondInstanceOfTheSameOrder() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String orderId = UUID.randomUUID().toString();
        ItemConfirmed confirmed = new ItemConfirmed(account.key().studentId(), account.key().courseCohortId(),
                orderId, "cat-1", "Escudo", "SHIELD", "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE);
        transactionTemplate.execute(status -> items.creditItem("evt-" + UUID.randomUUID(), confirmed));

        String sameOrder = "INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, "
                + "item_effect, applicable_challenge_scope, order_id, status, max_charges, remaining_uses, created_user, last_updated_user) "
                + "SELECT ?, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope, order_id, status, "
                + "max_charges, remaining_uses, created_user, last_updated_user FROM inventory_items "
                + "WHERE account_id = ? AND order_id = ?";

        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.dao.DuplicateKeyException.class,
                () -> jdbcTemplate.update(sameOrder, UUID.randomUUID().toString(),
                        account.accountId().toString(), orderId));
    }
}
