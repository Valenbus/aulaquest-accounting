package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.messaging.AbstractKafkaIntegrationTest;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Inventory over a real broker and MySQL 8 (HU61 T08): ITEM_CONFIRMED is published to
 * market.events and the equip commands to accounting.events like their producers do, and go
 * through the common @KafkaListener and dispatcher into the real inventory handlers. Every
 * answer is read back from the broker after the real outbox relay publishes it.
 * DELETE only on the fixtures: the application never deletes accounts nor items.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "accounting.messaging.consumers-enabled=true",
        "accounting.messaging.retry-backoff-millis=100"
})
class InventoryKafkaListenerIntegrationTest extends AbstractKafkaIntegrationTest {

    private static final String ACCOUNTING_EVENTS = "accounting.events";
    private static final String MARKET_EVENTS = "market.events";
    private static final String MARKET_DLT = MARKET_EVENTS + ".DLT";
    private static final String MARKET = "market-service";
    private static final String ROADMAP = "tema-10-roadmap-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final long TIMEOUT_MILLIS = 60_000;

    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private OutboxRelay relay;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper mapper;
    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    private final List<String> eventIds = new ArrayList<>();
    private String student;
    private String course;
    private UUID accountId;

    @BeforeEach
    void openAccount() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            return account.getAccountId();
        });
    }

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : eventIds) {
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?",
                    InventoryEventIds.of("ITEM_CREDIT_FAILED", eventId));
        }
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course);
        jdbc.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM inventory_items WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM revoked_orders WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
        eventIds.clear();
    }

    @Test
    @DisplayName("ITEM_CONFIRMED de market.events acredita el item y publica ITEM_CREDITED")
    void itemConfirmedCreditsTheItemAndPublishesItemCredited() throws Exception {
        String order = UUID.randomUUID().toString();

        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-42", "2", "\"PRACTICAL_ONLY\""));
        UUID item = awaitItem(order);

        Map<String, Object> row = jdbc.queryForMap("SELECT status, max_charges, remaining_uses, catalog_item_id, "
                + "applicable_challenge_scope, account_id FROM inventory_items WHERE id = ?", item.toString());
        assertEquals("AVAILABLE", row.get("status"));
        assertEquals(2, ((Number) row.get("max_charges")).intValue());
        assertEquals(2, ((Number) row.get("remaining_uses")).intValue());
        assertEquals("cat-42", row.get("catalog_item_id"));
        assertEquals("PRACTICAL_ONLY", row.get("applicable_challenge_scope"));
        assertEquals(accountId.toString(), row.get("account_id"));

        relay.publishPending();
        JsonNode credited = published(order, "ITEM_CREDITED", 1).get(0).get("payload");
        assertEquals(item.toString(), credited.get("item_instance_id").asText());
        assertEquals(student, credited.get("student_id").asText());
        assertEquals(course, credited.get("course_id").asText());
        assertEquals(order, credited.get("source_reference_id").asText());
    }

    @Test
    void sameOrderWithAnotherCatalogItemIsAnsweredWithOrderItemMismatch() throws Exception {
        String order = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-original", "2", "\"ALL\""));
        UUID originalItem = awaitItem(order);
        String conflictingEvent = newEvent();

        try (AuditLogCapture audit = AuditLogCapture.start();
             LogCapture errors = LogCapture.start(InventoryItemServiceImpl.class, Level.ERROR)) {
            send(MARKET_EVENTS, itemConfirmed(conflictingEvent, order, "cat-other", "2", "\"ALL\""));
            waitUntil(() -> count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                    conflictingEvent) == 1);
            waitUntil(() -> audit.lines("ITEM_CREDITED").stream()
                    .anyMatch(line -> line.contains("eventId=" + conflictingEvent)));

            assertTrue(audit.lines("ITEM_CREDITED").stream().anyMatch(line ->
                    line.contains("eventId=" + conflictingEvent)
                            && line.contains("result=REJECTED")
                            && line.contains("reason=ORDER_ITEM_MISMATCH")));
            assertTrue(errors.lines(Level.ERROR).stream().anyMatch(line ->
                    line.message().contains("CRITICAL: order " + order)));
        }

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                accountId.toString(), order));
        assertEquals("cat-original", jdbc.queryForObject("SELECT catalog_item_id FROM inventory_items WHERE id = ?",
                String.class, originalItem.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'ITEM_CREDITED' "
                + "AND aggregate_id = ?", originalItem.toString()));
        // #521, INV-02: Market's order is answered instead of waiting for its hold to expire.
        relay.publishPending();
        JsonNode failed = published(order, "ITEM_CREDIT_FAILED", 1).get(0).get("payload");
        assertEquals("ORDER_ITEM_MISMATCH", failed.get("reason").asText());
    }

    @Test
    @DisplayName("Equipar y desequipar por el broker cambian el estado y responden con el resultado")
    void equipAndUnequipCommandsGoThroughTheBroker() throws Exception {
        String order = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\""));
        UUID item = awaitItem(order);

        String equip = newEvent();
        send(ACCOUNTING_EVENTS, equipCommand(equip, "ITEM_EQUIP_REQUESTED", item));
        JsonNode equipped = reply(equip, "ITEM_EQUIP_RESULT");
        assertEquals(equip, equipped.get("correlation_id").asText());
        assertEquals(item.toString(), equipped.get("equipped").get(0).asText());
        assertEquals("EQUIPPED", statusOf(item));

        String unequip = newEvent();
        send(ACCOUNTING_EVENTS, equipCommand(unequip, "ITEM_UNEQUIP_REQUESTED", item));
        JsonNode unequipped = reply(unequip, "ITEM_UNEQUIP_RESULT");
        assertEquals(unequip, unequipped.get("correlation_id").asText());
        assertEquals("AVAILABLE", statusOf(item));
    }

    @Test
    @DisplayName("El mismo ITEM_CONFIRMED entregado dos veces acredita un solo item")
    void aRedeliveredItemConfirmedCreditsOnce() throws Exception {
        String order = UUID.randomUUID().toString();
        String message = itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\"");
        send(MARKET_EVENTS, message);
        awaitItem(order);

        send(MARKET_EVENTS, message);
        // Same partition key, so this order is processed after the repeated message.
        String marker = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), marker, "cat-2", "1", "\"ALL\""));
        awaitItem(marker);

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                accountId.toString(), order));
        relay.publishPending();
        published(order, "ITEM_CREDITED", 1);
    }

    @Test
    @DisplayName("ITEM_CONFIRMED sin maxCharges va al DLT sin acreditar ni registrar la idempotencia")
    void anItemConfirmedWithoutMaxChargesGoesToTheDlt() throws Exception {
        String eventId = newEvent();

        send(MARKET_EVENTS, itemConfirmed(eventId, UUID.randomUUID().toString(), "cat-1", null, "\"ALL\""));

        assertNotNull(findIn(MARKET_DLT, eventId, TIMEOUT_MILLIS), "el mensaje mal formado va a market.events.DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", accountId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", eventId));
    }

    @Test
    @DisplayName("ITEM_CONFIRMED de una cuenta que no existe se contesta con ITEM_CREDIT_FAILED, sin DLT")
    void anItemConfirmedForAnUnknownAccountIsAnsweredWithItemCreditFailed() throws Exception {
        String eventId = newEvent();
        String order = UUID.randomUUID().toString();
        String ghost = UUID.randomUUID().toString();

        send(MARKET_EVENTS, itemConfirmed(eventId, order, "cat-1", "1", "\"ALL\"").replace(student, ghost));
        awaitFailure(order);
        relay.publishPending();

        ConsumerRecord<String, String> answer = findIn(ACCOUNTING_EVENTS, order, TIMEOUT_MILLIS);
        assertNotNull(answer, "el aviso sale por accounting.events");
        assertEquals(ghost + ":" + course, answer.key());
        JsonNode message = mapper.readTree(answer.value());
        assertEquals("ITEM_CREDIT_FAILED", message.get("event_type").asText());
        JsonNode payload = message.get("payload");
        assertEquals(ghost, payload.get("student_id").asText());
        assertEquals(course, payload.get("course_id").asText());
        assertEquals(order, payload.get("source_reference_id").asText());
        assertEquals("ACCOUNT_NOT_FOUND", payload.get("reason").asText());
        assertNull(findIn(MARKET_DLT, eventId, 5_000), "un fallo de negocio no va al DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("ITEM_REVOKE_REQUESTED quita el item disponible y responde ITEM_REVOKED con uno")
    void aRevocationTakesBackTheCreditedItem() throws Exception {
        String order = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\""));
        UUID item = awaitItem(order);

        String command = newEvent();
        send(ACCOUNTING_EVENTS, revokeCommand(command, order, "PURCHASE_NOT_COMPLETED"));
        JsonNode answer = reply(command, "ITEM_REVOKED");

        assertEquals(command, answer.get("correlation_id").asText());
        assertEquals(order, answer.get("order_id").asText());
        assertEquals(student, answer.get("student_id").asText());
        assertEquals(course, answer.get("course_id").asText());
        assertEquals(1, answer.get("revoked_item_count").asInt());
        assertEquals("REVOKED", statusOf(item));
    }

    @Test
    @DisplayName("Una segunda revocacion de la misma orden responde ITEM_REVOKED con cero y no cambia nada")
    void aSecondRevocationTakesNothingBack() throws Exception {
        String order = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\""));
        UUID item = awaitItem(order);
        String first = newEvent();
        send(ACCOUNTING_EVENTS, revokeCommand(first, order, "PURCHASE_NOT_COMPLETED"));
        reply(first, "ITEM_REVOKED");

        String second = newEvent();
        send(ACCOUNTING_EVENTS, revokeCommand(second, order, "PURCHASE_NOT_COMPLETED"));
        JsonNode answer = reply(second, "ITEM_REVOKED");

        assertEquals(0, answer.get("revoked_item_count").asInt());
        assertEquals("REVOKED", statusOf(item));
    }

    @Test
    @DisplayName("Una revocacion antes del item deja la orden anotada y el ITEM_CONFIRMED posterior no se acredita")
    void aRevocationBeforeTheItemKeepsTheItemFromBeingCredited() throws Exception {
        String order = UUID.randomUUID().toString();
        String command = newEvent();
        send(ACCOUNTING_EVENTS, revokeCommand(command, order, "PURCHASE_NOT_COMPLETED"));
        JsonNode answer = reply(command, "ITEM_REVOKED");
        assertEquals(0, answer.get("revoked_item_count").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM revoked_orders WHERE account_id = ? AND order_id = ?",
                accountId.toString(), order));

        String confirmed = newEvent();
        send(MARKET_EVENTS, itemConfirmed(confirmed, order, "cat-1", "1", "\"ALL\""));
        awaitFailure(order);
        relay.publishPending();

        JsonNode message = published(order, "ITEM_CREDIT_FAILED", 1).get(0);
        assertEquals("ORDER_REVOKED", message.get("payload").get("reason").asText());
        assertNull(findIn(MARKET_DLT, confirmed, 5_000), "un item de una orden revocada no va al DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                accountId.toString(), order));
    }

    @Test
    @DisplayName("Credito, revocacion y una nueva confirmacion de la orden: se contesta ORDER_REVOKED, no ITEM_CREDITED")
    void aNewConfirmationAfterTheRevocationIsNotAnsweredAsCredited() throws Exception {
        String order = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\""));
        UUID item = awaitItem(order);
        String command = newEvent();
        send(ACCOUNTING_EVENTS, revokeCommand(command, order, "PURCHASE_NOT_COMPLETED"));
        reply(command, "ITEM_REVOKED");

        String again = newEvent();
        send(MARKET_EVENTS, itemConfirmed(again, order, "cat-1", "1", "\"ALL\""));
        awaitFailure(order);
        relay.publishPending();

        JsonNode failure = published(order, "ITEM_CREDIT_FAILED", 1).get(0);
        assertEquals("ORDER_REVOKED", failure.get("payload").get("reason").asText());
        assertNull(findIn(MARKET_DLT, again, 5_000), "no va al DLT");
        assertEquals("REVOKED", statusOf(item));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                accountId.toString(), order));
    }

    @Test
    @DisplayName("Un item ya consumido no se revoca: responde ITEM_REVOKE_FAILED y queda como estaba")
    void aConsumedItemIsNotRevoked() throws Exception {
        String order = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\""));
        UUID item = awaitItem(order);
        jdbc.update("UPDATE inventory_items SET status = 'CONSUMED', remaining_uses = 0, "
                + "consumed_challenge_id = ?, consumed_datetime = NOW(6) WHERE id = ?",
                UUID.randomUUID().toString(), item.toString());

        String command = newEvent();
        send(ACCOUNTING_EVENTS, revokeCommand(command, order, "PURCHASE_NOT_COMPLETED"));
        JsonNode answer = reply(command, "ITEM_REVOKE_FAILED");

        assertEquals(command, answer.get("correlation_id").asText());
        assertEquals("ITEM_ALREADY_CONSUMED", answer.get("reason").asText());
        assertEquals("CONSUMED", statusOf(item));
    }

    @Test
    @DisplayName("ITEM_CONFIRMED con max_charges en cero se contesta INVALID_ITEM, sin DLT ni ítem")
    void anItemConfirmedWithZeroChargesIsAnsweredWithInvalidItem() throws Exception {
        String eventId = newEvent();
        String order = UUID.randomUUID().toString();

        send(MARKET_EVENTS, itemConfirmed(eventId, order, "cat-1", "0", "\"ALL\""));
        awaitFailure(order);
        relay.publishPending();

        ConsumerRecord<String, String> answer = findIn(ACCOUNTING_EVENTS, order, TIMEOUT_MILLIS);
        assertNotNull(answer, "el aviso sale por accounting.events");
        JsonNode message = mapper.readTree(answer.value());
        assertEquals("ITEM_CREDIT_FAILED", message.get("event_type").asText());
        assertEquals("INVALID_ITEM", message.get("payload").get("reason").asText());
        assertNull(findIn(MARKET_DLT, eventId, 5_000), "un ítem sin cargas no va al DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("max_charges en cero con duration_minutes (los dos modos) se contesta INVALID_ITEM")
    void zeroChargesWithADurationIsAnsweredWithInvalidItem() throws Exception {
        String eventId = newEvent();
        String order = UUID.randomUUID().toString();
        String message = itemConfirmed(eventId, order, "cat-1", "0", "\"ALL\"")
                .replace(",\"max_charges\":0", ",\"max_charges\":0,\"duration_minutes\":60");

        send(MARKET_EVENTS, message);
        awaitFailure(order);
        relay.publishPending();

        JsonNode answer = published(order, "ITEM_CREDIT_FAILED", 1).get(0);
        assertEquals("INVALID_ITEM", answer.get("payload").get("reason").asText());
        assertNull(findIn(MARKET_DLT, eventId, 5_000), "no va al DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Una misma orden se acredita a cada cuenta que aporto (meta colectiva)")
    void theSameOrderIsCreditedToEveryAccount() throws Exception {
        String order = UUID.randomUUID().toString();
        String otherStudent = UUID.randomUUID().toString();
        UUID otherAccount = transaction.execute(status -> accounts.create(new AccountKey(otherStudent, course),
                UUID.randomUUID().toString(), USER).getAccountId());
        try {
            send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-42", "1", "\"ALL\""));
            send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-42", "1", "\"ALL\"")
                    .replace(student, otherStudent));
            awaitItem(order);
            waitUntil(() -> count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                    otherAccount.toString(), order) >= 1);

            assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                    accountId.toString(), order));
            assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                    otherAccount.toString(), order));
        } finally {
            jdbc.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", otherAccount.toString());
            jdbc.update("DELETE FROM inventory_items WHERE account_id = ?", otherAccount.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", otherAccount.toString());
        }
    }

    @Test
    @DisplayName("Cuenta inactiva: se contesta ITEM_CREDIT_FAILED y el mismo mensaje, reentregado al reactivarla, no acredita")
    void anInactiveAccountIsAnsweredAndARedeliveryAfterItIsBackDoesNotCredit() throws Exception {
        // #521, MSG-05: Market cancelled the order with the first answer, so a redelivery
        // must not leave the student with the item and the coins.
        String eventId = newEvent();
        String order = UUID.randomUUID().toString();
        String message = itemConfirmed(eventId, order, "cat-1", "1", "\"ALL\"");
        jdbc.update("UPDATE student_accounts SET is_active = 0 WHERE id = ?", accountId.toString());

        send(MARKET_EVENTS, message);
        awaitFailure(order);
        relay.publishPending();
        JsonNode failed = published(order, "ITEM_CREDIT_FAILED", 1).get(0).get("payload");
        assertEquals("ACCOUNT_INACTIVE", failed.get("reason").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", accountId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", eventId));

        jdbc.update("UPDATE student_accounts SET is_active = 1 WHERE id = ?", accountId.toString());
        send(MARKET_EVENTS, message);
        // Same partition key: the marker is processed after the redelivered message.
        String marker = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), marker, "cat-2", "1", "\"ALL\""));
        awaitItem(marker);

        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                accountId.toString(), order));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'ITEM_CREDIT_FAILED' "
                + "AND aggregate_id = ?", order));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'ITEM_CREDITED' "
                + "AND payload LIKE ?", "%" + order + "%"));
    }

    @Test
    @DisplayName("Un boost por tiempo se acredita sin activar (sin vencimiento) y se contesta ITEM_CREDITED, sin ir al DLT")
    void aTimeBasedBoostIsCreditedNotActivatedYet() throws Exception {
        String eventId = newEvent();
        String order = UUID.randomUUID().toString();

        send(MARKET_EVENTS, timeBasedConfirmed(eventId, order, "60"));
        UUID item = awaitItem(order);
        relay.publishPending();

        published(order, "ITEM_CREDITED", 1);
        assertNull(findIn(MARKET_DLT, eventId, 5_000), "un boost por tiempo no va al DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'ITEM_CREDIT_FAILED' "
                + "AND aggregate_id = ?", order));
        assertEquals(60, jdbc.queryForObject("SELECT duration_minutes FROM inventory_items WHERE id = ?",
                Integer.class, item.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND max_charges IS NULL "
                + "AND remaining_uses IS NULL AND expires_datetime IS NULL", item.toString()));
    }

    @Test
    @DisplayName("Un boost por tiempo pasado del tope de un año se contesta INVALID_ITEM, sin acreditar ni ir al DLT")
    void aTimeBasedBoostOverTheLimitIsAnsweredWithInvalidItem() throws Exception {
        String eventId = newEvent();
        String order = UUID.randomUUID().toString();

        send(MARKET_EVENTS, timeBasedConfirmed(eventId, order, "525601"));
        awaitFailure(order);
        relay.publishPending();

        JsonNode payload = published(order, "ITEM_CREDIT_FAILED", 1).get(0).get("payload");
        assertEquals("INVALID_ITEM", payload.get("reason").asText());
        assertNull(findIn(MARKET_DLT, eventId, 5_000), "no va al DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("El mismo mensaje que falla entregado dos veces se contesta una sola vez")
    void aRedeliveredFailingMessageIsAnsweredOnce() throws Exception {
        String order = UUID.randomUUID().toString();
        String message = itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\"")
                .replace(",\"effect\":\"ABSORB_FAILURE\"", ",\"effect\":\"\"");

        send(MARKET_EVENTS, message);
        awaitFailure(order);
        send(MARKET_EVENTS, message);
        // Same partition key: the marker is processed after the repeated message.
        String marker = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), marker, "cat-2", "1", "\"ALL\""));
        awaitItem(marker);

        relay.publishPending();
        JsonNode payload = published(order, "ITEM_CREDIT_FAILED", 1).get(0).get("payload");
        assertEquals("INVALID_ITEM", payload.get("reason").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'ITEM_CREDIT_FAILED' "
                + "AND aggregate_id = ?", order));
    }

    @Test
    @DisplayName("Un eventType ajeno en market.events se ignora: ni acredita ni va al DLT")
    void aForeignEventTypeIsIgnored() throws Exception {
        String eventId = newEvent();
        send(MARKET_EVENTS, "{\"event_id\":\"" + eventId + "\",\"event_type\":\"PURCHASE_CONFIRMED\","
                + "\"event_version\":1,\"timestamp\":\"2026-10-11T12:00:00Z\",\"producer\":\"" + MARKET + "\","
                + "\"payload\":{\"student_id\":\"" + student + "\"}}");
        // A later valid message proves the partition was not blocked.
        String order = UUID.randomUUID().toString();
        send(MARKET_EVENTS, itemConfirmed(newEvent(), order, "cat-1", "1", "\"ALL\""));
        awaitItem(order);

        assertNull(findIn(MARKET_DLT, eventId, 5_000), "un tipo ajeno nunca va al DLT");
        assertEquals(0, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", eventId));
    }

    private String newEvent() {
        String eventId = UUID.randomUUID().toString();
        eventIds.add(eventId);
        return eventId;
    }

    private String accountKey() {
        return student + ":" + course;
    }

    private String itemConfirmed(String eventId, String order, String catalogItemId, String maxCharges,
                                 String scope) {
        String charges = maxCharges == null ? "" : ",\"max_charges\":" + maxCharges;
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"ITEM_CONFIRMED\",\"event_version\":1,"
                + "\"timestamp\":\"2026-10-11T12:00:00Z\",\"producer\":\"" + MARKET + "\",\"payload\":{"
                + "\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\",\"order_id\":\"" + order
                + "\",\"catalog_item_id\":\"" + catalogItemId + "\",\"item_name\":\"Escudo\","
                + "\"item_type\":\"SHIELD\",\"effect\":\"ABSORB_FAILURE\""
                + charges + ",\"applicable_challenge_scope\":" + scope + ",\"usable_in_exams\":true}}";
    }

    private String timeBasedConfirmed(String eventId, String order, String durationMinutes) {
        return itemConfirmed(eventId, order, "cat-9", "1", "\"ALL\"").replace(
                "\"item_type\":\"SHIELD\",\"effect\":\"ABSORB_FAILURE\",\"max_charges\":1",
                "\"item_type\":\"BOOST_XP\",\"effect\":\"BOOST_XP\",\"max_charges\":null,"
                        + "\"duration_minutes\":" + durationMinutes + ",\"multiplier\":1.5");
    }

    private String revokeCommand(String eventId, String order, String reason) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"ITEM_REVOKE_REQUESTED\","
                + "\"event_version\":1,\"timestamp\":\"2026-10-11T12:00:00Z\",\"producer\":\"" + MARKET
                + "\",\"payload\":{\"correlation_id\":\"" + eventId + "\",\"order_id\":\"" + order
                + "\",\"student_id\":\"" + student + "\",\"course_id\":\"" + course
                + "\",\"revoke_reason\":\"" + reason + "\"}}";
    }

    private String equipCommand(String eventId, String eventType, UUID item) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + eventType + "\",\"event_version\":1,"
                + "\"timestamp\":\"2026-10-11T12:00:00Z\",\"producer\":\"" + ROADMAP + "\",\"payload\":{"
                + "\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\","
                + "\"item_instance_ids\":[\"" + item + "\"],\"row\":\"PRACTICAL\"}}";
    }

    private void awaitFailure(String order) throws InterruptedException {
        waitUntil(() -> count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'ITEM_CREDIT_FAILED' "
                + "AND aggregate_id = ?", order) >= 1);
    }

    private UUID awaitItem(String order) throws InterruptedException {
        waitUntil(() -> count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                accountId.toString(), order) >= 1);
        return UUID.fromString(jdbc.queryForObject("SELECT id FROM inventory_items WHERE account_id = ? "
                + "AND order_id = ?", String.class, accountId.toString(), order));
    }

    private String statusOf(UUID item) {
        return jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class,
                item.toString());
    }

    private JsonNode reply(String commandId, String eventType) throws Exception {
        waitUntil(() -> count("SELECT COUNT(*) FROM processed_events WHERE event_id = ? "
                + "AND result_payload IS NOT NULL", commandId) == 1);
        relay.publishPending();
        return published(commandId, eventType, 1).get(0).get("payload");
    }

    private void send(String topic, String json) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(TestOrganizations.kafkaRecord(topic, accountKey(), json)).get(30, TimeUnit.SECONDS);
        }
    }

    private List<JsonNode> published(String marker, String eventType, int expected) throws Exception {
        List<JsonNode> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = consumer(ACCOUNTING_EVENTS)) {
            long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
            while (found.size() < expected && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                    if (record.value() == null || !record.value().contains(marker)) {
                        continue;
                    }
                    JsonNode message = mapper.readTree(record.value());
                    if (eventType.equals(message.get("event_type").asText())) {
                        assertEquals(accountKey(), record.key(), "message key");
                        found.add(message);
                    }
                }
            }
        }
        assertEquals(expected, found.size(), eventType + " for " + marker + " on " + ACCOUNTING_EVENTS);
        return found;
    }

    private ConsumerRecord<String, String> findIn(String topic, String marker, long timeoutMillis) {
        try (KafkaConsumer<String, String> consumer = consumer(topic)) {
            long deadline = System.currentTimeMillis() + timeoutMillis;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                    if (record.value() != null && record.value().contains(marker)) {
                        return record;
                    }
                }
            }
        }
        return null;
    }

    private KafkaConsumer<String, String> consumer(String topic) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        KafkaConsumer<String, String> consumer =
                new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of(topic));
        return consumer;
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(200);
        }
        throw new AssertionError("condition not met within " + TIMEOUT_MILLIS + " ms");
    }
}
