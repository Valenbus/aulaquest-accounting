package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.messaging.DeadLetterMetricsRecoverer;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Motor's closure of an attempt over a real broker: the test publishes
 * to challenges.events and the real listener settles it on MySQL.
 * Scenario 38 is a duplicate publication (two records, one eventId). The
 * technical-failure test proves the retry and the rollback of the
 * idempotency row. Each test has its own account.
 */
class ChallengeSettlementKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    @Test
    void anApprovedClosurePublishedToTheBrokerIsSettledOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, attempt, "APPROVED", "50.00", item));
        Map<String, Integer> before = outboxEventTypes(account);
        double handled = inbound("handled");

        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
        assertRegistered(eventId, CHALLENGE_COMPLETED);
        assertEquals(1, inbound("handled") - handled, "messages the listener handled");
    }

    // Scenario 38: the same message is published twice (two offsets, one eventId).
    @Test
    void aDuplicatePublishedApprovedClosureNeverProducesASecondEffect() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, attempt, "APPROVED", "50.00", item));
        Map<String, Integer> before = outboxEventTypes(account);
        double handled = inbound("handled");
        double failed = inbound("failed");
        double duplicates = duplicates();

        Map<TopicPartition, Long> mark = endOffsets(CHALLENGES_EVENTS);
        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        // Both copies are in the broker: a duplicate publication, not a re-read.
        assertEquals(2, awaitMessages(CHALLENGES_EVENTS, mark, eventId, CHALLENGE_COMPLETED, 2).size());
        assertEquals("RELEASED", holdStatus(account, attempt));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
        // Same eventId twice: exactly one of the two is the duplicate.
        assertEquals(1, duplicates() - duplicates, "messages registerIfAbsent found already processed");
        assertEquals(2, inbound("handled") - handled, "both deliveries end normally");
        assertEquals(0, inbound("failed") - failed, "no delivery fails");
    }

    // Scenario 38, disapproved (duplicate publication): the life is lost once.
    @Test
    void aDuplicatePublishedDisapprovedClosureNeverSpendsASecondLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, attempt, "DISAPPROVE", "0", null));
        Map<String, Integer> before = outboxEventTypes(account);
        double handled = inbound("handled");
        double failed = inbound("failed");
        double duplicates = duplicates();

        Map<TopicPartition, Long> mark = endOffsets(CHALLENGES_EVENTS);
        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        send(CHALLENGES_EVENTS, account.partitionKey(), json);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(2, awaitMessages(CHALLENGES_EVENTS, mark, eventId, CHALLENGE_COMPLETED, 2).size());
        assertEquals("COMMITTED", holdStatus(account, attempt));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"));
        assertEquals(1, intColumn(account, "total_lives_lost"));
        assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_DEDUCT"));
        assertPublished(account, before, Map.of("LIFE_DEBITED", 1, "LIQUIDATION_APPLIED", 1));
        assertEquals(1, duplicates() - duplicates, "messages registerIfAbsent found already processed");
        assertEquals(2, inbound("handled") - handled, "both deliveries end normally");
        assertEquals(0, inbound("failed") - failed, "no delivery fails");
    }

    // The error handler retries a technical failure, whenever the offset is
    // committed. The test proves the retry, the rollback of the idempotency
    // row and a single effect.
    @Test
    void aTechnicalFailureIsRetriedAndTheSettlementHappensOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, attempt, "APPROVED", "50.00", item));
        // Not a business exception: it fails the delivery, no rejection.
        AtomicInteger credits = new AtomicInteger();
        doAnswer(invocation -> {
            if (credits.getAndIncrement() == 0) {
                throw new IllegalStateException("forced technical failure");
            }
            return invocation.callRealMethod();
        }).when(coinsCreditSpy).applyChallengeCredit(any(), any(), any(), any());
        Map<String, Integer> before = outboxEventTypes(account);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            double handled = inbound("handled");
            double failed = inbound("failed");
            double deadLetters = deadLetters();
            double duplicates = duplicates();

            send(CHALLENGES_EVENTS, account.partitionKey(), json);
            awaitGroupCaughtUp(CHALLENGES_EVENTS);

            assertEquals(2, credits.get(), "the credit was attempted twice: the failed delivery and its retry");
            // failed == 1 holds only because the spy fails the first attempt and no other.
            assertEquals(1, inbound("failed") - failed, "the first delivery failed");
            assertEquals(1, inbound("handled") - handled, "the retry was handled");
            assertEquals(0, duplicates() - duplicates, "the failed attempt rolled back its idempotency row");
            assertEquals(0, deadLetters() - deadLetters, "the message did not go to the DLT");
            assertTrue(audit.lines(DeadLetterMetricsRecoverer.AUDIT_ACTION).stream()
                            .noneMatch(line -> line.contains("reference=" + eventId)),
                    "no EVENT_SENT_TO_DLT line for " + eventId);
            assertEquals(0, messagesUpToNow(CHALLENGES_DLT, eventId).size(),
                    "messages for the event in " + CHALLENGES_DLT);
        } finally {
            reset(coinsCreditSpy);
        }

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertBalance(account, "50.00");
        assertEquals(1, ledgerCount("coins_ledgers", account, "CHALLENGE_CREDIT"));
        assertEquals("CONSUMED", itemStatus(item));
        assertPublished(account, before, Map.of("BALANCE_CREDITED", 1, "ITEM_CONSUMED", 1, "LIQUIDATION_APPLIED", 1));
        assertRegistered(eventId, CHALLENGE_COMPLETED);
    }
}
