package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.AopTestUtils;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A closure of Motor that runs out of retries on a technical failure is answered with
 * TECHNICAL_FAILURE, and the answer does not register the event_id: Motor sends the closure again
 * with the same one, and that second delivery has to be processed. The risk of a double closure is
 * covered by challenge_settlements: after the closure was written, any other event_id is refused.
 */
class ChallengeTechnicalFailureMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String LIQUIDATION_REJECTED = "LIQUIDATION_REJECTED";

    @Test
    void aClosureThatRanOutOfRetriesIsAnsweredAndTheResentOneWithTheSameEventIdSettlesOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String raw = envelope(eventId, "CHALLENGE_COMPLETED",
                completed(account, attempt, "APPROVED", "50.00", null));
        doThrow(new IllegalStateException("simulated failure")).when(coinsCreditSpy)
                .applyChallengeCredit(any(), any(), any(), any());
        try {
            assertThrows(RuntimeException.class, () -> dispatcher.dispatch(CHALLENGES_EVENTS,
                    account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID));
        } finally {
            reset(coinsCreditSpy);
        }
        assertFalse(isRegistered(eventId), "a technical failure registers nothing: it is retried");

        dispatcher.onRetriesExhausted(exhausted(account, raw), new IllegalStateException("retries exhausted"));

        assertAll(
                () -> assertEquals(List.of("TECHNICAL_FAILURE"), rejectionReasons(account)),
                () -> assertEquals(eventId, rejectionCorrelationIds(account).get(0)),
                () -> assertFalse(isRegistered(eventId), "the answer leaves the event_id free"),
                () -> assertEquals(0, settlementRows(account, attempt)),
                () -> assertBalance(account, "0.00"));

        // Motor sends the closure again with the same event_id: it is processed as a new one.
        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID);

        assertAll(
                () -> assertTrue(isRegistered(eventId)),
                () -> assertEquals(1, settlementRows(account, attempt)),
                () -> assertBalance(account, "50.00"),
                () -> assertEquals(1, outboxEventTypes(account).get("LIQUIDATION_APPLIED")));

        // A third delivery of that same event_id is now a duplicate.
        Map<String, Integer> afterSettling = outboxEventTypes(account);
        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID);
        assertPublished(account, afterSettling, Map.of());
        assertBalance(account, "50.00");
    }

    @Test
    void aSecondClosureWithAnotherEventIdAfterTheSettlementIsRefusedAndCreditsNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String first = trackEvent(UUID.randomUUID().toString());
        String raw = envelope(first, "CHALLENGE_COMPLETED", completed(account, attempt, "APPROVED", "50.00", null));
        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID);
        assertBalance(account, "50.00");

        // The answer of a failure that arrived after the closure was written, and a resend with a new id.
        dispatcher.onRetriesExhausted(exhausted(account, raw), new IllegalStateException("retries exhausted"));
        String resent = trackEvent(UUID.randomUUID().toString());
        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(),
                envelope(resent, "CHALLENGE_COMPLETED", completed(account, attempt, "APPROVED", "50.00", null)),
                TestOrganizations.TEST_ORGANIZATION_ID);

        assertAll(
                () -> assertEquals(List.of("TECHNICAL_FAILURE", "ATTEMPT_ALREADY_SETTLED"),
                        rejectionReasons(account)),
                () -> assertEquals(1, settlementRows(account, attempt)),
                () -> assertBalance(account, "50.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT")));
    }

    @Test
    void anAbortThatRanOutOfRetriesIsAnsweredAndTheResentOneReleasesTheHoldOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String raw = envelope(eventId, "CHALLENGE_ABORTED", aborted(account, attempt));
        // Stubbed behind the transactional proxy: through it, MANDATORY would run before the stub.
        LifeHoldTransactionService rawSpy = AopTestUtils.getUltimateTargetObject(lifeHoldSpy);
        doThrow(new IllegalStateException("simulated failure")).when(rawSpy)
                .releaseForChallengeCancellation(any(), any());
        try {
            assertThrows(RuntimeException.class, () -> dispatcher.dispatch(CHALLENGES_EVENTS,
                    account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID));
        } finally {
            reset(rawSpy);
        }

        dispatcher.onRetriesExhausted(exhausted(account, raw), new IllegalStateException("retries exhausted"));

        assertAll(
                () -> assertEquals(List.of("TECHNICAL_FAILURE"), rejectionReasons(account)),
                () -> assertFalse(isRegistered(eventId)),
                () -> assertEquals("PENDING", holdStatus(account, attempt)),
                () -> assertEquals(0, settlementRows(account, attempt)));

        dispatcher.dispatch(CHALLENGES_EVENTS, account.partitionKey(), raw, TestOrganizations.TEST_ORGANIZATION_ID);

        assertAll(
                () -> assertTrue(isRegistered(eventId)),
                () -> assertEquals("RELEASED", holdStatus(account, attempt)),
                () -> assertEquals(1, settlementRows(account, attempt)),
                () -> assertEquals(1, outboxEventTypes(account).get("LIQUIDATION_APPLIED")));
    }

    private static String envelope(String eventId, String eventType, String payload) {
        return """
                {"event_id": "%s", "event_type": "%s", "event_version": 1,
                 "timestamp": "2026-09-28T12:00:00Z", "producer": "%s", "payload": %s}
                """.formatted(eventId, eventType, MOTOR, payload);
    }

    private static ConsumerRecord<String, String> exhausted(Fixture account, String raw) {
        ConsumerRecord<String, String> record = new ConsumerRecord<>(CHALLENGES_EVENTS, 0, 0L,
                account.partitionKey(), raw);
        record.headers().add(OrganizationContext.KAFKA_HEADER,
                TestOrganizations.TEST_ORGANIZATION_ID.getBytes(StandardCharsets.UTF_8));
        return record;
    }

    /** Reasons of the LIQUIDATION_REJECTED of the account, in the order they were written. */
    private List<String> rejectionReasons(Fixture account) {
        return rejectionPayloads(account).stream().map(payload -> payload.get("reason").asText()).toList();
    }

    private List<String> rejectionCorrelationIds(Fixture account) {
        return rejectionPayloads(account).stream().map(payload -> payload.get("correlation_id").asText()).toList();
    }

    private List<JsonNode> rejectionPayloads(Fixture account) {
        return jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE partition_key = ? AND"
                        + " event_type = ? ORDER BY id", String.class, account.partitionKey(), LIQUIDATION_REJECTED)
                .stream().map(this::read).toList();
    }

    private JsonNode read(String json) {
        try {
            return mapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
