package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What Accounting publishes, read back from a real broker (docs/test-plans/10 OUT-01 and OUT-06): the envelope of
 * every kind of event of an account, and two relays at once that never publish a row twice over the real lock
 * ({@code OutboxRelayLockTest} proves the lock with a simulated JDBC). The keys and headers of the hold commands
 * are in {@code HoldCommandsKafkaIntegrationTest} and {@code CollectiveGoalKafkaIntegrationTest}.
 */
class OutboundWireKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    private static final long WAIT_SECONDS = 60;
    private static final List<String> ENVELOPE = List.of("event_id", "event_type", "event_version", "timestamp",
            "producer", "payload", "organization_id");

    @Autowired
    private OutboxRelay relay;

    // OUT-01
    @Test
    void everyEventOfAnAccountLeavesWithTheAgreedEnvelopeKeyAndOrganization() throws Exception {
        Fixture account = account(1);
        String attempt = UUID.randomUUID().toString();
        String closure = completed(account, attempt, "APPROVED", "20.00", null);
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account, closure);
        dispatch(MARKET_EVENTS, "LIFE_PURCHASE_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "quantity": 1}
                """.formatted(account.student(), account.course(), UUID.randomUUID()));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_REVERSED", MOTOR, account, reversalOf(closure));
        List<String> expectedTypes = List.of("BALANCE_CREDITED", "LIQUIDATION_APPLIED", "LIFE_CREDITED",
                "MOVEMENT_REVERSED", "LIQUIDATION_REVERSED");
        Map<TopicPartition, Long> mark = endOffsets(ACCOUNTING_EVENTS);

        waitUntil(() -> "every event of the account published", () -> {
            relay.publishPending();
            return expectedTypes.stream().allMatch(type -> outboxRows(account, type, true) == 1);
        });

        List<ConsumerRecord<String, String>> records = awaitRecords(ACCOUNTING_EVENTS, mark, account.student(), null,
                expectedTypes.size());
        for (ConsumerRecord<String, String> record : records) {
            JsonNode envelope = mapper.readTree(record.value());
            List<String> fields = new ArrayList<>();
            envelope.fieldNames().forEachRemaining(fields::add);
            String type = envelope.path("event_type").asText();
            assertAll(type,
                    () -> assertEquals(ENVELOPE, fields, "fields, in their order"),
                    () -> assertEquals(1, envelope.path("event_version").asInt()),
                    () -> assertNotNull(Instant.parse(envelope.path("timestamp").asText())),
                    () -> assertEquals("tema-08-accounting-service", envelope.path("producer").asText()),
                    () -> assertEquals(TestOrganizations.TEST_ORGANIZATION_ID,
                            envelope.path("organization_id").asText()),
                    () -> assertEquals(account.partitionKey(), record.key()),
                    () -> assertTrue(expectedTypes.contains(type), type));
        }
    }

    // OUT-06
    @Test
    void twoRelaysAtOnceNeverPublishARowTwice() throws Exception {
        Fixture account = account(1);
        for (int index = 0; index < 20; index++) {
            dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account,
                    completed(account, UUID.randomUUID().toString(), "APPROVED", "1.00", null));
        }
        Map<TopicPartition, Long> mark = endOffsets(ACCOUNTING_EVENTS);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            List<Future<?>> relays = new ArrayList<>();
            for (int index = 0; index < 2; index++) {
                relays.add(pool.submit(() -> {
                    go.await(WAIT_SECONDS, TimeUnit.SECONDS);
                    return relay.publishPending();
                }));
            }
            go.countDown();
            for (Future<?> running : relays) {
                running.get(WAIT_SECONDS, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        waitUntil(() -> "every credit published", () -> {
            relay.publishPending();
            return outboxRows(account, "BALANCE_CREDITED", true) == 20;
        });

        List<JsonNode> published = awaitMessages(ACCOUNTING_EVENTS, mark, account.student(), "BALANCE_CREDITED", 20);
        assertEquals(20, published.stream().map(envelope -> envelope.path("event_id").asText()).distinct().count());
        // Whatever else had to arrive already did: a duplicate would be a 21st message.
        assertEquals(20, messagesUpToNow(ACCOUNTING_EVENTS, account.student()).stream()
                .filter(envelope -> "BALANCE_CREDITED".equals(envelope.path("event_type").asText())).count());
    }
}
