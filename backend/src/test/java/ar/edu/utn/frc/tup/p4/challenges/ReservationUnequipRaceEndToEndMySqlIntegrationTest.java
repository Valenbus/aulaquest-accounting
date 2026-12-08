package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.ResultActions;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * RSV-19 of docs/test-plans/04: the student unequips an item while the reservation of Motor waits for the lock of
 * the account. {@code InventoryEquipmentConcurrencyMySqlIntegrationTest} covers the opposite order.
 * <p>It does not wait on a clock: the reservation stops right before its lock, with the item already read as
 * EQUIPPED inside its transaction (the worst case for a stale read), and continues once the selection committed.
 * The reservation runs in READ COMMITTED, so what it reads after the lock is what the student left: the attempt
 * starts without the item, and an item is never RESERVED after being unequipped.
 * <p>The spy of the account service gives this class its own Spring context.
 */
class ReservationUnequipRaceEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String RESERVING_THREAD = "motor-reservation";
    private static final long WAIT_SECONDS = 30;

    @MockitoSpyBean
    private AccountAccessService accounts;

    @Autowired
    private InventoryItemService items;

    @Test
    void anItemUnequippedWhileTheReservationWaitsIsNotReservedAndTheAttemptStartsWithoutIt() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "50.00");
        UUID item = buyAndEquipShield(account, ORG, "10.00", 1);
        String attempt = UUID.randomUUID().toString();
        CountDownLatch readTheItem = new CountDownLatch(1);
        CountDownLatch unequipped = new CountDownLatch(1);
        doAnswer(invocation -> {
            if (RESERVING_THREAD.equals(Thread.currentThread().getName())) {
                assertEquals(1, items.findEquippedItems(account.id()).size(), "the reservation saw it EQUIPPED");
                readTheItem.countDown();
                assertTrue(unequipped.await(WAIT_SECONDS, TimeUnit.SECONDS), "the student never unequipped");
            }
            return invocation.callRealMethod();
        }).when(AopTestUtils.<AccountAccessService>getUltimateTargetObject(accounts)).lockByKey(any(AccountKey.class));
        ExecutorService pool = Executors.newSingleThreadExecutor(task -> new Thread(task, RESERVING_THREAD));
        ResultActions reservation;
        try {
            Future<ResultActions> reserving = pool.submit(() -> reserve(account, attempt));
            assertTrue(readTheItem.await(WAIT_SECONDS, TimeUnit.SECONDS), "the reservation never got to its lock");

            equip(account, ORG);
            unequipped.countDown();

            reservation = reserving.get(WAIT_SECONDS, TimeUnit.SECONDS);
        } finally {
            unequipped.countDown();
            pool.shutdownNow();
        }

        reservation.andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").isNotEmpty())
                .andExpect(jsonPath("$.reserved_items").isEmpty());
        assertAll(
                () -> assertEquals("AVAILABLE", itemStatus(item), "what the student left"),
                () -> assertNull(reservedChallengeId(item)),
                () -> assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions"
                        + " WHERE item_id = ? AND transition_type = 'RESERVED'", Integer.class, item.toString())),
                () -> assertEquals("PENDING", holdStatus(account, attempt), "the attempt starts anyway"),
                () -> assertEquals(1, intColumn(account, "reserved_lives")));
    }
}
