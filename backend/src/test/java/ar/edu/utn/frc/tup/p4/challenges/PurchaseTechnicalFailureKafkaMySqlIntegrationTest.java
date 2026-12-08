package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyEventIds;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #508 (A2): a purchase of lives or an item from market.events that runs out of retries is
 * answered with TECHNICAL_FAILURE, only if the order is not credited. Real broker and MySQL.
 * The rules alone are covered by the unit tests of the handlers and the reporter.
 */
class PurchaseTechnicalFailureKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    private static final String LIFE_PURCHASE = "LIFE_PURCHASE_CONFIRMED";
    private static final String LIFE_REJECTED = "LIFE_PURCHASE_REJECTED";
    private static final String ITEM_CONFIRMED = "ITEM_CONFIRMED";
    private static final String ITEM_FAILED = "ITEM_CREDIT_FAILED";
    private static final String MARKET_DLT = MARKET_EVENTS + ".DLT";
    /** accounting.messaging.retry-max-attempts, by default. */
    private static final int DELIVERY_ATTEMPTS = 3;
    private static final String TECHNICAL_FAILURE = "TECHNICAL_FAILURE";

    // ---- lives ---------------------------------------------------------------------------

    @Test
    void aLifePurchaseOutOfRetriesIsAnsweredAndItsIncomingIdStaysFree() throws Exception {
        Fixture account = account(1);
        String orderId = UUID.randomUUID().toString();
        String eventId = trackEvent(UUID.randomUUID().toString());
        String answerId = trackEvent(ReplyEventIds.of(LIFE_REJECTED, eventId));
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        Map<String, Integer> before = outboxEventTypes(account);

        exhaust(MARKET_EVENTS, LIFE_PURCHASE, account, eventId, purchase(account, orderId));

        assertAll(
                () -> assertEquals(TECHNICAL_FAILURE, outboxPayload(account, LIFE_REJECTED).path("reason").asText()),
                () -> assertEquals(eventId, outboxPayload(account, LIFE_REJECTED).path("correlation_id").asText()),
                () -> assertEquals(1, intColumn(account, "current_lives")),
                () -> assertFalse(isRegistered(eventId), "the incoming id is not registered"),
                () -> assertTrue(isRegistered(answerId), "the derived id of the answer is"),
                () -> assertPublished(account, before, Map.of(LIFE_REJECTED, 1)));
    }

    @Test
    void aLifePurchaseSentAgainWithANewEventIdCreditsOnce() throws Exception {
        Fixture account = account(1);
        String orderId = UUID.randomUUID().toString();
        String first = trackEvent(UUID.randomUUID().toString());
        trackEvent(ReplyEventIds.of(LIFE_REJECTED, first));
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        exhaust(MARKET_EVENTS, LIFE_PURCHASE, account, first, purchase(account, orderId));
        CohortLivesStub.answer(lifeParameters, CohortLivesStub.DEFAULT_LIVES, CohortLivesStub.DEFAULT_LIVES);
        String second = trackEvent(UUID.randomUUID().toString());
        String third = trackEvent(UUID.randomUUID().toString());

        send(MARKET_EVENTS, account.partitionKey(), envelope(second, LIFE_PURCHASE, MARKET,
                purchase(account, orderId)));
        send(MARKET_EVENTS, account.partitionKey(), envelope(third, LIFE_PURCHASE, MARKET,
                purchase(account, orderId)));
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertAll(
                () -> assertEquals(2, intColumn(account, "current_lives")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_PURCHASE_CREDIT")),
                () -> assertTrue(isRegistered(second), "the resend is processed"));
    }

    @Test
    void aLifePurchaseOfACreditedOrderIsNotAnswered() throws Exception {
        Fixture account = account(1);
        String orderId = UUID.randomUUID().toString();
        String credited = trackEvent(UUID.randomUUID().toString());
        send(MARKET_EVENTS, account.partitionKey(), envelope(credited, LIFE_PURCHASE, MARKET,
                purchase(account, orderId)));
        awaitGroupCaughtUp(MARKET_EVENTS);
        assertEquals(2, intColumn(account, "current_lives"));
        String again = trackEvent(UUID.randomUUID().toString());
        when(lifeParameters.prefetch(account.course())).thenThrow(new LifeParametersUnavailableException());
        Map<String, Integer> before = outboxEventTypes(account);

        exhaust(MARKET_EVENTS, LIFE_PURCHASE, account, again, purchase(account, orderId));

        assertAll(
                () -> assertPublished(account, before, Map.of()),
                () -> assertFalse(isRegistered(again)),
                () -> assertEquals(2, intColumn(account, "current_lives")));
    }

    @Test
    void aLifePurchaseOfAnInactiveOrUnknownAccountIsAnsweredToo() throws Exception {
        Fixture inactive = account(1);
        deactivate(inactive);
        Fixture unknown = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        try {
            for (Fixture account : List.of(inactive, unknown)) {
                String eventId = trackEvent(UUID.randomUUID().toString());
                trackEvent(ReplyEventIds.of(LIFE_REJECTED, eventId));
                when(lifeParameters.prefetch(account.course())).thenThrow(new LifeParametersUnavailableException());

                exhaust(MARKET_EVENTS, LIFE_PURCHASE, account, eventId, purchase(account, UUID.randomUUID().toString()));

                assertEquals(TECHNICAL_FAILURE, outboxPayload(account, LIFE_REJECTED).path("reason").asText());
            }
        } finally {
            deleteOutboxOf(unknown);
        }
    }

    @Test
    void theSameLifePurchaseOutOfRetriesTwiceLeavesOneNotice() throws Exception {
        Fixture account = account(1);
        String eventId = trackEvent(UUID.randomUUID().toString());
        trackEvent(ReplyEventIds.of(LIFE_REJECTED, eventId));
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        Map<String, Integer> before = outboxEventTypes(account);
        String json = envelope(eventId, LIFE_PURCHASE, MARKET, purchase(account, UUID.randomUUID().toString()));
        Map<TopicPartition, Long> dlt = endOffsets(MARKET_DLT);

        send(MARKET_EVENTS, account.partitionKey(), json);
        send(MARKET_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertEquals(2, awaitMessages(MARKET_DLT, dlt, eventId, LIFE_PURCHASE, 2).size());
        assertPublished(account, before, Map.of(LIFE_REJECTED, 1));
    }

    // ---- items ---------------------------------------------------------------------------

    @Test
    void anItemOutOfRetriesIsAnsweredAndItsIncomingIdStaysFree() throws Exception {
        Fixture account = account(1);
        String orderId = UUID.randomUUID().toString();
        String eventId = trackEvent(UUID.randomUUID().toString());
        String answerId = trackEvent(ReplyEventIds.of(ITEM_FAILED, eventId));
        doThrow(new QueryTimeoutException("boom")).when(inventorySpy).creditItem(any(), any());
        Map<String, Integer> before = outboxEventTypes(account);

        exhaust(MARKET_EVENTS, ITEM_CONFIRMED, account, eventId, item(account, orderId));

        verify(inventorySpy, times(DELIVERY_ATTEMPTS)).creditItem(eq(eventId), any());
        assertAll(
                () -> assertEquals(TECHNICAL_FAILURE, outboxPayload(account, ITEM_FAILED).path("reason").asText()),
                () -> assertEquals(orderId, outboxPayload(account, ITEM_FAILED).path("source_reference_id").asText()),
                () -> assertEquals(0, instances(orderId)),
                () -> assertFalse(isRegistered(eventId), "the incoming id is not registered"),
                () -> assertTrue(isRegistered(answerId), "the derived id of the answer is"),
                () -> assertPublished(account, before, Map.of(ITEM_FAILED, 1)));
    }

    @Test
    void anItemSentAgainWithANewEventIdIsCreditedOnce() throws Exception {
        Fixture account = account(1);
        String orderId = UUID.randomUUID().toString();
        String first = trackEvent(UUID.randomUUID().toString());
        trackEvent(ReplyEventIds.of(ITEM_FAILED, first));
        doThrow(new QueryTimeoutException("boom")).when(inventorySpy).creditItem(any(), any());
        exhaust(MARKET_EVENTS, ITEM_CONFIRMED, account, first, item(account, orderId));
        reset(inventorySpy);
        String second = trackEvent(UUID.randomUUID().toString());
        String third = trackEvent(UUID.randomUUID().toString());

        send(MARKET_EVENTS, account.partitionKey(), envelope(second, ITEM_CONFIRMED, MARKET, item(account, orderId)));
        send(MARKET_EVENTS, account.partitionKey(), envelope(third, ITEM_CONFIRMED, MARKET, item(account, orderId)));
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertAll(
                () -> assertEquals(1, instances(orderId), "uq_inventory_items_account_order"),
                () -> assertTrue(isRegistered(second), "the resend is processed"));
    }

    @Test
    void anItemOfACreditedOrRevokedOrderIsNotAnswered() throws Exception {
        Fixture account = account(1);
        String credited = UUID.randomUUID().toString();
        String revoked = UUID.randomUUID().toString();
        for (String order : List.of(credited, revoked)) {
            send(MARKET_EVENTS, account.partitionKey(), envelope(trackEvent(UUID.randomUUID().toString()),
                    ITEM_CONFIRMED, MARKET, item(account, order)));
        }
        awaitGroupCaughtUp(MARKET_EVENTS);
        String revokeId = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "ITEM_REVOKE_REQUESTED", MARKET, account, """
                {"correlation_id": "%s", "order_id": "%s", "student_id": "%s", "course_id": "%s",
                 "revoke_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(revokeId, revoked, account.student(), account.course()), revokeId);
        assertEquals("REVOKED", jdbcTemplate.queryForObject("SELECT status FROM inventory_items WHERE order_id = ?",
                String.class, revoked));
        doThrow(new QueryTimeoutException("boom")).when(inventorySpy).creditItem(any(), any());
        Map<String, Integer> before = outboxEventTypes(account);

        for (String order : List.of(credited, revoked)) {
            String eventId = trackEvent(UUID.randomUUID().toString());
            exhaust(MARKET_EVENTS, ITEM_CONFIRMED, account, eventId, item(account, order));
            assertFalse(isRegistered(eventId));
        }

        assertAll(
                () -> assertPublished(account, before, Map.of()),
                () -> assertEquals(1, instances(credited)),
                () -> assertEquals(1, instances(revoked)));
    }

    @Test
    void anItemOfAnInactiveOrUnknownAccountIsAnsweredToo() throws Exception {
        Fixture inactive = account(1);
        deactivate(inactive);
        Fixture unknown = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        doThrow(new QueryTimeoutException("boom")).when(inventorySpy).creditItem(any(), any());
        try {
            for (Fixture account : List.of(inactive, unknown)) {
                String eventId = trackEvent(UUID.randomUUID().toString());
                trackEvent(ReplyEventIds.of(ITEM_FAILED, eventId));

                exhaust(MARKET_EVENTS, ITEM_CONFIRMED, account, eventId, item(account, UUID.randomUUID().toString()));

                assertEquals(TECHNICAL_FAILURE, outboxPayload(account, ITEM_FAILED).path("reason").asText());
            }
        } finally {
            deleteOutboxOf(unknown);
        }
    }

    @Test
    void theSameItemOutOfRetriesTwiceLeavesOneNotice() throws Exception {
        Fixture account = account(1);
        String eventId = trackEvent(UUID.randomUUID().toString());
        trackEvent(ReplyEventIds.of(ITEM_FAILED, eventId));
        doThrow(new QueryTimeoutException("boom")).when(inventorySpy).creditItem(any(), any());
        Map<String, Integer> before = outboxEventTypes(account);
        String json = envelope(eventId, ITEM_CONFIRMED, MARKET, item(account, UUID.randomUUID().toString()));
        Map<TopicPartition, Long> dlt = endOffsets(MARKET_DLT);

        send(MARKET_EVENTS, account.partitionKey(), json);
        send(MARKET_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertEquals(2, awaitMessages(MARKET_DLT, dlt, eventId, ITEM_CONFIRMED, 2).size());
        assertPublished(account, before, Map.of(ITEM_FAILED, 1));
    }

    // ---- helpers -------------------------------------------------------------------------

    /** Sends one message and waits until it is in the DLT: the answer, if any, is already written. */
    private void exhaust(String topic, String eventType, Fixture account, String eventId, String payload)
            throws Exception {
        Map<TopicPartition, Long> dlt = endOffsets(topic + ".DLT");
        send(topic, account.partitionKey(), envelope(eventId, eventType, MARKET, payload));
        awaitGroupCaughtUp(topic);
        assertEquals(1, awaitMessages(topic + ".DLT", dlt, eventId, eventType, 1).size());
    }

    private int instances(String orderId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items WHERE order_id = ?",
                Integer.class, orderId);
    }

    private static String purchase(Fixture account, String orderId) {
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": 1}
                """.formatted(account.student(), account.course(), orderId);
    }

    private static String item(Fixture account, String orderId) {
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "%s",
                 "item_name": "%s", "item_type": "%s", "effect": "%s", "applicable_challenge_scope": "ALL",
                 "usable_in_exams": true, "max_charges": 1, "multiplier": %s}
                """.formatted(account.student(), account.course(), orderId, SINGLE_CHARGE_ITEM,
                InventoryItemFixtures.defaultItemName(InventoryItemFixtures.BOOST_COINS),
                InventoryItemFixtures.BOOST_COINS, InventoryItemFixtures.BOOST_COINS_EFFECT,
                InventoryItemFixtures.factorFor(InventoryItemFixtures.BOOST_COINS_EFFECT));
    }
}
