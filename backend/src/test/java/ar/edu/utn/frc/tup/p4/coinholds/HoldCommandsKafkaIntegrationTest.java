package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.messaging.AbstractKafkaIntegrationTest;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Market's direct purchase end to end over a real broker and MySQL 8 (HU55): the commands are
 * published to accounting.events like Market does, go through the common listener and dispatcher
 * into HoldCommandsInboundHandler, and every reply is read back from the broker after the real
 * outbox relay publishes it. The account deactivation travels as a real STUDENT_UNENROLLED on
 * courses.events. Auctions (AUCTION_BID with HOLD_INCREASE_REQUESTED) go the same way (HU55 T03).
 * DELETE and UPDATE on the fixtures only: the application never deletes holds, entries nor accounts.
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "accounting.messaging.consumers-enabled=true",
        "accounting.messaging.retry-backoff-millis=100",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300",
        "app.holds.expiration.enabled=true",
        // The deactivation needs the real lifecycle and every port it calls.
        "app.accounts.lifecycle-enabled=true",
        "app.lives.writer.enabled=true",
        "app.lifeholds.enabled=true",
        "app.inventory.writer.enabled=true"
})
class HoldCommandsKafkaIntegrationTest extends AbstractKafkaIntegrationTest {
    private static final String ACCOUNTING_EVENTS = "accounting.events";
    private static final String COURSES_EVENTS = "courses.events";
    private static final String MARKET = "market-service";
    private static final String COURSES = "tema-02-cursos-matricula";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final long TIMEOUT_MILLIS = 60_000;
    /** Market's auction TTL: until the close plus a margin. */
    private static final long AUCTION_TTL = 1800L;

    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private OutboxRelay relay;
    @Autowired
    private CoinHoldExpirationScheduler expirationJob;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper mapper;
    @MockitoSpyBean
    private OutboxEventPort outbox;
    /** The broker of the base class, read from Spring: its container is package-private. */
    @Value("${spring.kafka.bootstrap-servers}")
    private String bootstrapServers;

    private final List<String> eventIds = new ArrayList<>();
    /** Orders whose expiration-extension reply is keyed by the order, not by the account. */
    private final List<String> orderKeys = new ArrayList<>();
    private String student;
    private String course;
    private String enrollment;
    private UUID accountId;

    @BeforeEach
    void openAccount() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        enrollment = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course), enrollment, USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
    }

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : eventIds) {
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course);
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM coin_holds WHERE account_id = ?)", accountId.toString());
        for (String order : orderKeys) {
            jdbc.update("DELETE FROM outbox_events WHERE partition_key IN (?, ?)", order, extensionKey(order));
        }
        orderKeys.clear();
        LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
        eventIds.clear();
    }

    @Test
    @DisplayName("Compra directa: create y confirm por el broker, un DIRECT_PURCHASE_DEBIT y BALANCE_DEBITED")
    void directPurchaseIsReservedConfirmedAndDebitedOnce() throws Exception {
        String order = UUID.randomUUID().toString();

        String create = command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00"));
        JsonNode created = reply(create, "HOLD_CREATED");
        String holdId = created.get("hold_id").asText();
        assertEquals(order, created.get("order_id").asText());
        assertEquals("PENDING", created.get("status").asText());
        assertBalances("1000.00", "100.00");

        String confirm = command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId));
        JsonNode confirmed = reply(confirm, "HOLD_CONFIRMED");
        assertEquals(holdId, confirmed.get("hold_id").asText());
        assertEquals("DIRECT_PURCHASE", confirmed.get("order_type").asText());
        assertEquals(0, new BigDecimal("100.00").compareTo(confirmed.get("amount").decimalValue()));

        assertBalances("900.00", "0.00");
        assertEquals("COMMITTED", holdColumn(holdId, "status"));
        Map<String, Object> entry = jdbc.queryForMap("SELECT amount, balance_after, movement_type, "
                + "source_reference_id FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        assertEquals(0, new BigDecimal("-100.00").compareTo((BigDecimal) entry.get("amount")));
        assertEquals(0, new BigDecimal("900.00").compareTo((BigDecimal) entry.get("balance_after")));
        assertEquals("DIRECT_PURCHASE_DEBIT", entry.get("movement_type"));
        assertEquals(order, entry.get("source_reference_id"));
        JsonNode debited = published(order, "BALANCE_DEBITED", 1).get(0).get("payload");
        assertEquals("DIRECT_PURCHASE_DEBIT", debited.get("movement_type").asText());
        assertEquals(0, new BigDecimal("900.00").compareTo(debited.get("total_balance").decimalValue()));
    }

    @Test
    @DisplayName("Sin saldo: HOLD_REJECTED/INSUFFICIENT_BALANCE y nada reservado")
    void createWithoutBalanceIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();

        String create = command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "1000.01"));

        JsonNode rejected = reply(create, "HOLD_REJECTED");
        assertEquals("INSUFFICIENT_BALANCE", rejected.get("reason").asText());
        // A rejected create has no hold, so hold_id is null (AsyncAPI HoldRejectedPayload).
        assertTrue(rejected.path("hold_id").isMissingNode() || rejected.get("hold_id").isNull(),
                "hold_id of a rejected create");
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
    }

    @Test
    void failedOutboxWriteRetriesThreeTimesAndEndsInDltWithoutPartialHold() throws Exception {
        String order = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String original = envelope(eventId, "HOLD_CREATE_REQUESTED",
                createPayload(order, "DIRECT_PURCHASE", "100.00"));
        transaction.executeWithoutResult(status -> doThrow(new IllegalStateException("outbox unavailable"))
                .when(outbox).append(any()));

        send(ACCOUNTING_EVENTS, original);
        ConsumerRecord<String, String> dead = deadLetter(eventId);

        assertEquals(original, dead.value());
        assertEquals(accountKey(), dead.key());
        verify(outbox, times(3)).append(any());
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", order));
        assertEquals(0, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", eventId));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_CREATED' "
                + "AND partition_key = ?", accountKey()));

        reset(outbox);
        send(ACCOUNTING_EVENTS, original);
        JsonNode created = reply(eventId, "HOLD_CREATED");
        assertEquals(order, created.get("order_id").asText());
        assertBalances("1000.00", "100.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", order));
    }

    @Test
    @DisplayName("Cuenta inactiva: HOLD_REJECTED/ACCOUNT_INACTIVE")
    void createOnAnInactiveAccountIsRejected() throws Exception {
        // Fixture only: an account without holds, inactive as a deactivation leaves it.
        jdbc.update("UPDATE student_accounts SET is_active = 0 WHERE id = ?", accountId.toString());
        String order = UUID.randomUUID().toString();

        String create = command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "10.00"));

        assertEquals("ACCOUNT_INACTIVE", reply(create, "HOLD_REJECTED").get("reason").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Hold inexistente: HOLD_REJECTED/HOLD_NOT_FOUND con el holdId pedido")
    void confirmOfAnUnknownHoldIsRejected() throws Exception {
        String unknown = UUID.randomUUID().toString();

        String confirm = command("HOLD_CONFIRM_REQUESTED", holdPayload(unknown));

        // Without a hold there is no student to key it by: the key is the requested holdId.
        JsonNode rejected = replyEnvelope(confirm, "HOLD_REJECTED", unknown).get("payload");
        assertEquals("HOLD_NOT_FOUND", rejected.get("reason").asText());
        assertEquals(unknown, rejected.get("hold_id").asText());
    }

    @Test
    @DisplayName("Doble confirmación: la segunda responde INVALID_HOLD_STATE y hay un solo débito")
    void secondConfirmIsRejectedWithoutASecondDebit() throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00")),
                "HOLD_CREATED").get("hold_id").asText();
        reply(command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId)), "HOLD_CONFIRMED");

        String second = command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId));

        JsonNode rejected = reply(second, "HOLD_REJECTED");
        assertEquals("INVALID_HOLD_STATE", rejected.get("reason").asText());
        assertEquals(holdId, rejected.get("hold_id").asText(), "hold_id of a rejection on an existing hold");
        assertBalances("900.00", "0.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Confirmación después del TTL: HOLD_EXPIRED en el broker y después INVALID_HOLD_STATE")
    void confirmAfterTheTtlIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00")),
                "HOLD_CREATED").get("hold_id").asText();
        // Fixture only: the 300 s TTL is forced to have passed, so the test does not wait for it.
        jdbc.update("UPDATE coin_holds SET expires_at = expires_at - INTERVAL 1 HOUR WHERE id = ?", holdId);
        expirationJob.expireDueHolds();
        relay.publishPending();

        JsonNode expired = published(holdId, "HOLD_EXPIRED", 1).get(0).get("payload");
        assertEquals("TTL_EXPIRED", expired.get("release_reason").asText());
        assertFalse(expired.has("correlation_id"), "HOLD_EXPIRED answers no command");

        String confirm = command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId));

        assertEquals("INVALID_HOLD_STATE", reply(confirm, "HOLD_REJECTED").get("reason").asText());
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Reentrega: el mismo comando vuelve a publicar la misma respuesta, mismo eventId, sin doble efecto")
    void redeliveredCommandRepublishesTheSameReply() throws Exception {
        String order = UUID.randomUUID().toString();
        String eventId = UUID.randomUUID().toString();
        String envelope = envelope(eventId, "HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00"));
        send(ACCOUNTING_EVENTS, envelope);
        JsonNode first = replyEnvelope(eventId, "HOLD_CREATED", accountKey());
        String replyId = first.get("event_id").asText();

        send(ACCOUNTING_EVENTS, envelope);
        waitUntil(() -> count("SELECT COUNT(*) FROM outbox_events WHERE event_id = ? AND published_at IS NULL",
                replyId) == 1);
        relay.publishPending();

        List<JsonNode> replies = published(replyId, "HOLD_CREATED", 2);
        assertEquals(first.get("payload"), replies.get(1).get("payload"));
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' "
                + "AND event_type = 'HOLD_CREATED' AND partition_key = ?", student + ":" + course));
        assertBalances("1000.00", "100.00");
    }

    @Test
    @DisplayName("Baja con un hold PENDING: se libera con ACCOUNT_DEACTIVATED y HOLD_RELEASED sin correlationId")
    void deactivationReleasesThePendingHold() throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00")),
                "HOLD_CREATED").get("hold_id").asText();

        String unenroll = track(UUID.randomUUID().toString());
        send(COURSES_EVENTS, unenrolled(unenroll));
        waitUntil(() -> count("SELECT COUNT(*) FROM student_accounts WHERE id = ? AND is_active = 0",
                accountId.toString()) == 1);
        relay.publishPending();

        JsonNode released = published(holdId, "HOLD_RELEASED", 1).get(0).get("payload");
        assertTrue(released.path("correlation_id").isMissingNode() || released.get("correlation_id").isNull(),
                "the deactivation answers no command");
        assertEquals("ACCOUNT_DEACTIVATED", released.get("release_reason").asText());
        assertEquals(student, released.get("student_id").asText());
        assertEquals(course, released.get("course_id").asText());
        assertEquals("RELEASED", holdColumn(holdId, "status"));
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    // ---------- auctions (HU55 T03) ----------

    @Test
    @DisplayName("Subasta: create, increase y confirm por el broker, un AUCTION_WIN_DEBIT y el vencimiento original")
    void auctionBidIsCreatedIncreasedAndConfirmedWithOneAuctionWinDebit() throws Exception {
        String order = UUID.randomUUID().toString();

        JsonNode created = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED");
        String holdId = created.get("hold_id").asText();
        assertEquals("AUCTION_BID", created.get("order_type").asText());
        assertBalances("1000.00", "300.00");

        JsonNode increased = reply(command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "450.00")),
                "HOLD_INCREASED");
        // The new total, not the delta; and an increase keeps the original expiration.
        assertEquals(holdId, increased.get("hold_id").asText());
        assertEquals(0, new BigDecimal("450.00").compareTo(increased.get("amount").decimalValue()));
        assertEquals("PENDING", increased.get("status").asText());
        // Equal to the microsecond: expires_at is truncated before it is stored (#243).
        assertEquals(created.get("expires_at").asText(), increased.get("expires_at").asText());
        assertBalances("1000.00", "450.00");

        JsonNode confirmed = reply(command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId)), "HOLD_CONFIRMED");
        assertEquals("AUCTION_BID", confirmed.get("order_type").asText());
        assertEquals(0, new BigDecimal("450.00").compareTo(confirmed.get("amount").decimalValue()));

        assertBalances("550.00", "0.00");
        assertEquals("COMMITTED", holdColumn(holdId, "status"));
        Map<String, Object> entry = jdbc.queryForMap("SELECT amount, movement_type, source_reference_id "
                + "FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        assertEquals(0, new BigDecimal("-450.00").compareTo((BigDecimal) entry.get("amount")));
        assertEquals("AUCTION_WIN_DEBIT", entry.get("movement_type"));
        assertEquals(order, entry.get("source_reference_id"));
        JsonNode debited = published(order, "BALANCE_DEBITED", 1).get(0).get("payload");
        assertEquals("AUCTION_WIN_DEBIT", debited.get("movement_type").asText());
    }

    @ParameterizedTest
    @ValueSource(strings = {"AUCTION_LOST", "AUCTION_CANCELLED", "AUCTION_BID_WITHDRAWN"})
    @DisplayName("Oferta perdida, subasta cancelada u oferta retirada: HOLD_RELEASED con el motivo de Mercado y sin asiento")
    void aLostOrCancelledBidIsReleasedWithoutTouchingTheLedger(String reason) throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED").get("hold_id").asText();
        reply(command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "450.00")), "HOLD_INCREASED");

        JsonNode released = reply(command("HOLD_RELEASE_REQUESTED", releasePayload(holdId, reason)),
                "HOLD_RELEASED");

        assertEquals(holdId, released.get("hold_id").asText());
        assertEquals(reason, released.get("release_reason").asText());
        assertEquals(0, new BigDecimal("450.00").compareTo(released.get("amount").decimalValue()));
        assertEquals("RELEASED", holdColumn(holdId, "status"));
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    // A withdrawn bid cannot come back (tpi-market#200): the auction id is still the order, and an
    // order keeps one hold for good, so a new bid, an increase or a win on it are all rejected.
    @Test
    @DisplayName("Oferta retirada: no vuelve a reservarse con la misma orden, ni se mejora ni se cobra (HU104 T07)")
    void aWithdrawnBidCannotBeMadeAgainIncreasedNorCharged() throws Exception {
        String auction = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(auction, "300.00", AUCTION_TTL)),
                "HOLD_CREATED").get("hold_id").asText();
        reply(command("HOLD_RELEASE_REQUESTED", releasePayload(holdId, "AUCTION_BID_WITHDRAWN")), "HOLD_RELEASED");
        assertBalances("1000.00", "0.00");

        String again = command("HOLD_CREATE_REQUESTED", auctionPayload(auction, "350.00", AUCTION_TTL));
        assertEquals("HOLD_ALREADY_EXISTS", reply(again, "HOLD_REJECTED").get("reason").asText());
        String increase = command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "400.00"));
        assertEquals("INVALID_HOLD_STATE", reply(increase, "HOLD_REJECTED").get("reason").asText());
        String confirm = command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId));
        assertEquals("INVALID_HOLD_STATE", reply(confirm, "HOLD_REJECTED").get("reason").asText());

        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertEquals("RELEASED", holdColumn(holdId, "status"));
        assertEquals("AUCTION_BID_WITHDRAWN", holdColumn(holdId, "release_reason"));
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @ParameterizedTest
    @CsvSource({"300.00, INVALID_AMOUNT", "200.00, INVALID_AMOUNT", "1000.01, INSUFFICIENT_BALANCE"})
    @DisplayName("Increase a un total igual, menor o sin saldo para la diferencia: HOLD_REJECTED y la reserva igual")
    void anIncreaseThatIsNotHigherOrNotCoveredIsRejected(String newTotal, String reason) throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED").get("hold_id").asText();

        String increase = command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, newTotal));

        assertEquals(reason, reply(increase, "HOLD_REJECTED").get("reason").asText());
        assertEquals("300.00", holdColumn(holdId, "amount"));
        assertEquals("PENDING", holdColumn(holdId, "status"));
        assertBalances("1000.00", "300.00");
    }

    @Test
    @DisplayName("Confirm de un hold vencido que el job todavia no libero: HOLD_REJECTED/INVALID_HOLD_STATE sin debito")
    void aConfirmOfAnExpiredHoldIsRejectedBeforeTheJobReleasesIt() throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00")),
                "HOLD_CREATED").get("hold_id").asText();
        // Fixture only: the TTL is forced to have passed, and the job is not run on purpose.
        jdbc.update("UPDATE coin_holds SET expires_at = expires_at - INTERVAL 1 HOUR WHERE id = ?", holdId);

        String confirm = command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId));

        JsonNode rejected = reply(confirm, "HOLD_REJECTED");
        assertEquals("INVALID_HOLD_STATE", rejected.get("reason").asText());
        assertEquals(holdId, rejected.get("hold_id").asText());
        assertEquals("PENDING", holdColumn(holdId, "status"));
        assertBalances("1000.00", "100.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));

        // The job still releases it, as for any expired hold.
        expirationJob.expireDueHolds();
        assertEquals("RELEASED", holdColumn(holdId, "status"));
        assertBalances("1000.00", "0.00");
    }

    @Test
    @DisplayName("Oferta sin ttl_seconds: HOLD_REJECTED/INVALID_TTL y nada reservado")
    void anAuctionBidWithoutTtlIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();

        String create = command("HOLD_CREATE_REQUESTED", createPayload(order, "AUCTION_BID", "300.00"));

        assertEquals("INVALID_TTL", reply(create, "HOLD_REJECTED").get("reason").asText());
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Increase de una oferta vencida que el job no liberó: HOLD_REJECTED/INVALID_HOLD_STATE y nada cambia")
    void anIncreaseOfAnExpiredBidIsRejectedBeforeTheJobReleasesIt() throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED").get("hold_id").asText();
        // Fixture only: the TTL is forced to have passed and the job does not run in this test.
        jdbc.update("UPDATE coin_holds SET expires_at = expires_at - INTERVAL 1 DAY WHERE id = ?", holdId);

        String increase = command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "450.00"));

        assertEquals("INVALID_HOLD_STATE", reply(increase, "HOLD_REJECTED").get("reason").asText());
        assertBalances("1000.00", "300.00");
        assertEquals("300.00", holdColumn(holdId, "amount"));
        assertEquals("PENDING", holdColumn(holdId, "status"));
    }

    @Test
    @DisplayName("Oferta vencida antes del cierre: HOLD_EXPIRED y después increase y confirm con INVALID_HOLD_STATE")
    void anAuctionBidThatExpiresBeforeTheCloseCannotBeIncreasedNorConfirmed() throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED").get("hold_id").asText();
        // Fixture only: the TTL is forced to have passed, so the test does not wait for it.
        jdbc.update("UPDATE coin_holds SET expires_at = expires_at - INTERVAL 1 DAY WHERE id = ?", holdId);
        expirationJob.expireDueHolds();
        relay.publishPending();

        JsonNode expired = published(holdId, "HOLD_EXPIRED", 1).get(0).get("payload");
        assertEquals("TTL_EXPIRED", expired.get("release_reason").asText());
        assertEquals("AUCTION_BID", expired.get("order_type").asText());

        String increase = command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "450.00"));
        assertEquals("INVALID_HOLD_STATE", reply(increase, "HOLD_REJECTED").get("reason").asText());
        String confirm = command("HOLD_CONFIRM_REQUESTED", holdPayload(holdId));
        assertEquals("INVALID_HOLD_STATE", reply(confirm, "HOLD_REJECTED").get("reason").asText());

        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Increase de una compra directa: HOLD_REJECTED/INVALID_ORDER_TYPE")
    void anIncreaseOfADirectPurchaseIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();
        String holdId = reply(command("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00")),
                "HOLD_CREATED").get("hold_id").asText();

        String increase = command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "150.00"));

        assertEquals("INVALID_ORDER_TYPE", reply(increase, "HOLD_REJECTED").get("reason").asText());
        assertEquals("100.00", holdColumn(holdId, "amount"));
        assertBalances("1000.00", "100.00");
    }

    @Test
    @DisplayName("Extension de vencimiento: HOLDS_EXPIRY_EXTENDED con key curso:orden y el hold con la fecha nueva")
    void anAuctionBidExpirationIsExtendedForTheWholeOrder() throws Exception {
        String order = orderKey(UUID.randomUUID().toString());
        String holdId = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED").get("hold_id").asText();
        Instant extended = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS);

        JsonNode reply = replyEnvelope(command("HOLD_EXPIRY_EXTEND_REQUESTED",
                extensionPayload(order, extended)), "HOLDS_EXPIRY_EXTENDED", extensionKey(order)).get("payload");

        assertEquals(order, reply.get("order_id").asText());
        assertEquals(1, reply.get("extended_hold_ids").size());
        assertEquals(holdId, reply.get("extended_hold_ids").get(0).asText());
        // The increase reads the persisted hold: it carries the new expiration.
        JsonNode increased = reply(command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "450.00")),
                "HOLD_INCREASED");
        assertEquals(extended, Instant.parse(increased.get("expires_at").asText()));
        assertBalances("1000.00", "450.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Extension que acortaria el hold: HOLD_REJECTED/INVALID_TTL con key de la orden y nada cambia")
    void anExtensionThatWouldShortenTheHoldIsRejected() throws Exception {
        String order = orderKey(UUID.randomUUID().toString());
        JsonNode created = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED");
        String holdId = created.get("hold_id").asText();
        Instant sooner = Instant.now().plus(Duration.ofMinutes(5)).truncatedTo(ChronoUnit.SECONDS);

        JsonNode rejected = replyEnvelope(command("HOLD_EXPIRY_EXTEND_REQUESTED",
                extensionPayload(order, sooner)), "HOLD_REJECTED", extensionKey(order)).get("payload");

        assertEquals("INVALID_TTL", rejected.get("reason").asText());
        assertTrue(rejected.get("hold_id").isNull());
        JsonNode increased = reply(command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "450.00")),
                "HOLD_INCREASED");
        assertEquals(created.get("expires_at").asText(), increased.get("expires_at").asText());
        assertBalances("1000.00", "450.00");
    }

    @Test
    @DisplayName("Oferta con ttl_seconds sobre el tope de 16 dias: HOLD_REJECTED/INVALID_TTL y nada reservado (HU99 T05)")
    void anAuctionBidOverTheTtlCapIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();

        String create = command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", 1_382_401L));

        assertEquals("INVALID_TTL", reply(create, "HOLD_REJECTED").get("reason").asText());
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
    }

    @Test
    @DisplayName("Extension con nanosegundos repetida con otro event_id: las dos responden HOLDS_EXPIRY_EXTENDED")
    void aRepeatedExtensionWithNanosecondsStaysANoOp() throws Exception {
        String order = orderKey(UUID.randomUUID().toString());
        String holdId = reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)),
                "HOLD_CREATED").get("hold_id").asText();
        Instant withNanos = Instant.now().plus(Duration.ofDays(2)).truncatedTo(ChronoUnit.SECONDS)
                .plusNanos(123_456_789);

        for (int attempt = 0; attempt < 2; attempt++) {
            JsonNode reply = replyEnvelope(command("HOLD_EXPIRY_EXTEND_REQUESTED",
                    extensionPayload(order, withNanos)), "HOLDS_EXPIRY_EXTENDED", extensionKey(order)).get("payload");
            assertEquals(holdId, reply.get("extended_hold_ids").get(0).asText(), "attempt " + attempt);
        }
        JsonNode increased = reply(command("HOLD_INCREASE_REQUESTED", increasePayload(holdId, "450.00")),
                "HOLD_INCREASED");
        assertEquals(withNanos.truncatedTo(ChronoUnit.MICROS), Instant.parse(increased.get("expires_at").asText()));
    }

    @Test
    @DisplayName("Extension mas alla del tope de 16 dias: HOLD_REJECTED/INVALID_TTL con key de la orden")
    void anExtensionBeyondTheTtlCapIsRejected() throws Exception {
        String order = orderKey(UUID.randomUUID().toString());
        reply(command("HOLD_CREATE_REQUESTED", auctionPayload(order, "300.00", AUCTION_TTL)), "HOLD_CREATED");
        Instant tooFar = Instant.now().plus(Duration.ofDays(17)).truncatedTo(ChronoUnit.SECONDS);

        JsonNode rejected = replyEnvelope(command("HOLD_EXPIRY_EXTEND_REQUESTED",
                extensionPayload(order, tooFar)), "HOLD_REJECTED", extensionKey(order)).get("payload");

        assertEquals("INVALID_TTL", rejected.get("reason").asText());
    }

    // ---------- helpers ----------

    /** Publishes a command like Market and returns its eventId. */
    private String command(String eventType, String payload) throws Exception {
        String eventId = UUID.randomUUID().toString();
        send(ACCOUNTING_EVENTS, envelope(eventId, eventType, payload));
        return eventId;
    }

    /** Waits for the reply of a command, publishes it with the relay and returns its payload from the broker. */
    private JsonNode reply(String commandId, String eventType) throws Exception {
        return replyEnvelope(commandId, eventType, accountKey()).get("payload");
    }

    private JsonNode replyEnvelope(String commandId, String eventType, String key) throws Exception {
        waitUntil(() -> count("SELECT COUNT(*) FROM processed_events WHERE event_id = ? "
                + "AND result_payload IS NOT NULL", commandId) == 1);
        relay.publishPending();
        JsonNode reply = published(commandId, eventType, 1, key).get(0);
        assertEquals(commandId, reply.get("payload").get("correlation_id").asText());
        return reply;
    }

    private String envelope(String eventId, String eventType, String payload) {
        track(eventId);
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + eventType + "\",\"event_version\":1,"
                + "\"timestamp\":\"2026-10-05T12:00:00Z\",\"producer\":\"" + MARKET + "\",\"payload\":" + payload + "}";
    }

    private String unenrolled(String eventId) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"STUDENT_UNENROLLED\",\"event_version\":1,"
                + "\"timestamp\":\"2026-10-05T12:00:00Z\",\"producer\":\"" + COURSES + "\","
                + "\"payload\":{\"enrollment_id\":\"" + enrollment + "\",\"course_cohort_id\":\"" + course + "\","
                + "\"student_id\":\"" + student + "\",\"reason\":\"Baja solicitada por el alumno\","
                + "\"performed_by_user_id\":\"" + student + "\",\"unenrolled_at\":\"2026-10-05T12:00:00Z\"}}";
    }

    private String orderKey(String order) {
        orderKeys.add(order);
        return order;
    }

    private String extensionPayload(String order, Instant newExpiresAt) {
        return "{\"order_id\":\"" + order + "\",\"course_id\":\"" + course + "\",\"new_expires_at\":\""
                + newExpiresAt + "\"}";
    }

    /** Key of the replies about a whole order, whose holds may belong to several students. */
    private String extensionKey(String order) {
        return course + ":" + order;
    }

    private String accountKey() {
        return student + ":" + course;
    }

    private String track(String eventId) {
        eventIds.add(eventId);
        return eventId;
    }

    private String createPayload(String order, String type, String amount) {
        return "{\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\",\"order_id\":\"" + order
                + "\",\"order_type\":\"" + type + "\",\"amount\":" + amount + "}";
    }

    private String auctionPayload(String order, String amount, long ttlSeconds) {
        return "{\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\",\"order_id\":\"" + order
                + "\",\"order_type\":\"AUCTION_BID\",\"amount\":" + amount + ",\"ttl_seconds\":" + ttlSeconds + "}";
    }

    private static String increasePayload(String holdId, String newTotal) {
        return "{\"hold_id\":\"" + holdId + "\",\"new_total_amount\":" + newTotal + "}";
    }

    private static String releasePayload(String holdId, String reason) {
        return "{\"hold_id\":\"" + holdId + "\",\"release_reason\":\"" + reason + "\"}";
    }

    private static String holdPayload(String holdId) {
        return "{\"hold_id\":\"" + holdId + "\"}";
    }

    private void send(String topic, String json) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            String key = COURSES_EVENTS.equals(topic) ? course : accountKey();
            producer.send(TestOrganizations.kafkaRecord(topic, key, json)).get(30, TimeUnit.SECONDS);
        }
    }

    /**
     * Reads accounting.events from the start with a fresh group until it finds the expected number of
     * messages of that eventType that mention the marker. The topic is shared by every test.
     */
    private List<JsonNode> published(String marker, String eventType, int expected) throws Exception {
        return published(marker, eventType, expected, accountKey());
    }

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

    private ConsumerRecord<String, String> deadLetter(String marker) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers,
                ConsumerConfig.GROUP_ID_CONFIG, "test-dlt-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(ACCOUNTING_EVENTS + ".DLT"));
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TIMEOUT_MILLIS);
            while (System.nanoTime() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                    if (record.value() != null && record.value().contains(marker)) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("No DLT record for " + marker);
    }

    private void assertBalances(String total, String reserved) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT total_balance, reserved_balance FROM student_accounts WHERE id = ?", accountId.toString());
        assertEquals(0, new BigDecimal(total).compareTo((BigDecimal) row.get("total_balance")), "total_balance");
        assertEquals(0, new BigDecimal(reserved).compareTo((BigDecimal) row.get("reserved_balance")),
                "reserved_balance");
    }

    private String holdColumn(String holdId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM coin_holds WHERE id = ?", String.class, holdId);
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
}
