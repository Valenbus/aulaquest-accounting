package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.support.AccountInvariants;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The two corrections of a settled attempt, CHALLENGE_REVERSED and CHALLENGE_RESULT_RECTIFIED, over a real
 * broker and the real listener (docs/test-plans/06: REV-01, REV-18, REV-19, RCT-01, RCT-19, RCT-20). Their
 * logic is covered against MySQL by the dispatcher tests; what only a broker shows is here: the answer read
 * back from accounting.events with its key, correlation and organization, a redelivery of the same record,
 * and a technical failure that ends in the DLT without a business answer.
 * <p>The attempt is settled through the dispatcher, as the other flow tests do: what is under test is the
 * correction that comes afterwards.
 */
class ChallengeCorrectionsKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    private static final String REVERSED = "CHALLENGE_REVERSED";
    private static final String RECTIFIED = "CHALLENGE_RESULT_RECTIFIED";

    @Autowired
    private OutboxRelay relay;

    // ---- reversal ----------------------------------------------------------------------------

    // REV-01
    @Test
    void aReversalPublishedToTheBrokerGivesTheCoinsBackAndItsAnswerReachesAccountingEvents() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "50.00", null);
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        String eventId = trackEvent(UUID.randomUUID().toString());
        double reversed = sum(ChallengeLiquidationMetrics.LIQUIDATION, "result", "reversed");

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, REVERSED, MOTOR,
                reversalOf(completed(account, attempt, "APPROVED", "50.00", null))));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")),
                () -> assertRegistered(eventId, REVERSED),
                () -> assertEquals(1, sum(ChallengeLiquidationMetrics.LIQUIDATION, "result", "reversed") - reversed));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);

        JsonNode answer = publishedAnswer(account, attempt, "LIQUIDATION_REVERSED");
        assertEquals(eventId, answer.path("payload").path("correlation_id").asText());
    }

    // REV-18
    @Test
    void aReversalPublishedTwiceWithTheSameEventIdIsAppliedOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settle(account, "APPROVED", "30.00", null);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, REVERSED, MOTOR,
                reversalOf(completed(account, attempt, "APPROVED", "30.00", null)));
        Map<String, Integer> before = outboxEventTypes(account);
        double duplicates = sum(MessagingMetrics.INBOUND_DUPLICATE, "event_type", REVERSED);

        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "COINS_REVERSAL")),
                () -> assertPublished(account, before, Map.of("MOVEMENT_REVERSED", 1, "LIQUIDATION_REVERSED", 1)),
                () -> assertEquals(1, sum(MessagingMetrics.INBOUND_DUPLICATE, "event_type", REVERSED) - duplicates,
                        "the second record is the duplicate"));
    }

    // REV-19 and REV-24: Courses does not answer and there is a lost life to give back. The retries run out,
    // the message goes to the DLT and Motor is told, so the reversal does not stay PENDING there.
    @Test
    void aReversalThatNeedsTheMaximumOfCoursesWhileItIsDownEndsInTheDltAndAnswersATechnicalFailure()
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        clearInvocations(lifeParameters);
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<String, Integer> before = outboxEventTypes(account);
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, REVERSED, MOTOR,
                reversalOf(completed(account, attempt, "DISAPPROVE", "0", null))));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitMessages(CHALLENGES_DLT, dlt, eventId, REVERSED, 1).size());
        verify(lifeParameters, times(3)).prefetched(account.course());
        assertAll("a technical failure is retried, dead-lettered and then answered with its own reason",
                () -> assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives")),
                () -> assertEquals(1, intColumn(account, "total_lives_lost")),
                () -> assertEquals(0, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertRegistered(eventId, REVERSED),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REVERSAL_REJECTED", 1)));
        JsonNode answer = publishedAnswer(account, attempt, "LIQUIDATION_REVERSAL_REJECTED");
        assertEquals("TECHNICAL_FAILURE", answer.path("payload").path("reason").asText());
        assertEquals(eventId, answer.path("payload").path("correlation_id").asText());
    }

    // REV-25: after TECHNICAL_FAILURE Motor marks the reversal REJECTED and the professor asks again, with a
    // new event_id. Courses is back, so the second request is applied.
    @Test
    void aReversalAskedAgainAfterATechnicalFailureIsApplied() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        String first = trackEvent(UUID.randomUUID().toString());
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);
        String closure = reversalOf(completed(account, attempt, "DISAPPROVE", "0", null));
        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(first, REVERSED, MOTOR, closure));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);
        awaitMessages(CHALLENGES_DLT, dlt, first, REVERSED, 1);
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        reset(lifeParameters);
        CohortLivesStub.answer(lifeParameters, CohortLivesStub.DEFAULT_LIVES, CohortLivesStub.DEFAULT_LIVES);
        String second = trackEvent(UUID.randomUUID().toString());

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(second, REVERSED, MOTOR, closure));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, intColumn(account, "total_lives_lost")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "LIFE_REVERSAL")),
                () -> assertRegistered(second, REVERSED),
                () -> assertEquals(1, outboxEventTypes(account).get("LIQUIDATION_REVERSED")),
                () -> assertEquals(1, outboxEventTypes(account).get("LIQUIDATION_REVERSAL_REJECTED")));
    }

    // ---- rectification -----------------------------------------------------------------------

    // RCT-01
    @Test
    void aRectificationPublishedToTheBrokerSpendsTheShieldAndItsAnswerReachesAccountingEvents() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", shield));
        assertEquals("EQUIPPED", itemStatus(shield), "an approval keeps the shield");
        AccountInvariants.Snapshot start = AccountInvariants.snapshot(jdbcTemplate, account.id());
        String eventId = trackEvent(UUID.randomUUID().toString());

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, RECTIFIED, MOTOR,
                rectification(account, attempt, 2, "DISAPPROVE", "0")));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_ADJUSTMENT_DEBIT")),
                () -> assertEquals("CONSUMED", itemStatus(shield), "its last charge saved the life"),
                () -> assertEquals(INITIAL_LIVES, intColumn(account, "current_lives")),
                () -> assertEquals(0, ledgerRows("lives_ledgers", account)));
        AccountInvariants.assertHoldSince(jdbcTemplate, start);

        JsonNode payload = publishedAnswer(account, attempt, "LIQUIDATION_ADJUSTED").path("payload");
        assertAll(
                () -> assertEquals(eventId, payload.path("correlation_id").asText()),
                () -> assertEquals(2, payload.path("result_revision").asInt()),
                () -> assertEquals(0, payload.path("coins_delta").decimalValue().compareTo(new BigDecimal("-50"))),
                () -> assertEquals(0, payload.path("coins_total").decimalValue().signum()),
                () -> assertEquals(0, payload.path("life_delta").asInt(), "the shield kept the life"));
    }

    // RCT-19
    @Test
    void aRejectedRectificationPublishedAgainWithTheSameEventIdIsNotAnsweredTwice() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, RECTIFIED, MOTOR, rectification(account, attempt, 2, "APPROVED", "50.00"));
        double duplicates = sum(MessagingMetrics.INBOUND_DUPLICATE, "event_type", RECTIFIED);

        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertEquals("ATTEMPT_NOT_SETTLED",
                        outboxPayload(account, "LIQUIDATION_ADJUSTMENT_REJECTED").path("reason").asText(),
                        "exactly one rejection: outboxPayload fails on a second row"),
                () -> assertRegistered(eventId, RECTIFIED),
                () -> assertEquals(1, sum(MessagingMetrics.INBOUND_DUPLICATE, "event_type", RECTIFIED) - duplicates));
    }

    // RCT-20: giving a life back needs the maximum of Courses; taking it never asks.
    @Test
    void aRectificationToApprovedWhileCoursesIsDownEndsInTheDltAndAnswersATechnicalFailure() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", null));
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        clearInvocations(lifeParameters);
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<String, Integer> before = outboxEventTypes(account);
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, RECTIFIED, MOTOR,
                rectification(account, attempt, 2, "APPROVED", "50.00")));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitMessages(CHALLENGES_DLT, dlt, eventId, RECTIFIED, 1).size());
        verify(lifeParameters, times(3)).prefetched(account.course());
        assertAll(
                () -> assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives")),
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(0, revisions(account, attempt)),
                () -> assertFalse(isRegistered(eventId), "a technical failure does not register the event"),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_ADJUSTMENT_REJECTED", 1)));
        JsonNode answer = publishedAnswer(account, attempt, "LIQUIDATION_ADJUSTMENT_REJECTED");
        assertEquals("TECHNICAL_FAILURE", answer.path("payload").path("reason").asText());
        assertEquals(eventId, answer.path("payload").path("correlation_id").asText());
    }

    @Test
    void aRectificationToDisapprovedNeverAsksCoursesSoItWorksWhileCoursesIsDown() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = settleWithLifeAtStake(account, "APPROVED", "50.00");
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        clearInvocations(lifeParameters);
        String eventId = trackEvent(UUID.randomUUID().toString());

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, RECTIFIED, MOTOR,
                rectification(account, attempt, 2, "DISAPPROVE", "0")));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_LOSS_ADJUSTMENT_DEBIT")),
                () -> assertNotNull(outboxPayload(account, "LIQUIDATION_ADJUSTED")),
                () -> verify(lifeParameters, never()).prefetch(account.course()));
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** Settles an attempt without a life at stake; returns the attempt. */
    private String settle(Fixture account, String verdict, String coins, UUID item) throws Exception {
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account, completed(account, attempt, verdict, coins,
                item));
        return attempt;
    }

    /** Settles an attempt that put a life at stake; returns the attempt. */
    private String settleWithLifeAtStake(Fixture account, String verdict, String coins) throws Exception {
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account, completed(account, attempt, verdict, coins,
                null));
        return attempt;
    }

    /**
     * Publishes the pending outbox rows and reads back the only answer of that type for the attempt from
     * accounting.events, checking what every answer carries: the key of the account, version 1, our producer
     * and the organization of the account both in the envelope and as a header.
     */
    private JsonNode publishedAnswer(Fixture account, String attempt, String eventType) throws Exception {
        Map<TopicPartition, Long> mark = endOffsets(ACCOUNTING_EVENTS);
        waitUntil(() -> eventType + " of " + account.partitionKey() + " marked as published", () -> {
            relay.publishPending();
            return outboxRows(account, eventType, true) == 1;
        });
        ConsumerRecord<String, String> record = awaitRecords(ACCOUNTING_EVENTS, mark, attempt, eventType, 1).get(0);
        JsonNode envelope = mapper.readTree(record.value());
        Header organization = record.headers().lastHeader("organization_id");
        assertAll(eventType + " on the wire",
                () -> assertEquals(account.partitionKey(), record.key()),
                () -> assertEquals(1, envelope.path("event_version").asInt()),
                () -> assertEquals("tema-08-accounting-service", envelope.path("producer").asText()),
                () -> assertEquals(TestOrganizations.TEST_ORGANIZATION_ID, envelope.path("organization_id").asText()),
                () -> assertNotNull(organization, "organization_id header"),
                () -> assertEquals(TestOrganizations.TEST_ORGANIZATION_ID,
                        new String(organization.value(), StandardCharsets.UTF_8)),
                () -> assertEquals(attempt, envelope.path("payload").path("attempt_id").asText()));
        return envelope;
    }

    private int revisions(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM challenge_result_revisions WHERE account_id = ?"
                + " AND challenge_id = ?", Integer.class, account.id().toString(), attempt);
    }

}
