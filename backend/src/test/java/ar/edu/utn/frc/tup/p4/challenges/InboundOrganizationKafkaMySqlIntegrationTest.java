package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The organization of an inbound message over a real broker (docs/test-plans/10, MSG-08 and MSG-10): a message
 * whose organization is contradictory or malformed goes to the DLT before touching anything, and the
 * idempotency is per organization and event id, so the same event id in two organizations is two messages.
 */
class InboundOrganizationKafkaMySqlIntegrationTest extends AbstractChallengeKafkaFlowMySqlIntegrationTest {

    private static final String MINE = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String OTHER = TestOrganizations.OTHER;

    // MSG-08: the header says one organization and the envelope another.
    @Test
    void aMessageWhoseHeaderAndEnvelopeDisagreeOnTheOrganizationGoesToTheDltAndChangesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = withOrganization(envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, UUID.randomUUID().toString(), "APPROVED", "50.00", null)), OTHER);

        assertDeadLettered(account, eventId, () -> sendWithOrganization(CHALLENGES_EVENTS, account.partitionKey(),
                json, MINE));
    }

    // MSG-08: a header that is not a UUID is never taken for an organization.
    @Test
    void aMessageWhoseOrganizationHeaderIsNotAUuidGoesToTheDltAndChangesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String eventId = trackEvent(UUID.randomUUID().toString());
        String json = envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(account, UUID.randomUUID().toString(), "APPROVED", "50.00", null));

        assertDeadLettered(account, eventId, () -> sendWithOrganization(CHALLENGES_EVENTS, account.partitionKey(),
                json, "tup"));
    }

    // MSG-10
    @Test
    void theSameEventIdInTwoOrganizationsIsTwoMessagesAndBothAreApplied() throws Exception {
        Fixture mine = account(INITIAL_LIVES);
        Fixture other;
        try (OrganizationContext.Scope ignored = OrganizationContext.open(OTHER)) {
            other = account(INITIAL_LIVES);
        }
        String eventId = trackEvent(UUID.randomUUID().toString());

        sendWithOrganization(CHALLENGES_EVENTS, mine.partitionKey(), envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(mine, UUID.randomUUID().toString(), "APPROVED", "10.00", null)), MINE);
        sendWithOrganization(CHALLENGES_EVENTS, other.partitionKey(), envelope(eventId, CHALLENGE_COMPLETED, MOTOR,
                completed(other, UUID.randomUUID().toString(), "APPROVED", "20.00", null)), OTHER);
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertAll(
                () -> assertBalance(mine, "10.00"),
                () -> assertBalance(other, "20.00"),
                () -> assertEquals(Map.of(MINE, 1, OTHER, 1), registrations(eventId)));
    }

    // ---- helpers ---------------------------------------------------------------------------

    private void assertDeadLettered(Fixture account, String eventId, Publication publication) throws Exception {
        Map<String, Integer> before = outboxEventTypes(account);
        Map<TopicPartition, Long> dlt = endOffsets(CHALLENGES_DLT);
        double deadLetters = deadLetters();
        double malformed = deliveries(CHALLENGES_EVENTS, "malformed");

        publication.run();
        awaitGroupCaughtUp(CHALLENGES_EVENTS);

        assertEquals(1, awaitMessages(CHALLENGES_DLT, dlt, eventId, CHALLENGE_COMPLETED, 1).size());
        assertAll(
                () -> assertBalance(account, "0.00"),
                () -> assertEquals(0, ledgerRows("coins_ledgers", account)),
                () -> assertFalse(isRegistered(eventId), "nothing was registered"),
                () -> assertPublished(account, before, Map.of()),
                () -> assertEquals(1, deadLetters() - deadLetters, "dead-lettered once"),
                () -> assertEquals(1, deliveries(CHALLENGES_EVENTS, "malformed") - malformed,
                        "delivered once: no retries"));
    }

    /** Adds organization_id as the last field of the envelope, as the producers do. */
    private static String withOrganization(String envelope, String organization) {
        int end = envelope.lastIndexOf('}');
        return envelope.substring(0, end) + ", \"organization_id\": \"" + organization + "\"}";
    }

    private Map<String, Integer> registrations(String eventId) {
        Map<String, Integer> byOrganization = new HashMap<>();
        jdbcTemplate.queryForList("SELECT organization_id FROM processed_events WHERE event_id = ?", String.class,
                eventId).forEach(organization -> byOrganization.merge(organization, 1, Integer::sum));
        return byOrganization;
    }

    @FunctionalInterface
    private interface Publication {
        void run() throws Exception;
    }
}
