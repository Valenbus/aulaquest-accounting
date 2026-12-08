package ar.edu.utn.frc.tup.p4.inventory.integration;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The item-confirmation handler with the real idempotency adapter
 * ({@code ProcessedEventInventoryIdempotencyAdapter}) over Persona 8's
 * processed_events, against MySQL. Only the real engine proves the native
 * registerIfAbsent answers 0 for a duplicate and joins the business rollback.
 */
@TestPropertySource(properties = "app.inventory.writer.enabled=true")
class InventoryIdempotencyAdapterMySqlIntegrationTest extends AbstractInventoryMySqlIntegrationTest {

    private static final String EVENT_TYPE = "ITEM_CONFIRMED";
    private static final String PRODUCER = "tema-09-mercado";

    @Autowired
    private ProcessedEventRepository idempotencyPort;

    @Autowired
    private ItemConfirmedHandler handler;

    @Test
    @DisplayName("the native registration answers 1 the first time and 0 for a duplicate")
    void registerIfAbsentDetectsDuplicate() {
        String eventId = trackEvent(UUID.randomUUID().toString());

        List<Integer> answers = transactionTemplate.execute(status -> List.of(
                idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER),
                idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER)));

        assertEquals(List.of(1, 0), answers);
    }

    @Test
    @DisplayName("a rolled back registration leaves the event free to be processed again")
    void rollbackUndoesRegistration() {
        String eventId = trackEvent(UUID.randomUUID().toString());

        transactionTemplate.executeWithoutResult(status -> {
            idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER);
            status.setRollbackOnly();
        });

        assertEquals(1, (int) transactionTemplate.execute(status ->
                idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER)));
    }

    @Test
    @DisplayName("a redelivered ITEM_CONFIRMED is processed once; the redelivery creates no second instance")
    void redeliveredEventCreatesNoSecondInstance() {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        UUID accountId = createAccount(student, cohort);
        String eventId = trackEvent(UUID.randomUUID().toString());
        ItemConfirmed confirmed = new ItemConfirmed(student, cohort, "ord-3", SINGLE_CHARGE_ITEM, "Escudo",
                "SHIELD", "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE);

        transactionTemplate.executeWithoutResult(status -> handler.handle(eventId, EVENT_TYPE, PRODUCER, confirmed));
        transactionTemplate.executeWithoutResult(status -> handler.handle(eventId, EVENT_TYPE, PRODUCER, confirmed));

        assertEquals(1, inventoryItemRows(accountId));
    }
}
