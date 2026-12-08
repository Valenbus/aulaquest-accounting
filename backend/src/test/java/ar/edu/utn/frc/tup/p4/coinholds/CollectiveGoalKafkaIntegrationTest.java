package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.messaging.AbstractKafkaIntegrationTest;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * A collective goal end to end over a real broker and MySQL 8 (HU104 T04): two students of one
 * cohort contribute, one raises the contribution, Market extends the goal and finally charges it
 * as a whole. Every command is published to accounting.events like Market does and goes through
 * the common listener and dispatcher; every reply is read back from the broker after the real
 * outbox relay publishes it, with the key the contract fixes for it: student_id:course_id for a
 * single contribution and course_id:order_id for the extension and the batch, which cover several
 * students. Without a charge, each contribution is given back with one release per hold and the
 * reason of the goal (HU104 T09).
 * DELETE on the fixtures only: the application never deletes holds, entries nor accounts.
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.holds.collective.enabled=true",
        "accounting.messaging.consumers-enabled=true",
        "accounting.messaging.retry-backoff-millis=100",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class CollectiveGoalKafkaIntegrationTest extends AbstractKafkaIntegrationTest {
    private static final String ACCOUNTING_EVENTS = "accounting.events";
    private static final String MARKET = "market-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final long TIMEOUT_MILLIS = 60_000;
    /** Within the 16-day cap of develop and of the collective cap of #324 alike. */
    private static final long GOAL_TTL = 3600L;
    private static final String CHARGE = "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED";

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
    /** The broker of the base class, read from Spring: its container is package-private. */
    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    private final List<String> eventIds = new ArrayList<>();
    private final List<Student> students = new ArrayList<>();
    private String course;
    private String goal;

    @BeforeEach
    void openTwoAccounts() {
        course = UUID.randomUUID().toString();
        goal = UUID.randomUUID().toString();
        students.add(open());
        students.add(open());
    }

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : eventIds) {
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course + "%");
        jdbc.update("DELETE FROM outbox_events WHERE partition_key = ?", goal);
        for (Student each : students) {
            String account = each.accountId().toString();
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                    + "(SELECT id FROM coin_holds WHERE account_id = ?)", account);
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account);
            jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", account);
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account);
        }
        students.clear();
        eventIds.clear();
    }

    @Test
    @DisplayName("Meta cumplida por el broker: aportes, aumento, extension y cobro en lote, un debito por cuenta")
    void aReachedGoalIsContributedRaisedExtendedAndChargedOverTheBroker() throws Exception {
        Student first = students.get(0);
        Student second = students.get(1);
        String firstHold = contribute(first, "100.00");
        String secondHold = contribute(second, "50.00");

        JsonNode increased = reply(command(second, "HOLD_INCREASE_REQUESTED",
                "{\"hold_id\":\"" + secondHold + "\",\"new_total_amount\":80.00}"), "HOLD_INCREASED", second.key());
        assertEquals(0, new BigDecimal("80.00").compareTo(increased.get("amount").decimalValue()));

        Instant extended = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);
        JsonNode extension = reply(command(first, "HOLD_EXPIRY_EXTEND_REQUESTED", "{\"order_id\":\"" + goal
                + "\",\"course_id\":\"" + course + "\",\"new_expires_at\":\"" + extended + "\"}"),
                "HOLDS_EXPIRY_EXTENDED", course + ":" + goal);
        assertEquals(Set.of(firstHold, secondHold), idsOf(extension.get("extended_hold_ids")));

        JsonNode charged = reply(command(first, CHARGE, chargePayload("180.00", firstHold, secondHold)),
                "COLLECTIVE_PURCHASE_CONFIRMED", course + ":" + goal);
        assertEquals(goal, charged.get("order_id").asText());
        assertEquals("GOAL_REACHED", charged.get("settlement").asText());
        assertEquals(Set.of(firstHold, secondHold), idsOf(charged.get("hold_ids")));
        assertEquals(0, new BigDecimal("180.00").compareTo(charged.get("total_amount").decimalValue()));

        assertAccount(first, "900.00", "0.00");
        assertAccount(second, "920.00", "0.00");
        assertDebit(first, "-100.00");
        assertDebit(second, "-80.00");
        assertEquals("COMMITTED", holdStatus(firstHold));
        assertEquals("COMMITTED", holdStatus(secondHold));
    }

    @Test
    @DisplayName("Lote repetido con el mismo event_id: misma respuesta, ningun cobro de mas")
    void aRedeliveredBatchRepublishesTheSameReplyWithoutChargingAgain() throws Exception {
        Student first = students.get(0);
        Student second = students.get(1);
        String firstHold = contribute(first, "30.00");
        String secondHold = contribute(second, "20.00");
        String eventId = command(first, CHARGE, chargePayload("50.00", firstHold, secondHold));
        JsonNode firstReply = reply(eventId, "COLLECTIVE_PURCHASE_CONFIRMED", course + ":" + goal);
        String replyId = jdbc.queryForObject("SELECT event_id FROM outbox_events WHERE aggregate_id = ? "
                + "AND event_type = 'COLLECTIVE_PURCHASE_CONFIRMED'", String.class, goal);

        send(first.key(), envelope(eventId, CHARGE, chargePayload("50.00", firstHold, secondHold)));
        waitUntil(() -> count("SELECT COUNT(*) FROM outbox_events WHERE event_id = ? AND published_at IS NULL",
                replyId) == 1);
        relay.publishPending();

        List<JsonNode> replies = published(eventId, "COLLECTIVE_PURCHASE_CONFIRMED", 2, course + ":" + goal);
        assertEquals(replyId, replies.get(1).get("event_id").asText(),
                "the receiver deduplicates by event_id: the resend keeps it");
        assertEquals(firstReply, replies.get(1).get("payload"));
        assertDebit(first, "-30.00");
        assertDebit(second, "-20.00");
        assertAccount(first, "970.00", "0.00");
    }

    // Market's option B (issue 311): a goal charged before, asked again with a new event_id, gets
    // the confirmation of the first charge instead of HOLD_SET_MISMATCH (HU134).
    @Test
    @DisplayName("Lote de una meta ya cobrada con otro event_id: la confirmacion original por el broker, sin cobrar de mas")
    void aChargedGoalAskedAgainWithANewEventIdGetsTheOriginalConfirmationOverTheBroker() throws Exception {
        Student first = students.get(0);
        Student second = students.get(1);
        String firstHold = contribute(first, "30.00");
        String secondHold = contribute(second, "20.00");
        JsonNode original = reply(command(first, CHARGE, chargePayload("50.00", firstHold, secondHold)),
                "COLLECTIVE_PURCHASE_CONFIRMED", course + ":" + goal);

        String again = command(first, CHARGE, chargePayload("50.00", secondHold, firstHold));
        JsonNode resent = reply(again, "COLLECTIVE_PURCHASE_CONFIRMED", course + ":" + goal);

        assertEquals(again, resent.get("correlation_id").asText());
        assertEquals(original.get("hold_ids"), resent.get("hold_ids"), "the charge order of the first batch");
        assertEquals(original.get("settlement"), resent.get("settlement"));
        assertEquals(0, original.get("total_amount").decimalValue().compareTo(resent.get("total_amount").decimalValue()));
        assertDebit(first, "-30.00");
        assertDebit(second, "-20.00");
        assertAccount(first, "970.00", "0.00");
        assertAccount(second, "980.00", "0.00");
    }

    @Test
    @DisplayName("Lote con un total que no coincide: COLLECTIVE_PURCHASE_REJECTED por el broker y nadie cobrado")
    void aBatchWithAWrongTotalIsRejectedOverTheBrokerAndChargesNobody() throws Exception {
        Student first = students.get(0);
        Student second = students.get(1);
        String firstHold = contribute(first, "30.00");
        String secondHold = contribute(second, "20.00");

        JsonNode rejected = reply(command(first, CHARGE, chargePayload("60.00", firstHold, secondHold)),
                "COLLECTIVE_PURCHASE_REJECTED", course + ":" + goal);

        assertEquals("HOLD_SET_MISMATCH", rejected.get("reason").asText());
        assertAccount(first, "1000.00", "30.00");
        assertAccount(second, "1000.00", "20.00");
        assertEquals("PENDING", holdStatus(firstHold));
        assertEquals("PENDING", holdStatus(secondHold));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id IN (?, ?)",
                first.accountId().toString(), second.accountId().toString()));
    }

    // A goal that is not charged gives each contribution back with one release per hold, and Market
    // says why: the goal missed its target, was cancelled, or the contribution came too late (#323).
    @ParameterizedTest
    @ValueSource(strings = {"COLLECTIVE_GOAL_NOT_REACHED", "COLLECTIVE_CANCELLED", "COLLECTIVE_LATE_CONTRIBUTION"})
    @DisplayName("Aportes devueltos por el broker con cada motivo de la meta: HOLD_RELEASED, sin asiento, y el lote ya no cobra")
    void eachContributionIsReleasedWithTheReasonOfTheGoalAndCannotBeChargedAfterwards(String reason)
            throws Exception {
        Student first = students.get(0);
        Student second = students.get(1);
        String firstHold = contribute(first, "30.00");
        String secondHold = contribute(second, "20.00");

        for (Student each : List.of(first, second)) {
            String holdId = each == first ? firstHold : secondHold;
            JsonNode released = reply(command(each, "HOLD_RELEASE_REQUESTED", "{\"hold_id\":\"" + holdId
                    + "\",\"release_reason\":\"" + reason + "\"}"), "HOLD_RELEASED", each.key());
            assertEquals(holdId, released.get("hold_id").asText());
            assertEquals(reason, released.get("release_reason").asText());
            assertEquals("COLLECTIVE_PURCHASE", released.get("order_type").asText());
        }

        assertAccount(first, "1000.00", "0.00");
        assertAccount(second, "1000.00", "0.00");
        assertEquals("RELEASED", holdStatus(firstHold));
        assertEquals("RELEASED", holdStatus(secondHold));
        // A batch that arrives after the refund charges nobody: its holds are no longer PENDING.
        JsonNode rejected = reply(command(first, CHARGE, chargePayload("50.00", firstHold, secondHold)),
                "COLLECTIVE_PURCHASE_REJECTED", course + ":" + goal);
        assertEquals("HOLD_SET_MISMATCH", rejected.get("reason").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id IN (?, ?)",
                first.accountId().toString(), second.accountId().toString()));
    }

    // ---------- helpers ----------

    private Student open() {
        String student = UUID.randomUUID().toString();
        UUID accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        return new Student(student, accountId, student + ":" + course);
    }

    /** One contribution of a student to the goal, through the broker; returns its hold id. */
    private String contribute(Student student, String amount) throws Exception {
        String create = command(student, "HOLD_CREATE_REQUESTED", "{\"student_id\":\"" + student.id()
                + "\",\"course_id\":\"" + course + "\",\"order_id\":\"" + goal
                + "\",\"order_type\":\"COLLECTIVE_PURCHASE\",\"amount\":" + amount + ",\"ttl_seconds\":" + GOAL_TTL + "}");
        return reply(create, "HOLD_CREATED", student.key()).get("hold_id").asText();
    }

    private String chargePayload(String total, String... holdIds) {
        StringBuilder ids = new StringBuilder();
        for (String holdId : holdIds) {
            ids.append(ids.isEmpty() ? "" : ",").append('"').append(holdId).append('"');
        }
        return "{\"order_id\":\"" + goal + "\",\"course_id\":\"" + course + "\",\"expected_hold_ids\":[" + ids
                + "],\"expected_total_amount\":" + total + ",\"settlement\":\"GOAL_REACHED\"}";
    }

    private String command(Student sender, String eventType, String payload) throws Exception {
        String eventId = UUID.randomUUID().toString();
        send(sender.key(), envelope(eventId, eventType, payload));
        return eventId;
    }

    /** Waits for the reply of a command, publishes it with the relay and returns its payload from the broker. */
    private JsonNode reply(String commandId, String eventType, String key) throws Exception {
        waitUntil(() -> count("SELECT COUNT(*) FROM processed_events WHERE event_id = ? "
                + "AND result_payload IS NOT NULL", commandId) == 1);
        relay.publishPending();
        JsonNode payload = published(commandId, eventType, 1, key).get(0).get("payload");
        assertEquals(commandId, payload.get("correlation_id").asText());
        return payload;
    }

    private String envelope(String eventId, String eventType, String payload) {
        eventIds.add(eventId);
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + eventType + "\",\"event_version\":1,"
                + "\"timestamp\":\"2026-10-19T12:00:00Z\",\"producer\":\"" + MARKET + "\",\"payload\":" + payload + "}";
    }

    private void send(String key, String json) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(TestOrganizations.kafkaRecord(ACCOUNTING_EVENTS, key, json)).get(30, TimeUnit.SECONDS);
        }
    }

    /**
     * Reads accounting.events from the start with a fresh group until it finds the expected number of
     * messages of that eventType that mention the marker. The topic is shared by every test.
     */
    private List<JsonNode> published(String marker, String eventType, int expected, String key) throws Exception {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        List<JsonNode> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(ACCOUNTING_EVENTS));
            long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
            while (found.size() < expected && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                    if (record.value() == null || !record.value().contains(marker)) {
                        continue;
                    }
                    JsonNode message = mapper.readTree(record.value());
                    if (eventType.equals(message.get("event_type").asText())) {
                        assertEquals(key, record.key(), "message key");
                        found.add(message);
                    }
                }
            }
        }
        assertEquals(expected, found.size(), eventType + " for " + marker + " on " + ACCOUNTING_EVENTS);
        return found;
    }

    private static Set<String> idsOf(JsonNode array) {
        Set<String> ids = new HashSet<>();
        array.forEach(id -> ids.add(id.asText()));
        return ids;
    }

    private void assertAccount(Student student, String total, String reserved) {
        Map<String, Object> row = jdbc.queryForMap("SELECT total_balance, reserved_balance FROM student_accounts "
                + "WHERE id = ?", student.accountId().toString());
        assertEquals(0, new BigDecimal(total).compareTo((BigDecimal) row.get("total_balance")), "total_balance");
        assertEquals(0, new BigDecimal(reserved).compareTo((BigDecimal) row.get("reserved_balance")),
                "reserved_balance");
    }

    /** Exactly one collective purchase debit in the account, pointing at the goal. */
    private void assertDebit(Student student, String amount) {
        List<Map<String, Object>> entries = jdbc.queryForList("SELECT amount, movement_type, source_reference_id "
                + "FROM coins_ledgers WHERE account_id = ?", student.accountId().toString());
        assertEquals(1, entries.size(), "one debit per account");
        assertEquals(0, new BigDecimal(amount).compareTo((BigDecimal) entries.get(0).get("amount")));
        assertEquals("COLLECTIVE_PURCHASE_DEBIT", entries.get(0).get("movement_type"));
        assertEquals(goal, entries.get(0).get("source_reference_id"));
    }

    private String holdStatus(String holdId) {
        return jdbc.queryForObject("SELECT status FROM coin_holds WHERE id = ?", String.class, holdId);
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

    /** One contributor: the student, the account and the key of its own messages. */
    private record Student(String id, UUID accountId, String key) {
    }
}
