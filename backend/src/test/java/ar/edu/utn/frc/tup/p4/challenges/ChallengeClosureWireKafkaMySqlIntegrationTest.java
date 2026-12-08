package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Closures of an attempt that the existing tests cover without a broker or only at unit level
 * (docs/test-plans/05: LIQ-16, 19, 20, 33, 50, 51, 52). The rest of that plan already has its test in
 * {@code ChallengeFlowEndToEndMySqlIntegrationTest}, {@code ChallengeSettlementRejectionsMySqlIntegrationTest} and
 * their neighbours.
 */
class ChallengeClosureWireKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    // LIQ-16
    @Test
    void anApprovedRecoveryPublishedToTheBrokerGivesALifeBack() throws Exception {
        Fixture account = account(1);
        Map<String, Integer> before = outboxEventTypes(account);

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(trackEvent(UUID.randomUUID().toString()),
                CHALLENGE_COMPLETED, MOTOR, completedRecovery(account, UUID.randomUUID().toString(), "APPROVED")));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertEquals(2, intColumn(account, "current_lives")),
                () -> assertEquals(1, ledgerCount("lives_ledgers", account, "CHALLENGE_RECOVERY_CREDIT")),
                () -> assertPublished(account, before, Map.of("LIFE_CREDITED", 1, "LIQUIDATION_APPLIED", 1)));
    }

    // LIQ-20
    @Test
    void anApprovedRecoveryWhileCoursesIsDownEndsInTheDltAndAnswersATechnicalFailure() throws Exception {
        Fixture account = account(1);
        when(lifeParameters.prefetched(account.course())).thenThrow(new LifeParametersUnavailableException());
        clearInvocations(lifeParameters);
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<String, Integer> before = outboxEventTypes(account);
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completedRecovery(account, UUID.randomUUID().toString(), "APPROVED")));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitMessages(CHALLENGES_DLT, dlt, eventId, CHALLENGE_COMPLETED, 1).size());
        verify(lifeParameters, times(3)).prefetched(account.course());
        assertAll(
                () -> assertEquals(1, intColumn(account, "current_lives")),
                () -> assertFalse(isRegistered(eventId), "a technical failure does not register the event"),
                () -> assertPublished(account, before, Map.of("LIQUIDATION_REJECTED", 1)));
        JsonNode answer = outboxPayload(account, "LIQUIDATION_REJECTED");
        assertEquals("TECHNICAL_FAILURE", answer.path("reason").asText());
        assertEquals(eventId, answer.path("correlation_id").asText());
    }

    // LIQ-19
    @Test
    void anAmountInARecoveryIsIgnoredAndAudited() throws Exception {
        Fixture account = account(1);
        String payload = completedRecovery(account, UUID.randomUUID().toString(), "APPROVED")
                .replace("\"coins\": 0", "\"coins\": 30");

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account, payload);
            lines = audit.lines("CHALLENGE_FLAG_MISMATCH");
        }

        assertEquals(1, lines.size());
        assertAll(
                () -> assertEquals("COINS_IGNORED_IN_LIVES", AuditLogCapture.fields(lines.get(0)).get("reason")),
                () -> assertEquals(0, ledgerRows("coins_ledgers", account)),
                () -> assertEquals(2, intColumn(account, "current_lives")));
    }

    // LIQ-33
    @Test
    void anItemOfThreeChargesSpendsOneAndStaysInItsRow() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String order = UUID.randomUUID().toString();
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "%s",
                 "item_name": "Boost", "item_type": "%s", "effect": "%s", "applicable_challenge_scope": "ALL", "usable_in_exams": true, "max_charges": 3, "multiplier": %s}
                """.formatted(account.student(), account.course(), order, SINGLE_CHARGE_ITEM,
                InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT, InventoryItemFixtures.BOOST_MULTIPLIER));
        UUID item = UUID.fromString(jdbcTemplate.queryForObject("SELECT id FROM inventory_items WHERE order_id = ?",
                String.class, order));
        dispatch(ACCOUNTING_EVENTS, "ITEM_EQUIP_REQUESTED", ROADMAP, account, """
                {"student_id": "%s", "course_id": "%s", "item_instance_ids": ["%s"], "row": "PRACTICAL"}
                """.formatted(account.student(), account.course(), item));
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", item));

        assertAll(
                () -> assertEquals(2, remainingUses(item)),
                () -> assertEquals("EQUIPPED", itemStatus(item), "only the last charge consumes it"));
    }

    // LIQ-40: with a hold, flags that disagree with what was resolved leave a line and change nothing.
    @Test
    void withAHoldAFlagThatDisagreesWithTheResultLeavesALineAndChangesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = completed(account, attempt, "DISAPPROVE", "0", null)
                .replace("\"subtract_live\": true", "\"subtract_live\": false");

        assertEquals(List.of("SUBTRACT_LIVE_NOT_TRUE_WITHOUT_SHIELD"), flagMismatches(account, payload));
        assertEquals(INITIAL_LIVES - 1, intColumn(account, "current_lives"), "the verdict decides, not the flag");

        Fixture shielded = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(shielded, SHIELD, ABSORB_FAILURE);
        String protectedAttempt = UUID.randomUUID().toString();
        reserve(shielded, protectedAttempt).andExpect(status().isCreated());

        assertEquals(List.of("SUBTRACT_LIVE_TRUE_WITH_SHIELD"), flagMismatches(shielded,
                completed(shielded, protectedAttempt, "DISAPPROVE", "0", shield)));
        assertEquals(INITIAL_LIVES, intColumn(shielded, "current_lives"), "the shield saved the life");
    }

    // LIQ-41: without a hold, subtract_live is discarded: no line and no life lost.
    @Test
    void withoutAHoldSubtractLiveIsDiscardedWithoutALine() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String payload = completed(account, UUID.randomUUID().toString(), "APPROVED", "5.00", null)
                .replace("\"subtract_live\": false", "\"subtract_live\": true");

        assertEquals(List.of(), flagMismatches(account, payload));
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
        assertBalance(account, "5.00");
    }

    // LIQ-67: an attempt closed before challenge_settlements has no row; the state of its hold is what stops it.
    @Test
    void anAttemptClosedBeforeTheRegistryIsStoppedByTheStateOfItsHold() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));
        // Fixture only: leaves what an attempt closed before the table looks like, a released hold and no row.
        jdbcTemplate.update("DELETE FROM challenge_settlements WHERE account_id = ? AND challenge_id = ?",
                account.id().toString(), attempt);

        dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", null));

        assertEquals("LIFE_HOLD_INVALID_STATE", rejectionReason(account, attempt));
        assertBalance(account, "0.00");
    }

    // LIQ-50: an invalid type and an invalid status travel together.
    @Test
    void anInvalidTypeAndAnInvalidStatusTravelInOneRejection() throws Exception {
        assertInvalidFields("normal", "OK", """
                "resources": {"coins": 10, "active_item": []}""",
                List.of("challenge_type", "result.status"));
    }

    // LIQ-50: inside the resources of an approval, the amount and the items travel together.
    @Test
    void aBadAmountAndABadItemOfAnApprovalTravelInOneRejection() throws Exception {
        assertInvalidFields("NORMAL", "APPROVED", """
                "resources": {"coins": "fifty", "active_item": ["not-a-uuid"]}""",
                List.of("resources.coins", "resources.active_item"));
    }

    private void assertInvalidFields(String type, String status, String resources, List<String> expected)
            throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        String eventId = trackEvent(UUID.randomUUID().toString());

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, CHALLENGE_COMPLETED, MOTOR, """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "%s",
                 "result": {"status": "%s"}, %s}
                """.formatted(account.student(), account.course(), attempt, type, status, resources)));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        JsonNode rejection = rejectionPayload(account, attempt);
        List<String> fields = new ArrayList<>();
        rejection.path("invalid_fields").forEach(field -> fields.add(field.asText()));
        assertAll(
                () -> assertEquals("INVALID_PAYLOAD", rejection.path("reason").asText()),
                () -> assertEquals(expected, fields),
                () -> assertRegistered(eventId, CHALLENGE_COMPLETED),
                () -> assertEquals(0, messagesUpToNow(CHALLENGES_DLT, eventId).size(), "never the DLT"));
    }

    // LIQ-51
    @Test
    void withAnInvalidTypeResourcesIsNotDemanded() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();

        send(CHALLENGES_EVENTS, account.partitionKey(), envelope(trackEvent(UUID.randomUUID().toString()),
                CHALLENGE_COMPLETED, MOTOR, """
                {"id_user": "%s", "id_course": "%s", "id_attempt": "%s", "challenge_type": "normal",
                 "result": {"status": "APPROVED"}}
                """.formatted(account.student(), account.course(), attempt)));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        JsonNode fields = rejectionPayload(account, attempt).path("invalid_fields");
        assertEquals(1, fields.size(), fields.toString());
        assertEquals("challenge_type", fields.get(0).asText());
    }

    // LIQ-52: a broken identity has nobody to answer to.
    @Test
    void aBrokenIdentityGoesToTheDltAndWritesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String tooLong = "x".repeat(37);
        for (String identity : List.of(
                "\"id_course\": \"%1$s\", \"id_attempt\": \"%2$s\"",
                "\"id_user\": \"\", \"id_course\": \"%1$s\", \"id_attempt\": \"%2$s\"",
                "\"id_user\": 7, \"id_course\": \"%1$s\", \"id_attempt\": \"%2$s\"",
                "\"id_user\": \"%3$s\", \"id_course\": \"%1$s\", \"id_attempt\": \"" + tooLong + "\"")) {
            String eventId = trackEvent(UUID.randomUUID().toString());
            Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);
            String fields = identity.formatted(account.course(), UUID.randomUUID(), account.student());
            double malformed = deliveries(CHALLENGES_EVENTS, "malformed");

            send(CHALLENGES_EVENTS, account.partitionKey(), envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                    "{" + fields + ", \"challenge_type\": \"LIVES\", \"result\": {\"status\": \"APPROVED\"}}"));
            awaitGroupCaughtUp(CHALLENGES_EVENTS);

            assertEquals(1, awaitMessages(CHALLENGES_DLT, dlt, eventId, CHALLENGE_COMPLETED, 1).size(), identity);
            assertEquals(1, deliveries(CHALLENGES_EVENTS, "malformed") - malformed, "delivered once: " + identity);
            assertFalse(isRegistered(eventId), identity);
        }
        assertEquals(INITIAL_LIVES, intColumn(account, "current_lives"));
    }

    // LIQ-52: a payload that is not an object has no identity either.
    @Test
    void aPayloadThatIsNotAnObjectGoesToTheDltWithoutRetries() throws Exception {
        String eventId = trackEvent(UUID.randomUUID().toString());
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);
        double malformed = deliveries(CHALLENGES_EVENTS, "malformed");

        send(CHALLENGES_EVENTS, eventId, envelope(eventId, CHALLENGE_COMPLETED, MOTOR, "\"not an object\""));
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitMessages(CHALLENGES_DLT, dlt, eventId, CHALLENGE_COMPLETED, 1).size());
        assertEquals(1, deliveries(CHALLENGES_EVENTS, "malformed") - malformed, "delivered once: no retries");
    }

    /** Settles the closure and returns the reason of every CHALLENGE_FLAG_MISMATCH line it left. */
    private List<String> flagMismatches(Fixture account, String payload) {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            dispatch(CHALLENGES_EVENTS, CHALLENGE_COMPLETED, MOTOR, account, payload);
            return audit.lines("CHALLENGE_FLAG_MISMATCH").stream()
                    .map(line -> AuditLogCapture.fields(line).get("reason")).toList();
        }
    }
}
