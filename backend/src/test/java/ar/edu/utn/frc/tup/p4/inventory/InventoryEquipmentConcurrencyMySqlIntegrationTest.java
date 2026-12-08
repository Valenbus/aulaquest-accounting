package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

/**
 * The student's equipment selection against real MySQL 8, with two sessions.
 * Covers the race of Matias' review of PR #209: the selection takes the account
 * lock, and a challenge reservation can confirm while it waits for that lock. Its
 * transaction read the account before the FOR UPDATE, so the item was already in
 * the persistence context and the snapshot already fixed; a plain reload then
 * handed back that stale EQUIPPED row and the selection unequipped a reservation
 * Motor had already received as confirmed, silently.
 * <p>Neither test waits on a clock. Each one fixes the reading transaction's
 * snapshot with an explicit plain read, which is the actual precondition of the
 * bug, and only then lets the reservation commit; a sleep plus {@code isDone()}
 * would pass even if the reader had never got that far.
 * <p>The two halves of the fix are covered separately, because either one alone
 * hides the bug: {@link #lockByAccountIdReturnsTheLastCommittedRowEvenUnderRepeatableRead}
 * pins the locking reload of {@code lockByAccountId}, the half the account
 * lifecycle depends on because it runs at its caller's isolation, and
 * {@link #theSelectionDoesNotUndoAReservationThatCommittedWhileItWaited} pins the
 * behaviour of the endpoint itself under its own READ COMMITTED.
 * The MySQL container is shared: the base class deletes what each test created.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryEquipmentConcurrencyMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    /** Time every handoff between the two sessions gets before the test fails. */
    private static final long WAIT_SECONDS = 20;

    @Autowired
    private InventoryItemTransactionService equipment;
    @Autowired
    private InventoryItemService items;
    @Autowired
    private InventoryItemRepository itemRepository;

    @MockitoSpyBean
    private InventoryAccountPort accountPort;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("lockByAccountId devuelve lo ultimo confirmado tambien en REPEATABLE READ")
    void lockByAccountIdReturnsTheLastCommittedRowEvenUnderRepeatableRead() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.createEquipped(transactionTemplate, items, equipment, account.key(),
                UUID.randomUUID().toString());
        CountDownLatch snapshotTaken = new CountDownLatch(1);
        CountDownLatch reservationCommitted = new CountDownLatch(1);
        // El ciclo de vida de la cuenta corre al aislamiento de su llamador, que no lo
        // fija: REPEATABLE READ. Es el caso que solo arregla la recarga con lock.
        TransactionTemplate repeatableRead = new TransactionTemplate(transactionTemplate.getTransactionManager());
        repeatableRead.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ItemStatus> reader = pool.submit(() -> repeatableRead.execute(status -> {
                // Lectura comun: fija la foto de la transaccion y deja la fila en el
                // contexto de persistencia, igual que lockByKey antes del FOR UPDATE.
                itemRepository.findByAccountId(account.accountId());
                snapshotTaken.countDown();
                await(reservationCommitted);
                return itemRepository.lockByAccountId(account.accountId()).get(0).getStatus();
            }));
            assertThat(snapshotTaken.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

            reserve(account.accountId(), item, UUID.randomUUID().toString());
            reservationCommitted.countDown();

            assertThat(reader.get(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("con una recarga comun esto daria EQUIPPED, la foto previa al lock")
                    .isEqualTo(ItemStatus.RESERVED);
        } finally {
            reservationCommitted.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("el pedido no deshace una reserva que confirmo mientras esperaba")
    void theSelectionDoesNotUndoAReservationThatCommittedWhileItWaited() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.createEquipped(transactionTemplate, items, equipment, account.key(),
                UUID.randomUUID().toString());
        String challenge = UUID.randomUUID().toString();
        CountDownLatch snapshotTaken = new CountDownLatch(1);
        CountDownLatch reservationCommitted = new CountDownLatch(1);
        // Dentro de la transaccion del pedido y antes de su lock: deja la fila en el
        // contexto de persistencia y la foto fijada, y recien ahi deja commitear la
        // reserva. Es lo mismo que pasa cuando el pedido espera el lock de la cuenta.
        doAnswer(invocation -> {
            itemRepository.findByAccountId(account.accountId());
            snapshotTaken.countDown();
            await(reservationCommitted);
            return invocation.callRealMethod();
        }).when(accountPort).lockByKey(account.key().studentId(), account.key().courseCohortId());
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            // La seleccion vacia desequiparia todo lo que vea EQUIPPED.
            Future<EquipSelectionResult> selection = pool.submit(() -> equipment.replaceEquippedSelection(
                    account.key().studentId(), account.key().courseCohortId(), List.of()));
            assertThat(snapshotTaken.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

            reserve(account.accountId(), item, challenge);
            reservationCommitted.countDown();

            EquipSelectionResult result = selection.get(WAIT_SECONDS, TimeUnit.SECONDS);

            assertThat(result.unequipped())
                    .as("el item ya no esta EQUIPPED: la seleccion no lo toca")
                    .isEmpty();
            assertThat(result.equipped()).isEmpty();
            assertThat(result.rejected()).isEmpty();
            assertThat(statusOf(item)).isEqualTo("RESERVED");
            assertThat(reservedChallengeOf(item))
                    .as("la reserva que Motor ya recibio como confirmada sigue en pie")
                    .isEqualTo(challenge);
        } finally {
            reservationCommitted.countDown();
            pool.shutdownNow();
        }
    }

    private void reserve(UUID accountId, UUID item, String challenge) {
        transactionTemplate.executeWithoutResult(status ->
                items.reserveItemsForChallenge(accountId, challenge, List.of(item)));
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The reservation never committed");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private String statusOf(UUID item) {
        return jdbcTemplate.queryForObject("SELECT status FROM inventory_items WHERE id = ?",
                String.class, item.toString());
    }

    private String reservedChallengeOf(UUID item) {
        return jdbcTemplate.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?",
                String.class, item.toString());
    }
}
