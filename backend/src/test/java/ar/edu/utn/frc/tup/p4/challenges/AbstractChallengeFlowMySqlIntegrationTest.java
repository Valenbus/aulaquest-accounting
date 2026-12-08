package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Base of the challenge-flow tests against real MySQL 8, with every flag of the flow on
 * and no double: the item is bought (ITEM_CONFIRMED on market.events) and equipped
 * (ITEM_EQUIP_REQUESTED on accounting.events) through their real handlers, Motor reserves
 * through the real HTTP endpoint and security chain, and then settles (CHALLENGE_COMPLETED)
 * or aborts (CHALLENGE_ABORTED) the attempt on challenges.events. Inbound events go
 * through the common dispatcher exactly as the Kafka listener hands them over, without a
 * broker.
 * <p>Motor's attempt id travels as challengeId in the reservation and as id_attempt in
 * Motor's events, and it is the challengeId of the whole flow. Motor's challenge_id (fixed
 * per challenge) is deliberately a different value here: settling by it would not find the
 * reservation (decision 2026-09-28, see CLAUDE.md).
 * <p>Accounts come from {@code StudentAccountFixtures}, through the inherited
 * {@code createAccount}: enrollment has its own listener and its own tests. The MySQL
 * container is shared: {@link #deleteDomainData} deletes what each test created.
 * <p>The payload builders ({@link #completed}, {@link #completedRecovery}, {@link #aborted})
 * are the only place that knows the field names of Motor's payload.
 * <p>{@code app.accounts.lifecycle-enabled} is deliberately off here: it starts the real {@code CoursesEventsListener}
 * (a Kafka consumer of the service's group) and the pending cohort archive jobs, and most of the flow does not need
 * them. {@code ChallengeSettlementAtomicityMySqlIntegrationTest} turns it on for scenario 41 (account deactivation
 * racing a settlement), which gives that class its own Spring context.
 * <p>The subclasses that add no properties share one Spring context. The three collaborators of the settlement
 * are spied here so the atomicity tests can make one of them fail at an exact point; a spy
 * calls the real method unless a test stubs it, and Mockito clears the stubs after each test.
 */
@TestPropertySource(properties = {
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.coins.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.inventory.equipment.enabled=true",
        "app.challenges.reservations.enabled=true",
        "app.challenges.resolver.enabled=true"
})
abstract class AbstractChallengeFlowMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    // Producer names are the ones each team publishes in its develop (checked 2026-09-30). They do not all follow
    // the tema-XX-service-name format of contratos-kafka v5 and may change once the teams agree on them; Accounting
    // does not validate the producer, it only stores it, so the tests only need these constants to stay consistent.
    protected static final String MARKET = InventoryItemFixtures.MARKET_PRODUCER;
    protected static final String MOTOR = "tema-03-challenges-service";
    protected static final String COURSES = "tema-02-cursos-matricula";
    protected static final String ROADMAP = InventoryItemFixtures.ROADMAP_PRODUCER;
    protected static final String MARKET_EVENTS = "market.events";
    protected static final String ACCOUNTING_EVENTS = "accounting.events";
    protected static final String CHALLENGES_EVENTS = "challenges.events";
    protected static final String SINGLE_CHARGE_ITEM = InventoryItemFixtures.SINGLE_CHARGE_ITEM;
    protected static final String TWO_CHARGE_ITEM = InventoryItemFixtures.TWO_CHARGE_ITEM;
    protected static final String SHIELD = InventoryItemFixtures.SHIELD;
    protected static final String ABSORB_FAILURE = InventoryItemFixtures.ABSORB_FAILURE;
    protected static final int INITIAL_LIVES = 3;
    /** Motor's fixed challenge id: never the attempt, never used by Accounting. */
    protected static final String MOTOR_CHALLENGE_ID = "66666666-6666-6666-6666-666666666666";
    /** The professor behind the corrections of {@link #rectification} and {@link #reversalOf}. */
    protected static final String CORRECTING_PROFESSOR = "5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11";

    @Autowired
    protected InboundEventDispatcher dispatcher;

    @Autowired
    protected ObjectMapper mapper;

    /** Real beans, spied only to force a technical failure at one exact point (scenario 37). */
    @MockitoSpyBean
    protected CoinsCreditService coinsCreditSpy;

    @MockitoSpyBean
    protected LifeHoldTransactionService lifeHoldSpy;

    @MockitoSpyBean
    protected InventoryItemService inventorySpy;

    /** Spied only to force a technical failure right after the coins of a reversal were written. */
    @MockitoSpyBean
    protected LedgerReversalService ledgerReversalSpy;

    /** PAR-12 lo responde Cursos por cohorte; aca, mockeado (3/3 salvo que el test lo cambie). */
    @MockitoBean
    protected LifeParametersProvider lifeParameters;

    @Autowired
    private WebApplicationContext context;

    protected MockMvc mvc;

    @BeforeEach
    void setUpMockMvc() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @BeforeEach
    void coursesAnswersTheDefaultLives() {
        CohortLivesStub.answer(lifeParameters, CohortLivesStub.DEFAULT_LIVES, CohortLivesStub.DEFAULT_LIVES);
    }

    /**
     * Deletes what the flow writes for an account, before the account itself. Every outbox row
     * of the flow (coins, lives, holds, items, rejections) carries the account's partition key.
     * Fixture-only DELETE: the application never deletes any of these rows.
     * @param accountId account created by {@link #account}, about to be deleted
     */
    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        // A reversal row points at its original and a revision at the account: they go first.
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
        jdbcTemplate.update("DELETE FROM challenge_result_revisions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key = (SELECT CONCAT(student_id, ':', "
                + "course_cohort_id) FROM student_accounts WHERE id = ?)", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM coins_ledgers WHERE account_id = ?", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM life_holds WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM challenge_life_outcomes WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM challenge_settlements WHERE account_id = ?", id);
    }

    // ---- steps of the flow -----------------------------------------------------------------

    /**
     * Market confirms the purchase and the student equips the new instance, both through the common dispatcher,
     * like the Kafka listener does. The item is a BOOST_COINS, not a shield, so an approval does not become
     * SHIELD_APPLIED; {@code InventoryItemFixtures.buyAndEquipItem} defaults to a shield and calls the handlers
     * directly, which is what the tests of the other domains need.
     */
    protected UUID buyAndEquipItem(Fixture account) {
        return buyAndEquipItem(account, InventoryItemFixtures.BOOST_COINS, InventoryItemFixtures.BOOST_COINS_EFFECT);
    }

    /** An equipped boost credited before tpi-accounting#439: it has no factor, on purpose. */
    protected UUID buyAndEquipBoostWithoutFactor(Fixture account, String effect) {
        UUID boost = buyAndEquipItem(account, effect, effect);
        InventoryItemFixtures.removeFactor(jdbcTemplate, boost);
        return boost;
    }

    /** Same as {@link #buyAndEquipItem(Fixture)}, with a caller-chosen item type/effect (e.g. a shield). */
    protected UUID buyAndEquipItem(Fixture account, String itemType, String itemEffect) {
        return buyAndEquipItem(account, SINGLE_CHARGE_ITEM, itemType, itemEffect);
    }

    /** Same as above, with the catalog item that fixes the charges (e.g. {@code TWO_CHARGE_ITEM}). */
    protected UUID buyAndEquipItem(Fixture account, String catalogItemId, String itemType, String itemEffect) {
        String orderId = UUID.randomUUID().toString();
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "%s",
                 "item_name": "%s", "item_type": "%s", "effect": "%s", "applicable_challenge_scope": "ALL", "usable_in_exams": true, "max_charges": %d, "multiplier": %s}
                """.formatted(account.student(), account.course(), orderId, catalogItemId,
                InventoryItemFixtures.defaultItemName(itemType), itemType, itemEffect,
                TWO_CHARGE_ITEM.equals(catalogItemId) ? 2 : 1, InventoryItemFixtures.factorFor(itemEffect)));
        UUID item = UUID.fromString(jdbcTemplate.queryForObject("SELECT id FROM inventory_items WHERE order_id = ?",
                String.class, orderId));
        // The equip command is Roadmap's, not Market's: it asks on behalf of the student.
        dispatch(ACCOUNTING_EVENTS, "ITEM_EQUIP_REQUESTED", ROADMAP, account, """
                {"student_id": "%s", "course_id": "%s", "item_instance_ids": ["%s"], "row": "PRACTICAL"}
                """.formatted(account.student(), account.course(), item));
        assertEquals("EQUIPPED", itemStatus(item));
        return item;
    }

    /** Motor's reservation call with a life at stake, as a service behind the Gateway (MS scope). */
    protected ResultActions reserve(Fixture account, String attempt) throws Exception {
        return reserve(account, attempt, true);
    }

    /** Same as {@link #reserve(Fixture, String)}, saying whether the attempt puts a life at stake. */
    protected ResultActions reserve(Fixture account, String attempt, boolean lifeAtStake) throws Exception {
        return reserveRaw(account.course(), reserveBody(account, attempt, lifeAtStake));
    }

    /** Motor's reservation call with any body, for the requests that are not valid. */
    protected ResultActions reserveRaw(String courseId, String body) throws Exception {
        return mvc.perform(post(reservationRoute(courseId))
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Principal-Type", "service")
                .header("X-Service-Id", "challenges-engine").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.reservation.write")
                .content(body));
    }

    protected static String reservationRoute(String courseId) {
        return "/api/accounting/courses/" + courseId + "/challenge-reservations";
    }

    protected static String reserveBody(Fixture account, String attempt, boolean lifeAtStake) {
        return """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": %b}
                """.formatted(account.student(), attempt, lifeAtStake);
    }

    /** Hands a contratos-kafka v5 envelope to the common dispatcher, as the Kafka listener does. */
    protected void dispatch(String topic, String eventType, String producer, Fixture account, String payload) {
        dispatch(topic, eventType, producer, account, payload, UUID.randomUUID().toString());
    }

    /** Same as {@link #dispatch(String, String, String, Fixture, String)}, with a chosen eventId — for redelivery. */
    protected void dispatch(String topic, String eventType, String producer, Fixture account, String payload,
                            String eventId) {
        trackEvent(eventId);
        deliver(topic, eventType, producer, account, payload, eventId);
    }

    /**
     * Hands the envelope to the dispatcher without tracking the eventId. For the tests that deliver
     * from several threads: they track the eventId once, before, because the tracker is not thread-safe.
     */
    protected void deliver(String topic, String eventType, String producer, Fixture account, String payload,
                           String eventId) {
        dispatcher.dispatch(topic, account.partitionKey(), """
                {"event_id": "%s", "event_type": "%s", "event_version": 1, "timestamp": "2026-09-28T12:00:00Z",
                 "producer": "%s", "payload": %s}
                """.formatted(eventId, eventType, producer, payload), TestOrganizations.TEST_ORGANIZATION_ID);
    }

    // ---- Motor's payloads ------------------------------------------------------------------

    protected static String completed(Fixture account, String attempt, String verdict, String coins,
                                      UUID usedItem) {
        String activeItems = usedItem == null ? "" : "\"" + usedItem + "\"";
        return """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "challenge_type": "NORMAL", "content_type": "PRACTICAL",
                 "resources": {"coins": %s, "add_live": false, "subtract_live": %s, "active_item": [%s]},
                 "result": {"status": "%s"}}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt, coins,
                "DISAPPROVE".equals(verdict), activeItems, verdict);
    }

    /**
     * Motor's closure with the breakdown of bonuses (#585): the total stays in resources.coins and one
     * DAILY_GOAL bonus of {@code bonusCoins} is a part of it, never on top.
     */
    protected static String withBonuses(String closure, String bonusCoins) {
        return closure.replace("\"resources\": {", "\"resources\": {\"bonuses\": [{\"type\": \"DAILY_GOAL\", "
                + "\"coins\": " + bonusCoins + ", \"xp\": 1}], ");
    }

    /**
     * Motor's LLM closure: never subtracts a life, and a null {@code coins} leaves the field out, as Motor can.
     */
    protected static String completedLlm(Fixture account, String attempt, String verdict, String coins,
                                         UUID usedItem) {
        String activeItems = usedItem == null ? "" : "\"" + usedItem + "\"";
        String coinsField = coins == null ? "" : "\"coins\": " + coins + ", ";
        return """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "challenge_type": "LLM", "content_type": "THEORETICAL",
                 "resources": {%s"add_live": false, "subtract_live": false, "active_item": [%s]},
                 "result": {"status": "%s"}}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt, coinsField,
                activeItems, verdict);
    }

    /** Motor's LIVES closure: no reservation was made, and addLive tells the student won a life back. */
    protected static String completedRecovery(Fixture account, String attempt, String verdict) {
        return """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "challenge_type": "LIVES", "content_type": "PRACTICAL",
                 "resources": {"coins": 0, "add_live": %s, "subtract_live": false, "active_item": []},
                 "result": {"status": "%s"}}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt,
                "APPROVED".equals(verdict), verdict);
    }

    protected static String aborted(Fixture account, String attempt) {
        return """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "challenge_type": "NORMAL",
                 "result": {"status": "DISAPPROVE", "closure_reason": "CANCELLED_BY_PROFESSOR"}}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt);
    }

    /**
     * Motor's CHALLENGE_RESULT_RECTIFIED: a professor corrected the grade of a settled attempt.
     * @param revision the result_revision, 2 for the first rectification
     * @param coins the target_coins of the attempt now
     */
    protected static String rectification(Fixture account, String attempt, int revision, String verdict,
                                          String coins) {
        return """
                {"id_user": "%s", "id_course": "%s", "challenge_id": "%s", "id_attempt": "%s",
                 "content_type": "PRACTICAL", "result_revision": %d, "status": "%s", "target_coins": %s,
                 "target_experience": 80, "experience_delta": 10, "previous_status": "APPROVED",
                 "performed_by_user_id": "%s", "reason": "grade corrected by the professor"}
                """.formatted(account.student(), account.course(), MOTOR_CHALLENGE_ID, attempt, revision, verdict,
                coins, CORRECTING_PROFESSOR);
    }

    /** Motor's CHALLENGE_REVERSED: the closure repeated, with the reason and the professor who asks. */
    protected static String reversalOf(String closure) {
        int end = closure.lastIndexOf('}');
        return closure.substring(0, end) + ", \"reason\": \"Intento invalidado\", \"requested_by\": \""
                + CORRECTING_PROFESSOR + "\", \"requested_by_role\": \"PROFESSOR\"}";
    }

    // ---- fixtures and reads ----------------------------------------------------------------

    protected Fixture account(int currentLives) {
        StudentAccountFixtures.CreatedAccount created = createAccount(acc -> entityOf(acc).setCurrentLives(currentLives));
        return new Fixture(created.accountId(), created.key().studentId(), created.key().courseCohortId());
    }

    /**
     * Same as {@link #account(int)}, starting with a balance written straight on the row, with no ledger
     * entry. Such an account does not reconcile, which does not matter here: the coins reconciliation
     * job needs both flags at "true" (matchIfMissing=false) and this base turns neither on.
     */
    protected Fixture account(int currentLives, String initialBalance) {
        StudentAccountFixtures.CreatedAccount created = createAccount(acc -> {
            entityOf(acc).setCurrentLives(currentLives);
            entityOf(acc).setTotalBalance(new BigDecimal(initialBalance));
        });
        return new Fixture(created.accountId(), created.key().studentId(), created.key().courseCohortId());
    }

    /**
     * Deactivates the account directly. The real deactivation does not work yet (it needs
     * AccountCoinReservationsPort), so the scenarios that need an inactive account write the flag.
     * <p>The state this leaves is not one the real deactivation produces: it only clears is_active, so a PENDING
     * hold and its reserved life stay, while the real one releases the holds and zeroes reservedLives. The tests
     * that use it are defensive checks of the rejection; redo them with the real deactivation once it exists.
     */
    protected void deactivate(Fixture account) {
        jdbcTemplate.update("UPDATE student_accounts SET is_active = false WHERE id = ?", account.id().toString());
    }

    /** Deletes the outbox rows of an account that was never created, so a test of an unknown account leaves none. */
    protected void deleteOutboxOf(Fixture account) {
        jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key = ?",
                account.partitionKey());
    }

    /** Total balance of the account, read from its row. */
    protected BigDecimal totalBalance(Fixture account) {
        return jdbcTemplate.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?", BigDecimal.class,
                account.id().toString());
    }

    /** Asserts the total balance of the account, comparing the amount and not its scale. */
    protected void assertBalance(Fixture account, String expected) {
        assertEquals(0, new BigDecimal(expected).compareTo(totalBalance(account)),
                "total balance of the account, expected " + expected + " but was " + totalBalance(account));
    }

    /** Number of life holds the account has, whatever their state. */
    protected int holdCount(Fixture account) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ?", Integer.class,
                account.id().toString());
    }

    /** The challenge that reserves the item, or null when it is not reserved. */
    protected String reservedChallengeId(UUID item) {
        return jdbcTemplate.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?",
                String.class, item.toString());
    }

    protected String holdStatus(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject("SELECT status FROM life_holds WHERE account_id = ? AND challenge_id = ?",
                String.class, account.id().toString(), attempt);
    }

    protected String holdReleaseReason(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject(
                "SELECT release_reason FROM life_holds WHERE account_id = ? AND challenge_id = ?", String.class,
                account.id().toString(), attempt);
    }

    protected int intColumn(Fixture account, String column) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM student_accounts WHERE id = ?", Integer.class,
                account.id().toString());
    }

    protected int ledgerCount(String table, Fixture account, String movementType) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table
                + " WHERE account_id = ? AND movement_type = ?", Integer.class, account.id().toString(),
                movementType);
    }

    /** All the rows of a ledger for the account, whatever their movement type. */
    protected int ledgerRows(String table, Fixture account) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE account_id = ?",
                Integer.class, account.id().toString());
    }

    protected int remainingUses(UUID item) {
        return jdbcTemplate.queryForObject("SELECT remaining_uses FROM inventory_items WHERE id = ?",
                Integer.class, item.toString());
    }

    protected String itemStatus(UUID item) {
        return jdbcTemplate.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class,
                item.toString());
    }

    /** How the first closure of the attempt ended (COMPLETED or ABORTED), or null when it has no row. */
    protected String settlementClosureType(Fixture account, String attempt) {
        List<String> types = jdbcTemplate.queryForList("SELECT closure_type FROM challenge_settlements "
                + "WHERE account_id = ? AND challenge_id = ?", String.class, account.id().toString(), attempt);
        return types.isEmpty() ? null : types.get(0);
    }

    /** Rows of challenge_settlements for the attempt: never more than one. */
    protected int settlementRows(Fixture account, String attempt) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM challenge_settlements WHERE account_id = ? "
                + "AND challenge_id = ?", Integer.class, account.id().toString(), attempt);
    }

    protected String rejectionReason(Fixture account, String attempt) throws Exception {
        return rejectionPayload(account, attempt).get("reason").asText();
    }

    /** The whole payload of the LIQUIDATION_REJECTED of an attempt, as it went to the outbox. */
    protected JsonNode rejectionPayload(Fixture account, String attempt) throws Exception {
        String payload = jdbcTemplate.queryForObject("SELECT payload FROM outbox_events WHERE aggregate_type = "
                        + "'CHALLENGE' AND event_type = 'LIQUIDATION_REJECTED' AND aggregate_id = ? "
                        + "AND partition_key = ?", String.class, attempt, account.partitionKey());
        return mapper.readTree(payload);
    }

    /**
     * The payload of the only event of that type in the account's outbox. Fails if there is none or more.
     * @param account account whose outbox is read
     * @param eventType type of the event, e.g. BALANCE_CREDITED
     * @return the payload as it went to the outbox
     */
    protected JsonNode outboxPayload(Fixture account, String eventType) throws Exception {
        List<String> payloads = jdbcTemplate.queryForList("SELECT payload FROM outbox_events "
                + "WHERE partition_key = ? AND event_type = ?", String.class, account.partitionKey(), eventType);
        assertEquals(1, payloads.size(), eventType + " rows in the outbox of the account");
        return mapper.readTree(payloads.get(0));
    }

    /**
     * The events of the account in the outbox, by type. Every table of the flow writes its
     * outbox rows with the account's partition key, so this is what the flow published.
     * @param account account whose outbox is read
     * @return number of rows per event type
     */
    protected Map<String, Integer> outboxEventTypes(Fixture account) {
        Map<String, Integer> counts = new HashMap<>();
        jdbcTemplate.query("SELECT event_type, COUNT(*) AS total FROM outbox_events WHERE partition_key = ? "
                        + "GROUP BY event_type",
                (RowCallbackHandler) row -> counts.put(row.getString("event_type"), row.getInt("total")),
                account.partitionKey());
        return counts;
    }

    /**
     * Number of rows in the whole idempotency table, so a test can tell how many a flow registered. It is only
     * reliable while the tests run one at a time and nothing else writes to the table; with JUnit parallel
     * execution it would fail intermittently.
     */
    protected long processedEventsCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events", Long.class);
    }

    /** Whether the event has an idempotency row, that is, whether Accounting considers it already processed. */
    protected boolean isRegistered(String eventId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", Integer.class,
                eventId) > 0;
    }

    /** Asserts the idempotency row of an event: its type and the producer that sent it. */
    protected void assertRegistered(String eventId, String eventType) {
        assertEquals(eventType, jdbcTemplate.queryForObject(
                "SELECT event_type FROM processed_events WHERE event_id = ?", String.class, eventId));
        assertEquals(MOTOR, jdbcTemplate.queryForObject(
                "SELECT source_service FROM processed_events WHERE event_id = ?", String.class, eventId));
    }

    /**
     * What the account published since {@code before}: the events added to its outbox, by type. A step is
     * checked against the exact set of events it must publish, so an event that starts to appear without
     * anybody expecting it makes the test fail, instead of going unnoticed because it is not in a list.
     * @param account account whose outbox is read
     * @param before snapshot taken with {@link #outboxEventTypes} right before the step
     * @return number of rows added per event type; empty when the step published nothing
     */
    protected Map<String, Integer> publishedSince(Fixture account, Map<String, Integer> before) {
        Map<String, Integer> added = new HashMap<>();
        outboxEventTypes(account).forEach((type, count) -> {
            int delta = count - before.getOrDefault(type, 0);
            if (delta != 0) {
                added.put(type, delta);
            }
        });
        return added;
    }

    /**
     * Asserts that what the account published since {@code before} is exactly {@code expected}.
     * @param account account whose outbox is read
     * @param before snapshot taken with {@link #outboxEventTypes} right before the step
     * @param expected the events the step must have published, by type; {@code Map.of()} when it publishes none
     */
    protected void assertPublished(Fixture account, Map<String, Integer> before, Map<String, Integer> expected) {
        assertEquals(expected, publishedSince(account, before), "events the step published, by type");
    }

    /** Account created through {@link StudentAccountFixtures}, with the ids the flow needs. */
    protected record Fixture(UUID id, String student, String course) {

        /** Key the outbox and the events use for this account: student and course. */
        String partitionKey() {
            return student + ":" + course;
        }
    }
}
