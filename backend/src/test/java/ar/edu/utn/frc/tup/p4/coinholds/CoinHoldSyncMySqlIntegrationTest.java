package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateRequest;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.holds.http.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300",
        "app.holds.expiration.enabled=true"
})
class CoinHoldSyncMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String SERVICE = "market-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private HoldTransactionService holdService;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper mapper;

    private MockMvc mvc;
    private final List<UUID> createdAccounts = new ArrayList<>();
    private final List<String> commandIds = new ArrayList<>();
    private String student;
    private String course;
    private UUID accountId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
    }

    @AfterEach
    void cleanUp() {
        for (String eventId : commandIds) {
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course);
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                    + "(SELECT id FROM coin_holds WHERE account_id = ?)", account.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
        commandIds.clear();
    }

    @Test
    void createSuccessReservesBalanceAndDoesNotWriteHoldCreatedToOutbox() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(requestId.toString());

        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), "offer-1", 5);

        MvcResult result = mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.order_type").value("DIRECT_PURCHASE"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.amount").value(100))
                .andExpect(jsonPath("$.student_id").value(student))
                .andExpect(jsonPath("$.course_id").value(course))
                .andReturn();

        JsonNode responseNode = mapper.readTree(result.getResponse().getContentAsString());
        String holdId = responseNode.get("hold_id").asText();
        assertNotNull(holdId);

        assertBalances("1000.00", "100.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", orderId.toString()));
        assertEquals("PENDING", holdColumn(holdId, "status"));
        assertEquals("offer-1", holdColumn(holdId, "offer_id"));
        assertEquals("5", holdColumn(holdId, "credits_quantity"));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", requestId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_CREATED' "
                + "AND aggregate_id = ?", holdId));
    }

    @Test
    void replayCreateReturns200WithoutSecondReservationOrOutboxMessage() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(requestId.toString());

        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        // First call: 201 Created
        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isCreated());

        assertBalances("1000.00", "100.00");

        // Second call with same request_id: 200 OK (replay)
        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.amount").value(100));

        // Balances must not be double-reserved!
        assertBalances("1000.00", "100.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", orderId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", requestId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_CREATED'"));
    }

    @Test
    void insufficientBalanceReturns409AndRegistersRejectionWithoutOutboxMessage() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(requestId.toString());

        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("5000"), null, null);

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INSUFFICIENT_BALANCE"));

        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", orderId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", requestId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_REJECTED'"));

        // Replay of rejection returns the same 409
        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INSUFFICIENT_BALANCE"));

        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", orderId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", requestId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_REJECTED'"));
    }

    @Test
    void insufficientBalanceWithOfferRecordsReleasedHold() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(requestId.toString());

        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("5000"), "offer-1", 5);

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INSUFFICIENT_BALANCE"));

        assertBalances("1000.00", "0.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ? "
                + "AND status = 'RELEASED' AND release_reason = 'PURCHASE_REJECTED' "
                + "AND offer_id = 'offer-1' AND credits_quantity = 5", orderId.toString()));
    }

    @Test
    void duplicateOrderReturns409HoldAlreadyExists() throws Exception {
        UUID requestId1 = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(requestId1.toString());

        CoinHoldCreateRequest request1 = new CoinHoldCreateRequest(
                requestId1, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request1)))
                .andExpect(status().isCreated());

        UUID requestId2 = UUID.randomUUID();
        commandIds.add(requestId2.toString());
        CoinHoldCreateRequest request2 = new CoinHoldCreateRequest(
                requestId2, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request2)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("HOLD_ALREADY_EXISTS"));
    }

    @Test
    void inactiveAccountReturns409AccountInactive() throws Exception {
        jdbc.update("UPDATE student_accounts SET is_active = false WHERE id = ?", accountId.toString());

        UUID requestId = UUID.randomUUID();
        commandIds.add(requestId.toString());
        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, UUID.randomUUID(), "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"));
    }

    @Test
    void nonDirectPurchaseReturns422InvalidOrderType() throws Exception {
        UUID requestId = UUID.randomUUID();
        commandIds.add(requestId.toString());
        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, UUID.randomUUID(), "AUCTION_BID", new BigDecimal("100"), null, null);

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_ORDER_TYPE"));

        // Replay of this rejection returns the same 422
        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_ORDER_TYPE"));
    }

    @Test
    void unknownOrderTypeReturns422AndIsRecordedForTheReplay() throws Exception {
        UUID requestId = UUID.randomUUID();
        commandIds.add(requestId.toString());
        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, UUID.randomUUID(), "FOO", new BigDecimal("100"), null, null);

        for (int call = 0; call < 2; call++) {
            mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(request)))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.error").value("INVALID_ORDER_TYPE"));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", requestId.toString()));
        assertBalances("1000.00", "0.00");
    }

    @Test
    void nonPositiveAmountReturns422AndIsRecordedForTheReplay() throws Exception {
        UUID requestId = UUID.randomUUID();
        commandIds.add(requestId.toString());
        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, student, UUID.randomUUID(), "DIRECT_PURCHASE", new BigDecimal("0"), null, null);

        for (int call = 0; call < 2; call++) {
            mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(mapper.writeValueAsString(request)))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.error").value("INVALID_AMOUNT"));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", requestId.toString()));
        assertBalances("1000.00", "0.00");
    }

    // Review of #499, A: the amount is read as a decimal, as in HOLD_CREATE_REQUESTED, so a
    // fraction is reserved exactly and never truncated to an integer.
    @Test
    void decimalAmountIsReservedExactly() throws Exception {
        UUID requestId = UUID.randomUUID();
        commandIds.add(requestId.toString());

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody(requestId, UUID.randomUUID(), "12.50", null)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(12.5));

        assertBalances("1000.00", "12.50");
    }

    // Review of #499, A: more than 2 decimals does not fit DECIMAL(12,2); the hold rejects it
    // as INVALID_AMOUNT and the rejection is recorded under the request_id.
    @Test
    void amountWithMoreThanTwoDecimalsReturns422AndIsRecordedForTheReplay() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(requestId.toString());

        for (int call = 0; call < 2; call++) {
            mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(createBody(requestId, orderId, "12.555", null)))
                    .andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.error").value("INVALID_AMOUNT"));
        }
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", requestId.toString()));
        assertBalances("1000.00", "0.00");
    }

    // Review of #499, A: credits_quantity stays an integer, as in Kafka, but strict: a decimal
    // or a text is a 400 before anything is processed, never a truncated quantity.
    @Test
    void creditsQuantityThatIsNotAnIntegerLiteralReturns400() throws Exception {
        for (String credits : List.of("2.5", "\"2\"")) {
            UUID requestId = UUID.randomUUID();
            mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(createBody(requestId, UUID.randomUUID(), "100", credits)))
                    .andExpect(status().isBadRequest());
            assertEquals(0, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                    requestId.toString()));
        }
        assertBalances("1000.00", "0.00");
    }

    @Test
    void replayWithAnotherAmountReturns409RequestIdConflict() throws Exception {
        UUID requestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(requestId.toString());
        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CoinHoldCreateRequest(
                                requestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null))))
                .andExpect(status().isCreated());

        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CoinHoldCreateRequest(
                                requestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("200"), null, null))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("REQUEST_ID_CONFLICT"));
        assertBalances("1000.00", "100.00");
    }

    @Test
    void confirmOfAHoldOfAnotherOrganizationReturns404() throws Exception {
        CoinHoldEntity hold = transaction.execute(status ->
                holdService.createHold(student, course, UUID.randomUUID().toString(),
                        HoldOrderType.AUCTION_BID, new BigDecimal("100.00"), 300L));
        assertNotNull(hold);
        UUID confirmRequestId = UUID.randomUUID();
        commandIds.add(confirmRequestId.toString());

        mvc.perform(post("/api/accounting/holds/{holdId}/confirm", hold.getId())
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", SERVICE)
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                        .header("X-Organization-Id", TestOrganizations.OTHER)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(new CoinHoldConfirmRequest(confirmRequestId, null))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));
        assertBalances("1000.00", "100.00");
    }

    @Test
    void confirmSuccessDebitsBalanceAndPublishesBalanceDebitedWithoutHoldConfirmed() throws Exception {
        UUID createRequestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(createRequestId.toString());

        CoinHoldCreateRequest createRequest = new CoinHoldCreateRequest(
                createRequestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        MvcResult createResult = mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        String holdId = mapper.readTree(createResult.getResponse().getContentAsString()).get("hold_id").asText();

        UUID confirmRequestId = UUID.randomUUID();
        commandIds.add(confirmRequestId.toString());
        CoinHoldConfirmRequest confirmRequest = new CoinHoldConfirmRequest(confirmRequestId, null);

        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId))
                .andExpect(jsonPath("$.order_id").value(orderId.toString()))
                .andExpect(jsonPath("$.order_type").value("DIRECT_PURCHASE"))
                .andExpect(jsonPath("$.status").value("COMMITTED"))
                .andExpect(jsonPath("$.amount").value(100));

        assertBalances("900.00", "0.00");
        assertEquals("COMMITTED", holdColumn(holdId, "status"));

        // Ledger check
        Map<String, Object> ledger = jdbc.queryForMap("SELECT amount, balance_after, movement_type, "
                + "source_reference_id FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        assertEquals(0, new BigDecimal("-100.00").compareTo((BigDecimal) ledger.get("amount")));
        assertEquals(0, new BigDecimal("900.00").compareTo((BigDecimal) ledger.get("balance_after")));
        assertEquals("DIRECT_PURCHASE_DEBIT", ledger.get("movement_type"));
        assertEquals(orderId.toString(), ledger.get("source_reference_id"));

        // Outbox check: BALANCE_DEBITED must be published, but HOLD_CONFIRMED must NOT!
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'BALANCE_DEBITED'"));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_CONFIRMED'"));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_CREATED'"));
    }

    @Test
    void replayConfirmReturns200WithoutSecondDebitOrOutboxMessage() throws Exception {
        UUID createRequestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(createRequestId.toString());

        CoinHoldCreateRequest createRequest = new CoinHoldCreateRequest(
                createRequestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        MvcResult createResult = mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        String holdId = mapper.readTree(createResult.getResponse().getContentAsString()).get("hold_id").asText();

        UUID confirmRequestId = UUID.randomUUID();
        commandIds.add(confirmRequestId.toString());
        CoinHoldConfirmRequest confirmRequest = new CoinHoldConfirmRequest(confirmRequestId, null);

        // First confirm
        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isOk());

        assertBalances("900.00", "0.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'BALANCE_DEBITED'"));

        // Second confirm with same request_id (replay)
        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMMITTED"))
                .andExpect(jsonPath("$.amount").value(100));

        // Balances and ledger must be unchanged
        assertBalances("900.00", "0.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'BALANCE_DEBITED'"));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'HOLD_CONFIRMED'"));
    }

    @Test
    void confirmExpiredHoldReturns409InvalidHoldState() throws Exception {
        UUID createRequestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(createRequestId.toString());

        CoinHoldCreateRequest createRequest = new CoinHoldCreateRequest(
                createRequestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        MvcResult createResult = mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        String holdId = mapper.readTree(createResult.getResponse().getContentAsString()).get("hold_id").asText();

        // Expire the hold in database
        jdbc.update("UPDATE coin_holds SET expires_at = CURRENT_TIMESTAMP(6) - INTERVAL 10 SECOND WHERE id = ?",
                holdId);

        UUID confirmRequestId = UUID.randomUUID();
        commandIds.add(confirmRequestId.toString());
        CoinHoldConfirmRequest confirmRequest = new CoinHoldConfirmRequest(confirmRequestId, null);

        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("INVALID_HOLD_STATE"));

        assertBalances("1000.00", "100.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    void confirmUnknownHoldReturns404HoldNotFound() throws Exception {
        UUID unknownHoldId = UUID.randomUUID();
        UUID confirmRequestId = UUID.randomUUID();
        commandIds.add(confirmRequestId.toString());
        CoinHoldConfirmRequest confirmRequest = new CoinHoldConfirmRequest(confirmRequestId, null);

        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", unknownHoldId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));
    }

    @Test
    void confirmAuctionHoldReturns422InvalidOrderTypeAndDoesNotDebit() throws Exception {
        UUID orderId = UUID.randomUUID();
        CoinHoldEntity hold = transaction.execute(status ->
                holdService.createHold(student, course, orderId.toString(),
                        HoldOrderType.AUCTION_BID, new BigDecimal("100.00"), 300L));
        assertNotNull(hold);
        UUID holdId = hold.getId();

        UUID confirmRequestId = UUID.randomUUID();
        commandIds.add(confirmRequestId.toString());
        CoinHoldConfirmRequest confirmRequest = new CoinHoldConfirmRequest(confirmRequestId, null);

        // 1st call: 422 INVALID_ORDER_TYPE
        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_ORDER_TYPE"));

        assertBalances("1000.00", "100.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'BALANCE_DEBITED'"));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", confirmRequestId.toString()));

        // Replay of this rejection returns the same 422 without debiting
        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error").value("INVALID_ORDER_TYPE"));

        assertBalances("1000.00", "100.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    void confirmWithInvalidSettlementReturns400MalformedCommand() throws Exception {
        UUID createRequestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(createRequestId.toString());

        CoinHoldCreateRequest createRequest = new CoinHoldCreateRequest(
                createRequestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        MvcResult createResult = mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        String holdId = mapper.readTree(createResult.getResponse().getContentAsString()).get("hold_id").asText();

        UUID confirmRequestId = UUID.randomUUID();
        commandIds.add(confirmRequestId.toString());
        String body = "{\"request_id\":\"" + confirmRequestId + "\",\"settlement\":\"UNKNOWN_SETTLEMENT\"}";

        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("MALFORMED_COMMAND"));

        assertBalances("1000.00", "100.00");
    }

    @Test
    void requestIdConflictCrossEndpointsReturns409RequestIdConflict() throws Exception {
        UUID sharedRequestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        commandIds.add(sharedRequestId.toString());

        CoinHoldCreateRequest createRequest = new CoinHoldCreateRequest(
                sharedRequestId, student, orderId, "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        // 1. Create a hold with sharedRequestId -> 201 Created
        MvcResult createResult = mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createRequest)))
                .andExpect(status().isCreated())
                .andReturn();

        String holdId = mapper.readTree(createResult.getResponse().getContentAsString()).get("hold_id").asText();

        // 2. Try to confirm with the SAME requestId (sharedRequestId) -> 409 REQUEST_ID_CONFLICT
        CoinHoldConfirmRequest confirmRequest = new CoinHoldConfirmRequest(sharedRequestId, null);
        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", holdId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirmRequest)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("REQUEST_ID_CONFLICT"));

        // 3. Create another hold and confirm it with confirm2RequestId
        UUID create2RequestId = UUID.randomUUID();
        UUID order2Id = UUID.randomUUID();
        commandIds.add(create2RequestId.toString());
        CoinHoldCreateRequest create2Request = new CoinHoldCreateRequest(
                create2RequestId, student, order2Id, "DIRECT_PURCHASE", new BigDecimal("50"), null, null);

        MvcResult create2Result = mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(create2Request)))
                .andExpect(status().isCreated())
                .andReturn();
        String hold2Id = mapper.readTree(create2Result.getResponse().getContentAsString()).get("hold_id").asText();

        UUID confirm2RequestId = UUID.randomUUID();
        commandIds.add(confirm2RequestId.toString());
        CoinHoldConfirmRequest confirm2Request = new CoinHoldConfirmRequest(confirm2RequestId, null);
        mvc.perform(authenticated(post("/api/accounting/holds/{holdId}/confirm", hold2Id))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(confirm2Request)))
                .andExpect(status().isOk());

        // 4. Try to create a new hold using confirm2RequestId -> 409 REQUEST_ID_CONFLICT
        CoinHoldCreateRequest createConflictRequest = new CoinHoldCreateRequest(
                confirm2RequestId, student, UUID.randomUUID(), "DIRECT_PURCHASE", new BigDecimal("50"), null, null);
        mvc.perform(authenticated(post("/api/accounting/courses/{courseId}/coin-holds", course))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(createConflictRequest)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("REQUEST_ID_CONFLICT"));
    }

    private static MockHttpServletRequestBuilder authenticated(MockHttpServletRequestBuilder builder) {
        return builder.header("X-Principal-Type", "service")
                .header("X-Service-Id", SERVICE)
                .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
    }

    // Raw JSON, so the amount and credits_quantity literals reach Jackson exactly as written.
    private String createBody(UUID requestId, UUID orderId, String amountLiteral, String creditsLiteral) {
        String credits = creditsLiteral == null ? "" : ",\"credits_quantity\":" + creditsLiteral;
        return "{\"request_id\":\"" + requestId + "\",\"student_id\":\"" + student
                + "\",\"order_id\":\"" + orderId + "\",\"order_type\":\"DIRECT_PURCHASE\""
                + ",\"amount\":" + amountLiteral + credits + "}";
    }

    private void assertBalances(String expectedTotal, String expectedReserved) {
        Map<String, Object> account = jdbc.queryForMap(
                "SELECT total_balance, reserved_balance FROM student_accounts WHERE id = ?",
                accountId.toString());
        assertEquals(0, new BigDecimal(expectedTotal).compareTo((BigDecimal) account.get("total_balance")),
                "total_balance mismatch");
        assertEquals(0, new BigDecimal(expectedReserved).compareTo((BigDecimal) account.get("reserved_balance")),
                "reserved_balance mismatch");
    }

    private String holdColumn(String holdId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM coin_holds WHERE id = ?", String.class, holdId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
