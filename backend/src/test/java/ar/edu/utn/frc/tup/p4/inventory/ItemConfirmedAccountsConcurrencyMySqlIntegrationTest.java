package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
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
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ITEM_CONFIRMED de cuentas distintas en paralelo, como los procesa el listener
 * comun con varios hilos, contra un MySQL real. En REPEATABLE READ el lock de
 * la orden y la consulta de orden revocada toman un lock de hueco sobre claves
 * que todavia no existen, y dos cuentas en el mismo hueco caian en deadlock
 * (revision de la PR #358: 10 de 120 intentos). El handler corre en READ
 * COMMITTED, asi que todas se acreditan.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class ItemConfirmedAccountsConcurrencyMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final int ROUNDS = 40;
    private static final int ACCOUNTS_PER_ROUND = 3;
    private static final long WAIT_SECONDS = 30;
    private static final String PRODUCER = "market-service";

    @Autowired
    private ItemConfirmedHandler handler;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("tres ITEM_CONFIRMED de cuentas distintas en paralelo se acreditan sin deadlock")
    void confirmationsOfDifferentAccountsInParallelDoNotDeadlock() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(ACCOUNTS_PER_ROUND, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            for (int round = 0; round < ROUNDS; round++) {
                CyclicBarrier together = new CyclicBarrier(ACCOUNTS_PER_ROUND);
                List<UUID> accounts = new ArrayList<>();
                List<Future<?>> credits = new ArrayList<>();
                for (int n = 0; n < ACCOUNTS_PER_ROUND; n++) {
                    StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
                    accounts.add(account.accountId());
                    ItemConfirmed confirmed = new ItemConfirmed(account.key().studentId(),
                            account.key().courseCohortId(), UUID.randomUUID().toString(), "cat-1", "Escudo",
                            "SHIELD", "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE);
                    String eventId = trackEvent(UUID.randomUUID().toString());
                    credits.add(pool.submit(() -> {
                        together.await(WAIT_SECONDS, TimeUnit.SECONDS);
                        handler.handle(eventId, "ITEM_CONFIRMED", PRODUCER, confirmed);
                        return null;
                    }));
                }

                for (Future<?> credit : credits) {
                    // A deadlock surfaces here as the ExecutionException of the rolled back credit.
                    credit.get(WAIT_SECONDS, TimeUnit.SECONDS);
                }
                for (UUID account : accounts) {
                    Integer items = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", Integer.class,
                            account.toString());
                    assertThat(items).as("round %d, account %s", round, account).isEqualTo(1);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
