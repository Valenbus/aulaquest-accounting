package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.messaging.DeadLetterMetricsRecoverer;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.util.AopTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Scenario 38, part 2: what the real listener does with a closure of
 * Motor that Accounting refuses or cannot read, and what leaves through
 * the relay. Same broker, group and Spring context as
 * {@link ChallengeSettlementKafkaMySqlIntegrationTest}. Each test has its
 * own account and reads counters as a difference taken before publishing.
 */
class ChallengeRejectionsKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    private static final String LIQUIDATION_REJECTED = "LIQUIDATION_REJECTED";
    private static final String LIQUIDATION_APPLIED = "LIQUIDATION_APPLIED";
    private static final String CHALLENGE_ABORTED = "CHALLENGE_ABORTED";
    private static final String PRODUCER = "tema-08-accounting-service";
    private static final String LISTENER_ID = "accounting-challenges";

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    /** Counters of the listener, read right before publishing. */
    private record Baseline(double handled, double failed, double deadLetters) {
    }

    private Baseline baseline() {
        return new Baseline(inbound("handled"), inbound("failed"), deadLetters());
    }

    // ---- T4 ----------------------------------------------------------

    @Test
    void anApprovedClosureOfAnInactiveAccountIsRejectedWithoutRetriesNorDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        deactivate(account);
        String attempt = UUID.randomUUID().toString();
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, attempt, "APPROVED", "50.00", null));
        Map<String, Integer> before = outboxEventTypes(account);
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        clearInvocations(coinsCreditSpy);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            Baseline start = baseline();

            send(CHALLENGES_EVENTS, account.partitionKey(), json);
            awaitGroupCaughtUp(CHALLENGES_EVENTS);

            assertRejection(account, attempt, eventId, "ACCOUNT_INACTIVE", CHALLENGE_COMPLETED);
            assertEquals(coinRows, ledgerRows("coins_ledgers", account), "coins ledger rows");
            assertEquals(lifeRows, ledgerRows("lives_ledgers", account), "lives ledger rows");
            assertEquals(0, holdCount(account), "life holds");
            // A retry would call the credit again: it was never reached.
            verify(coinsCreditSpy, never()).applyChallengeCredit(any(), any(), any(), any());
            assertNoRetryNoDlt(start, eventId);
            assertRejectionAudit(audit, eventId, attempt, "ACCOUNT_INACTIVE");
        }
        assertPublished(account, before, Map.of(LIQUIDATION_REJECTED, 1));
    }

    // ---- T5 ----------------------------------------------------------

    @Test
    void theRelayPublishesWhatTheSettlementLeftInTheOutbox() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, attempt, "APPROVED", "50.00", item));

        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        // The settlement wrote the rows, but nothing has left yet.
        for (String type : List.of("BALANCE_CREDITED", LIQUIDATION_APPLIED)) {
            assertEquals(1, outboxRows(account, type, false), type + " rows waiting in the outbox");
            assertEquals(0, outboxRows(account, type, true), type + " rows already published");
        }
        assertEquals(0, messagesUpToNow(ACCOUNTING_EVENTS, account.student()).size(),
                "messages of the account in " + ACCOUNTING_EVENTS + " before the relay");
        Map<TopicPartition, Long> mark = endOffsets(ACCOUNTING_EVENTS);
        double published = sum(MessagingMetrics.OUTBOX_PUBLISH, "result", "published");

        // The relay publishes every pending row, not only these:
        // keep going until ours are out.
        waitUntil(() -> "outbox rows of " + account.partitionKey() + " marked as published",
                () -> {
                    relay.publishPending();
                    return outboxRows(account, "BALANCE_CREDITED", true) == 1
                            && outboxRows(account, LIQUIDATION_APPLIED, true) == 1;
                });

        // Limit: published_at is written only after the broker confirms, but
        // this test cannot see that order. The relay tests cover it.
        assertTrue(sum(MessagingMetrics.OUTBOX_PUBLISH, "result", "published") - published >= 2,
                "publications counted as published, at least our two rows");
        for (String type : List.of("BALANCE_CREDITED", LIQUIDATION_APPLIED)) {
            ConsumerRecord<String, String> record =
                    awaitRecords(ACCOUNTING_EVENTS, mark, account.student(), type, 1).get(0);
            assertEquals(account.partitionKey(), record.key(), type + " key");
            JsonNode message = mapper.readTree(record.value());
            assertEquals(1, message.path("event_version").asInt(), type + " eventVersion");
            assertEquals(PRODUCER, message.path("producer").asText(), type + " producer");
            assertNotEquals(eventId, message.path("event_id").asText(), type + " has its own eventId");
            if (LIQUIDATION_APPLIED.equals(type)) {
                assertEquals(eventId, message.path("payload").path("correlation_id").asText(),
                        "correlationId of " + type);
            }
        }
    }

    // ---- T6 ----------------------------------------------------------

    @Test
    void anEnvelopeWithoutEventIdGoesStraightToTheDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String json = """
                {"event_type": "CHALLENGE_COMPLETED", "event_version": 1, "timestamp": "2026-09-28T12:00:00Z",
                 "producer": "%s", "payload": %s}
                """.formatted(MOTOR, completed(account, attempt, "APPROVED", "50.00", null));

        // No eventId, so the audit line cannot name one.
        assertMalformedGoesToTheDlt(account, json, attempt, "-");
    }

    @Test
    void aPayloadWithoutAttemptIdGoesStraightToTheDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String payload = completed(account, attempt, "APPROVED", "50.00", null);
        String withoutAttempt = payload.replace("\"id_attempt\": \"" + attempt + "\",", "");
        assertNotEquals(payload, withoutAttempt, "the test payload must lose its attemptId");

        assertMalformedGoesToTheDlt(account, envelope(eventId, CHALLENGE_COMPLETED, MOTOR, withoutAttempt),
                eventId, eventId);
    }

    private void assertMalformedGoesToTheDlt(Fixture account, String json, String marker, String reference)
            throws Exception {
        Map<String, Integer> before = outboxEventTypes(account);
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        long processed = processedEventsCount();

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            Baseline start = baseline();
            double malformed = inbound("malformed");
            double malformedDlt = malformedDeadLetters();
            Map<TopicPartition, Long> mark = endOffsets(CHALLENGES_DLT);

            send(CHALLENGES_EVENTS, account.partitionKey(), json);
            assertEquals(1, awaitMessages(CHALLENGES_DLT, mark, marker, CHALLENGE_COMPLETED, 1).size());
            // The audit line is the last thing the recoverer writes.
            waitUntil(() -> "an " + DeadLetterMetricsRecoverer.AUDIT_ACTION + " line; seen "
                    + audit.lines(DeadLetterMetricsRecoverer.AUDIT_ACTION), () -> !deadLetterLines(audit).isEmpty());

            // 1, not 3: a malformed message is not retried.
            assertEquals(1, inbound("malformed") - malformed, "malformed messages");
            assertEquals(0, inbound("failed") - start.failed(), "failed deliveries");
            assertEquals(1, deadLetters() - start.deadLetters(), "messages sent to the DLT");
            assertEquals(1, malformedDeadLetters() - malformedDlt, "DLT messages with reason malformed");
            List<String> lines = deadLetterLines(audit);
            assertEquals(1, lines.size(), "audit lines " + lines);
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals("MALFORMED", fields.get("reason"));
            assertEquals(reference, fields.get("reference"), "reference of the audit line");
        }
        assertEquals(processed, processedEventsCount(), "idempotency rows");
        assertEquals(coinRows, ledgerRows("coins_ledgers", account), "coins ledger rows");
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account), "lives ledger rows");
        assertPublished(account, before, Map.of());
    }

    private double malformedDeadLetters() {
        return sum(MessagingMetrics.DEAD_LETTER, "topic", CHALLENGES_EVENTS, "reason", "malformed");
    }

    private static List<String> deadLetterLines(AuditLogCapture audit) {
        return audit.lines(DeadLetterMetricsRecoverer.AUDIT_ACTION).stream()
                .filter(line -> line.contains("topic=" + CHALLENGES_EVENTS)).toList();
    }

    // ---- T7 ----------------------------------------------------------

    @Test
    void anAbortOfAnAccountThatDoesNotExistIsRejectedWithoutRetriesNorDlt() throws Exception {
        Fixture ghost = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String attempt = UUID.randomUUID().toString();
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_ABORTED, MOTOR, aborted(ghost, attempt));
        Map<String, Integer> before = outboxEventTypes(ghost);
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            Baseline start = baseline();

            send(CHALLENGES_EVENTS, ghost.partitionKey(), json);
            awaitGroupCaughtUp(CHALLENGES_EVENTS);

            assertRejection(ghost, attempt, eventId, "ACCOUNT_NOT_FOUND", CHALLENGE_ABORTED);
            assertNoRetryNoDlt(start, eventId);
            assertRejectionAudit(audit, eventId, attempt, "ACCOUNT_NOT_FOUND");
            assertPublished(ghost, before, Map.of(LIQUIDATION_REJECTED, 1));
        } finally {
            // There is no account to clean through, so the rejection is deleted here.
            deleteOutboxOf(ghost);
        }
    }

    @Test
    void anAbortThroughTheBrokerReleasesTheHoldWithoutRetriesNorDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_ABORTED, MOTOR, aborted(account, attempt));
        Map<String, Integer> before = outboxEventTypes(account);
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        Baseline start = baseline();

        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals("RELEASED", holdStatus(account, attempt), "hold status");
        assertEquals(CHALLENGE_ABORTED, holdReleaseReason(account, attempt), "release reason");
        assertEquals("EQUIPPED", itemStatus(item), "item status");
        assertEquals(coinRows, ledgerRows("coins_ledgers", account), "coins ledger rows");
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account), "lives ledger rows");
        assertRegistered(eventId, CHALLENGE_ABORTED);
        assertNoRetryNoDlt(start, eventId);
        assertPublished(account, before, Map.of("LIFE_HOLD_RELEASED", 1, LIQUIDATION_APPLIED, 1));
    }

    // A technical failure rolls back the whole attempt, idempotency row
    // included: the retry releases the hold once and publishes it once.
    @Test
    void anAbortThatFailsOnceIsRetriedAndReleasesTheHoldOnlyOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_ABORTED, MOTOR, aborted(account, attempt));
        Map<String, Integer> before = outboxEventTypes(account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        // Stubbed behind the transactional proxy: through it, MANDATORY
        // would run before the stub.
        LifeHoldTransactionService rawSpy = AopTestUtils.getUltimateTargetObject(lifeHoldSpy);
        doThrow(new IllegalStateException("simulated failure")).doCallRealMethod()
                .when(rawSpy).releaseForChallengeCancellation(any(), any());
        Baseline start = baseline();
        try {
            send(CHALLENGES_EVENTS, account.partitionKey(), json);
            awaitGroupCaughtUp(CHALLENGES_EVENTS);
        } finally {
            reset(rawSpy);
        }

        assertEquals(1, inbound("failed") - start.failed(), "failed deliveries");
        assertEquals(1, inbound("handled") - start.handled(), "messages handled");
        assertEquals(0, deadLetters() - start.deadLetters(), "messages sent to the DLT");
        assertEquals("RELEASED", holdStatus(account, attempt), "hold status");
        assertEquals(CHALLENGE_ABORTED, holdReleaseReason(account, attempt), "release reason");
        assertEquals("EQUIPPED", itemStatus(item), "item status");
        assertEquals(0, intColumn(account, "reserved_lives"), "reserved lives");
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account), "lives ledger rows");
        assertRegistered(eventId, CHALLENGE_ABORTED);
        assertPublished(account, before, Map.of("LIFE_HOLD_RELEASED", 1, LIQUIDATION_APPLIED, 1));
    }

    // deactivate() only clears is_active (see the base class): the PENDING
    // hold stays, so the rejection must leave it and the item untouched.
    @Test
    void anAbortOfAnInactiveAccountThroughTheBrokerIsRejectedWithoutRetriesNorDlt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        deactivate(account);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_ABORTED, MOTOR, aborted(account, attempt));
        Map<String, Integer> before = outboxEventTypes(account);
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            Baseline start = baseline();

            send(CHALLENGES_EVENTS, account.partitionKey(), json);
            awaitGroupCaughtUp(CHALLENGES_EVENTS);

            assertRejection(account, attempt, eventId, "ACCOUNT_INACTIVE", CHALLENGE_ABORTED);
            assertNoRetryNoDlt(start, eventId);
            assertRejectionAudit(audit, eventId, attempt, "ACCOUNT_INACTIVE");
        }
        assertEquals("PENDING", holdStatus(account, attempt), "hold status");
        assertEquals("RESERVED", itemStatus(item), "item status");
        assertEquals(coinRows, ledgerRows("coins_ledgers", account), "coins ledger rows");
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account), "lives ledger rows");
        assertPublished(account, before, Map.of(LIQUIDATION_REJECTED, 1));
    }

    // ---- T8 ----------------------------------------------------------

    @Test
    void anEventTypeAccountingDoesNotHandleIsIgnoredAndConfirmed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, "CHALLENGE_SOMETHING_ELSE", MOTOR,
                completed(account, attempt, "APPROVED", "50.00", null));
        Map<String, Integer> before = outboxEventTypes(account);
        int coinRows = ledgerRows("coins_ledgers", account);
        int lifeRows = ledgerRows("lives_ledgers", account);
        long processed = processedEventsCount();
        Baseline start = baseline();
        double ignored = inbound("ignored");
        double malformed = inbound("malformed");

        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, inbound("ignored") - ignored, "messages ignored");
        assertEquals(0, inbound("malformed") - malformed, "malformed messages");
        assertEquals(0, inbound("handled") - start.handled(), "messages handled");
        assertEquals(0, inbound("failed") - start.failed(), "failed deliveries");
        assertEquals(0, deadLetters() - start.deadLetters(), "messages sent to the DLT");
        assertEquals(0, messagesUpToNow(CHALLENGES_DLT, eventId).size(), "messages in " + CHALLENGES_DLT);
        assertFalse(isRegistered(eventId), "an ignored message leaves no idempotency row");
        assertEquals(processed, processedEventsCount(), "idempotency rows");
        assertEquals(coinRows, ledgerRows("coins_ledgers", account), "coins ledger rows");
        assertEquals(lifeRows, ledgerRows("lives_ledgers", account), "lives ledger rows");
        assertPublished(account, before, Map.of());
    }

    // ---- T9 ----------------------------------------------------------

    /**
     * Pins the offset-commit contract by configuration, not by behavior:
     * it fails if the container goes back to auto-commit (the mutation
     * enable.auto.commit=true), to another ack mode, or loses the group
     * or the earliest reset.
     */
    /**
     * #440: challenges.events corre en su propio listener, asi la espera a
     * Cursos por PAR-12 no frena a los comandos de Mercado. Falla si el
     * topico vuelve al listener comun.
     */
    @Test
    void challengesEventsHasItsOwnListenerApartFromTheCommonOne() {
        MessageListenerContainer challenges = listenerRegistry.getListenerContainer(LISTENER_ID);
        MessageListenerContainer common = listenerRegistry.getListenerContainer("accounting-inbound");

        assertNotNull(challenges, "listener container " + LISTENER_ID);
        assertNotNull(common, "listener container accounting-inbound");
        assertEquals(List.of(CHALLENGES_EVENTS), List.of(challenges.getContainerProperties().getTopics()));
        assertFalse(List.of(common.getContainerProperties().getTopics()).contains(CHALLENGES_EVENTS),
                "the common listener must not take challenges.events");
        assertEquals(GROUP, challenges.getGroupId(), "same consumer group as the rest of Accounting");
    }

    @Test
    void theListenerCommitsAfterItsHandlerAndNeverAutoCommits() {
        MessageListenerContainer container = listenerRegistry.getListenerContainer(LISTENER_ID);

        assertNotNull(container, "listener container " + LISTENER_ID);
        ContainerProperties properties = container.getContainerProperties();
        Properties consumer = properties.getKafkaConsumerProperties();
        // SCALE-05 (#522): un commit por lectura, siempre despues de procesar.
        assertEquals(ContainerProperties.AckMode.BATCH, properties.getAckMode(), "ack mode");
        assertEquals("false", consumer.getProperty("enable.auto.commit"), "enable.auto.commit");
        assertEquals("earliest", consumer.getProperty("auto.offset.reset"), "auto.offset.reset");
        assertEquals(GROUP, container.getGroupId(), "consumer group");
    }

    // ---- shared assertions -------------------------------------------

    /** The rejection in the outbox, the idempotency row and the answer to Motor. */
    private void assertRejection(Fixture account, String attempt, String eventId, String reason,
                                 String eventType) throws Exception {
        JsonNode payload = rejectionPayload(account, attempt);
        assertEquals(reason, payload.path("reason").asText(), "reason of the rejection");
        assertEquals(eventId, payload.path("correlation_id").asText(), "correlationId");
        assertEquals(attempt, payload.path("attempt_id").asText(), "attemptId");
        assertRegistered(eventId, eventType);
    }

    /** One handled message, no failed delivery, nothing in the DLT. */
    private void assertNoRetryNoDlt(Baseline start, String eventId) throws Exception {
        assertEquals(1, inbound("handled") - start.handled(), "messages handled");
        assertEquals(0, inbound("failed") - start.failed(), "failed deliveries");
        assertEquals(0, deadLetters() - start.deadLetters(), "messages sent to the DLT");
        assertEquals(0, messagesUpToNow(CHALLENGES_DLT, eventId).size(), "messages in " + CHALLENGES_DLT);
    }

    /** Exactly one audit line of the rejection, written by the service of Motor. */
    private static void assertRejectionAudit(AuditLogCapture audit, String eventId, String attempt,
                                             String reason) {
        List<String> lines = audit.lines(LIQUIDATION_REJECTED).stream()
                .filter(line -> line.contains("eventId=" + eventId)).toList();
        assertEquals(1, lines.size(), "audit lines " + LIQUIDATION_REJECTED + " for " + eventId + ": "
                + audit.lines(LIQUIDATION_REJECTED));
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("REJECTED", fields.get("result"), "result");
        assertEquals(reason, fields.get("reason"), "reason");
        assertEquals("SERVICE", fields.get("actorType"), "actorType");
        assertEquals(MOTOR, fields.get("actor"), "actor");
        assertEquals(attempt, fields.get("reference"), "reference");
    }
}
