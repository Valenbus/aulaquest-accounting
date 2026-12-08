package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What only a broker shows about inbound messages (docs/test-plans/06 REV-20, 07 LIV-01, 04, 05, 06, 08 and 10
 * MSG-02, 04, 05, 07, 09, 16): the purchase of lives from market.events, the malformed messages that go straight
 * to the DLT, the fields a consumer must tolerate and the order of the messages of one key. The rules are covered
 * at unit level by {@code InboundEventDispatcherTest} and {@code LivesPurchaseIntegrationTest}.
 */
class InboundWireKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    private static final String PURCHASE = "LIFE_PURCHASE_CONFIRMED";
    private static final String MARKET_DLT = MARKET_EVENTS + ".DLT";
    /** accounting.messaging.retry-max-attempts, by default. */
    private static final int DELIVERY_ATTEMPTS = 3;

    @Autowired
    private OutboxRelay relay;

    // ---- purchase of lives -------------------------------------------------------------------

    // LIV-01 and LIV-06
    @Test
    void aPurchasePublishedTwiceCreditsOnceAndItsEventReachesAccountingEvents() throws Exception {
        Fixture account = account(1);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, PURCHASE, MARKET, purchase(account, 1));

        send(MARKET_EVENTS, account.partitionKey(), json);
        send(MARKET_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertAll(
                () -> assertEquals(2, intColumn(account, "current_lives")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_PURCHASE_CREDIT")));
        Map<TopicPartition, Long> mark = endOffsets(ACCOUNTING_EVENTS);
        waitUntil(() -> "LIFE_CREDITED published", () -> {
            relay.publishPending();
            return outboxRows(account, "LIFE_CREDITED", true) == 1;
        });
        ConsumerRecord<String, String> record = awaitRecords(ACCOUNTING_EVENTS, mark, account.student(),
                "LIFE_CREDITED", 1).get(0);
        assertEquals(account.partitionKey(), record.key());
    }

    // LIV-04
    @Test
    void aPurchaseOfAnInactiveAccountIsRejectedOnceWithoutRetriesNorDlt() throws Exception {
        Fixture account = account(1);
        deactivate(account);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, PURCHASE, MARKET, purchase(account, 1));
        double deadLetters = marketDeadLetters();
        double failed = deliveries(MARKET_EVENTS, "failed");

        send(MARKET_EVENTS, account.partitionKey(), json);
        send(MARKET_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertAll(
                () -> assertEquals("ACCOUNT_INACTIVE", outboxPayload(account, "LIFE_PURCHASE_REJECTED")
                        .path("reason").asText(), "exactly one: outboxPayload fails on a second row"),
                () -> assertEquals(eventId, outboxPayload(account, "LIFE_PURCHASE_REJECTED")
                        .path("correlation_id").asText()),
                () -> assertEquals(1, intColumn(account, "current_lives")),
                () -> assertEquals(0, marketDeadLetters() - deadLetters),
                () -> assertEquals(0, deliveries(MARKET_EVENTS, "failed") - failed, "no delivery failed: no retries"));
    }

    // LIV-05
    @Test
    void aPurchaseWhileCoursesIsDownEndsInTheDltAndIsAnsweredAsTechnicalFailure() throws Exception {
        Fixture account = account(1);
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        clearInvocations(lifeParameters);
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<String, Integer> before = outboxEventTypes(account);
        Map<TopicPartition, Long> dlt = endOffsets(MARKET_DLT);

        send(MARKET_EVENTS, account.partitionKey(), envelope(eventId, PURCHASE, MARKET, purchase(account, 1)));
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertEquals(1, awaitMessages(MARKET_DLT, dlt, eventId, PURCHASE, 1).size());
        verify(lifeParameters, times(DELIVERY_ATTEMPTS)).prefetched(account.course());
        assertAll(
                () -> assertEquals(1, intColumn(account, "current_lives")),
                () -> assertFalse(isRegistered(eventId)),
                () -> assertPublished(account, before, Map.of("LIFE_PURCHASE_REJECTED", 1)));
    }

    // LIV-08
    @Test
    void aPurchaseWithoutStudentGoesToTheDlt() throws Exception {
        Fixture account = account(1);
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<TopicPartition, Long> dlt = endOffsets(MARKET_DLT);
        double malformed = deliveries(MARKET_EVENTS, "malformed");

        send(MARKET_EVENTS, account.partitionKey(), envelope(eventId, PURCHASE, MARKET, """
                {"course_id": "%s", "order_id": "%s", "quantity": 1}
                """.formatted(account.course(), UUID.randomUUID())));
        awaitGroupCaughtUp(MARKET_EVENTS);

        assertEquals(1, awaitMessages(MARKET_DLT, dlt, eventId, PURCHASE, 1).size());
        assertEquals(1, deliveries(MARKET_EVENTS, "malformed") - malformed, "delivered once: no retries");
        assertEquals(1, intColumn(account, "current_lives"));
    }

    // ---- malformed messages ------------------------------------------------------------------

    // MSG-02
    @Test
    void aMessageThatIsNotJsonGoesToTheDlt() throws Exception {
        String marker = UUID.randomUUID().toString();
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);
        double malformed = deliveries(CHALLENGES_EVENTS, "malformed");

        send(CHALLENGES_EVENTS, marker, "this is not json " + marker);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitRecords(CHALLENGES_DLT, dlt, marker, null, 1).size());
        assertEquals(1, deliveries(CHALLENGES_EVENTS, "malformed") - malformed, "delivered once: no retries");
    }

    // MSG-03
    @Test
    void anEnvelopeWithoutAValidEventIdGoesToTheDltWithoutRetries() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        for (String eventId : List.of("", "\"event_id\": \"not-a-uuid\",")) {
            String marker = UUID.randomUUID().toString();
            Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);
            double malformed = deliveries(CHALLENGES_EVENTS, "malformed");

            send(CHALLENGES_EVENTS, account.partitionKey(), """
                    {%s "event_type": "CHALLENGE_COMPLETED", "event_version": 1, "timestamp": "2026-10-30T12:00:00Z",
                     "producer": "%s", "payload": %s}
                    """.formatted(eventId, MOTOR, completed(account, marker, "APPROVED", "5.00", null)));
            awaitGroupCaughtUp(CHALLENGES_EVENTS);

            assertEquals(1, awaitRecords(CHALLENGES_DLT, dlt, marker, null, 1).size(), eventId);
            assertEquals(1, deliveries(CHALLENGES_EVENTS, "malformed") - malformed, "delivered once: " + eventId);
        }
        assertBalance(account, "0.00");
    }

    // MSG-04
    @Test
    void anEnvelopeWithAMissingOrWrongVersionGoesToTheDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        for (String version : List.of("", "\"event_version\": 2,", "\"event_version\": \"1\",")) {
            String eventId = trackEvent(UUID.randomUUID().toString());
            Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);

            send(CHALLENGES_EVENTS, account.partitionKey(), """
                    {"event_id": "%s", "event_type": "CHALLENGE_COMPLETED", %s "timestamp": "2026-10-30T12:00:00Z",
                     "producer": "%s", "payload": %s}
                    """.formatted(eventId, version, MOTOR,
                    completed(account, UUID.randomUUID().toString(), "APPROVED", "5.00", null)));
            awaitGroupCaughtUp(CHALLENGES_EVENTS);

            assertEquals(1, awaitRecords(CHALLENGES_DLT, dlt, eventId, null, 1).size(), "version: " + version);
        }
        assertBalance(account, "0.00");
    }

    // MSG-05
    @Test
    void anEnvelopeInCamelCaseGoesToTheDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);

        send(CHALLENGES_EVENTS, account.partitionKey(), """
                {"eventId": "%s", "eventType": "CHALLENGE_COMPLETED", "eventVersion": 1,
                 "timestamp": "2026-10-30T12:00:00Z", "producer": "%s", "payload": %s}
                """.formatted(eventId, MOTOR, completed(account, UUID.randomUUID().toString(), "APPROVED", "5.00",
                null)));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitRecords(CHALLENGES_DLT, dlt, eventId, null, 1).size());
        assertBalance(account, "0.00");
    }

    // MSG-07
    @Test
    void theOrganizationFieldAndUnknownFieldsAreTolerated() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String closure = completed(account, UUID.randomUUID().toString(), "APPROVED", "5.00", null);
        String payload = closure.substring(0, closure.lastIndexOf('}')) + ", \"a_new_field\": {\"x\": 1}}";

        sendWithOrganization(CHALLENGES_EVENTS, account.partitionKey(), """
                {"event_id": "%s", "event_type": "CHALLENGE_COMPLETED", "event_version": 1,
                 "timestamp": "2026-10-30T12:00:00Z", "producer": "%s", "payload": %s, "another_field": true,
                 "organization_id": "%s"}
                """.formatted(eventId, MOTOR, payload, TestOrganizations.TEST_ORGANIZATION_ID), null);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertBalance(account, "5.00");
    }

    // MSG-09
    @Test
    void aMessageWithoutOrganizationGoesToTheDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);

        sendWithOrganization(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, UUID.randomUUID().toString(), "APPROVED", "5.00", null)), null);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitRecords(CHALLENGES_DLT, dlt, eventId, null, 1).size());
        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertFalse(isRegistered(eventId)));
    }

    // ---- order and reversal ------------------------------------------------------------------

    // MSG-16: the running balance of the ledger shows the order in which they were applied.
    @Test
    void theMessagesOfOneKeyAreAppliedInTheOrderTheyWerePublished() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        List<String> expected = new ArrayList<>();
        int total = 0;
        for (int amount = 1; amount <= 5; amount++) {
            total += amount;
            expected.add(total + ".00");
            send(CHALLENGES_EVENTS, account.partitionKey(), envelope(trackEvent(UUID.randomUUID().toString()),
                    CHALLENGE_COMPLETED, MOTOR, completed(account, UUID.randomUUID().toString(), "APPROVED",
                            amount + ".00", null)));
        }
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(expected, jdbcTemplate.queryForList("SELECT balance_after FROM coins_ledgers WHERE account_id = ?"
                + " ORDER BY created_datetime", BigDecimal.class, account.id().toString()).stream()
                .map(BigDecimal::toPlainString).toList());
    }

    // REV-20: an attempt without a lost life needs nothing from Courses.
    @Test
    void aReversalWithoutALifeToGiveBackWorksWhileCoursesIsDown() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String closure = completed(account, attempt, "APPROVED", "30.00", null);
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account, closure);
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(trackEvent(UUID.randomUUID().toString()),
                "CHALLENGE_REVERSED", MOTOR, reversalOf(closure)));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")));
    }

    // ---- helpers ---------------------------------------------------------------------------

    private static String purchase(Fixture account, int quantity) {
        return """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": %d}
                """.formatted(account.student(), account.course(), UUID.randomUUID(), quantity);
    }

    private double marketDeadLetters() {
        return sum(MessagingMetrics.DEAD_LETTER, "topic", MARKET_EVENTS);
    }
}
