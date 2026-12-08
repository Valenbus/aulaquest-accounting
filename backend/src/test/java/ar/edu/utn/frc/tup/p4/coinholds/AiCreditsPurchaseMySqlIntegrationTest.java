package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Purchase of an AI credits pack, end to end against real MySQL 8, with the flags of production:
 * Mercado's hold arrives by Kafka (its default transport outside dev; the synchronous HTTP hold,
 * {@code app.holds.http.enabled}, is off here to pin that path), and LLM reads it back by HTTP with
 * its own token before delivering the credits (#434).
 *
 * <p>It pins what LLM's verifier requires of {@code GET /holds}: every field below present and not
 * null, and {@code COMMITTED} once Mercado confirmed. It also pins what Accounting does not do:
 * the purchase is one {@code DIRECT_PURCHASE_DEBIT} and nothing reaches the inventory, because
 * credits are LLM's, never Accounting's. DELETE is fixture-only.</p>
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.holds.queries.enabled=true",
        "app.holds.http.enabled=false",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class AiCreditsPurchaseMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String MARKET = "market-service";
    private static final String LLM = "llm-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    /** Mercado sends the offer as its canonical decimal (`AiCreditOfferRef`). */
    private static final String OFFER = "42";
    private static final int CREDITS = 5000;

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private HoldEventListener listener;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;

    private MockMvc mvc;
    private final List<String> commandIds = new ArrayList<>();
    private String student;
    private String course;
    private String order;
    private UUID accountId;

    @BeforeEach
    void openAccount() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        order = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
    }

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : commandIds) {
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course);
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM coin_holds WHERE account_id = ?)", accountId.toString());
        LedgerCleanup.deleteAccountEntries(jdbc, "coins_ledgers", accountId.toString());
        jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
        commandIds.clear();
    }

    @Test
    void llmReadsTheConfirmedPurchaseByHoldIdWithEveryFieldItRequires() throws Exception {
        String holdId = buyThePack();

        assertTheHoldLlmVerifies(mvc.perform(asLlm(get("/api/accounting/holds/{holdId}", holdId))), holdId);
    }

    @Test
    void llmReadsTheSamePurchaseByOrderWhenItHasNoHoldId() throws Exception {
        String holdId = buyThePack();

        assertTheHoldLlmVerifies(mvc.perform(asLlm(get("/api/accounting/holds")
                .param("course_id", course)
                .param("student_id", student)
                .param("order_id", order))), holdId);
    }

    @Test
    void aHeldPurchaseReadsAsPendingSoLlmDoesNotDeliverYet() throws Exception {
        send("HOLD_CREATE_REQUESTED", createPayload());
        String holdId = holdIdOfOrder();

        mvc.perform(asLlm(get("/api/accounting/holds/{holdId}", holdId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.offer_id").value(OFFER))
                .andExpect(jsonPath("$.credits_quantity").value(CREDITS));
    }

    @Test
    void thePurchaseIsOneDebitOfCoinsAndNothingReachesTheInventory() {
        buyThePack();

        Map<String, Object> entry = jdbc.queryForMap("SELECT amount, movement_type, source_reference_id "
                + "FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        assertEquals("DIRECT_PURCHASE_DEBIT", entry.get("movement_type"));
        assertEquals(0, new BigDecimal("-40.00").compareTo((BigDecimal) entry.get("amount")));
        assertEquals(order, entry.get("source_reference_id"));
        Map<String, Object> balances = jdbc.queryForMap("SELECT total_balance, reserved_balance "
                + "FROM student_accounts WHERE id = ?", accountId.toString());
        assertEquals(0, new BigDecimal("960.00").compareTo((BigDecimal) balances.get("total_balance")));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) balances.get("reserved_balance")));
        assertEquals(0, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?", accountId.toString()));
    }

    @Test
    void aServiceWithoutTheReadScopeCannotReadThePurchase() throws Exception {
        String holdId = buyThePack();

        mvc.perform(get("/api/accounting/holds/{holdId}", holdId)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", LLM)
                        .header("X-Service-Scopes", "MS")
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isForbidden());
    }

    @Test
    void aPurchaseOfAnotherOrganizationReadsAsMissing() throws Exception {
        String holdId = buyThePack();

        mvc.perform(get("/api/accounting/holds/{holdId}", holdId)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", LLM)
                        .header("X-Service-Scopes", "MS," + ServiceScopes.ACCOUNT_READ)
                        .header("X-Organization-Id", TestOrganizations.OTHER))
                .andExpect(status().isNotFound());
    }

    @Test
    void refusedPurchaseDueToInsufficientBalanceLeavesHoldReleasedSoLlmCanCancelReservation() throws Exception {
        String payload = "{\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\",\"order_id\":\"" + order
                + "\",\"order_type\":\"DIRECT_PURCHASE\",\"amount\":5000.00,\"offer_id\":\"" + OFFER
                + "\",\"credits_quantity\":" + CREDITS + "}";
        send("HOLD_CREATE_REQUESTED", payload);

        mvc.perform(asLlm(get("/api/accounting/holds")
                        .param("course_id", course)
                        .param("student_id", student)
                        .param("order_id", order)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(order))
                .andExpect(jsonPath("$.order_type").value("DIRECT_PURCHASE"))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.release_reason").value("PURCHASE_REJECTED"))
                .andExpect(jsonPath("$.offer_id").value(OFFER))
                .andExpect(jsonPath("$.credits_quantity").value(CREDITS))
                .andExpect(jsonPath("$.amount").value(5000.0));

        Map<String, Object> balances = jdbc.queryForMap("SELECT total_balance, reserved_balance "
                + "FROM student_accounts WHERE id = ?", accountId.toString());
        assertEquals(0, new BigDecimal("1000.00").compareTo((BigDecimal) balances.get("total_balance")));
        assertEquals(0, BigDecimal.ZERO.compareTo((BigDecimal) balances.get("reserved_balance")));
    }

    // ---------- helpers ----------

    /** Mercado's two commands for a pack of 5000 credits at 40 coins: hold, then confirm. */
    private String buyThePack() {
        send("HOLD_CREATE_REQUESTED", createPayload());
        String holdId = holdIdOfOrder();
        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\"}");
        return holdId;
    }

    private void assertTheHoldLlmVerifies(ResultActions response, String holdId) throws Exception {
        response.andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId))
                .andExpect(jsonPath("$.order_id").value(order))
                .andExpect(jsonPath("$.order_type").value("DIRECT_PURCHASE"))
                .andExpect(jsonPath("$.status").value("COMMITTED"))
                .andExpect(jsonPath("$.organization_id").value(TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(jsonPath("$.course_id").value(course))
                .andExpect(jsonPath("$.student_id").value(student))
                .andExpect(jsonPath("$.offer_id").value(OFFER))
                .andExpect(jsonPath("$.credits_quantity").value(CREDITS))
                .andExpect(jsonPath("$.amount").value(40.0));
    }

    private void send(String eventType, String payload) {
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);
        listener.onCommand(EventEnvelope.builder().eventId(eventId).eventType(eventType).producer(MARKET)
                .payload(payload).build());
    }

    private String createPayload() {
        return "{\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\",\"order_id\":\"" + order
                + "\",\"order_type\":\"DIRECT_PURCHASE\",\"amount\":40.00,\"offer_id\":\"" + OFFER
                + "\",\"credits_quantity\":" + CREDITS + "}";
    }

    private String holdIdOfOrder() {
        return jdbc.queryForObject("SELECT id FROM coin_holds WHERE account_id = ? AND order_id = ?",
                String.class, accountId.toString(), order);
    }

    private static MockHttpServletRequestBuilder asLlm(MockHttpServletRequestBuilder builder) {
        return builder.header("X-Principal-Type", "service")
                .header("X-Service-Id", LLM)
                .header("X-Service-Scopes", "MS," + ServiceScopes.ACCOUNT_READ)
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
