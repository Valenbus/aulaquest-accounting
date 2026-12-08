package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldSyncResult;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldSyncRejectionException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InsufficientBalanceException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandProcessor;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandSyncProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The synchronous direct-purchase path over the real CommandReplyProcessor and
 * HoldCommandProcessor: no HOLD_* reaches the outbox, every rejection is saved under its
 * request_id, a hold of another organization reads as missing and a reused request_id
 * with another body is a conflict.
 */
class HoldCommandSyncProcessorTest {
    private static final String PRODUCER = "topic-09-marketplace";
    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");
    private static final BigDecimal FIFTY = new BigDecimal("50.00");
    private static final CoinHoldCommandType CREATE = CoinHoldCommandType.HOLD_CREATE_REQUESTED;
    private static final CoinHoldCommandType CONFIRM = CoinHoldCommandType.HOLD_CONFIRM_REQUESTED;

    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final HoldTransactionService holdService = mock(HoldTransactionService.class);
    private final CoinHoldRepository holdRepository = mock(CoinHoldRepository.class);
    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final String eventId = UUID.randomUUID().toString();
    private HoldCommandSyncProcessor sync;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(processedEvents.saveResultPayload(anyString(), anyString())).thenReturn(1);
        CommandReplyProcessor commandReplies = new CommandReplyProcessor(transactionManager, processedEvents,
                outbox, mapper);
        HoldCommandProcessor processor = new HoldCommandProcessor(commandReplies, holdService, holdRepository,
                mapper, Clock.fixed(NOW, ZoneOffset.UTC), new AuditLogger(), new CoinHoldMetrics(registry));
        sync = new HoldCommandSyncProcessor(processor, commandReplies, holdRepository, accounts, mapper);
    }

    @Test
    void appliedCreateReturnsTheHoldAndWritesNoOutbox() {
        String order = UUID.randomUUID().toString();
        CoinHoldEntity hold = hold(order, HoldOrderType.DIRECT_PURCHASE);
        firstDelivery();
        when(holdService.createHold("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE, FIFTY, null,
                HoldPurchaseReference.NONE)).thenReturn(hold);

        CoinHoldSyncResult<CoinHoldCreateResponse> result = sync.create(context(CREATE), create(order, FIFTY,
                HoldOrderType.DIRECT_PURCHASE));

        assertFalse(result.isReplay());
        assertEquals(hold.getId(), result.body().holdId());
        assertEquals(HoldStatus.PENDING, result.body().status());
        verifyNoInteractions(outbox);
        assertEquals(1, httpCommands("create", "applied", "none"));
    }

    @Test
    void rejectedCreateIsSavedAndMappedToItsCode() {
        firstDelivery();
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InsufficientBalanceException(UUID.randomUUID(), BigDecimal.TEN));

        HoldSyncRejectionException thrown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.create(context(CREATE), create(UUID.randomUUID().toString(), FIFTY,
                        HoldOrderType.DIRECT_PURCHASE)));

        assertEquals(ApiErrorCode.INSUFFICIENT_BALANCE, thrown.getErrorCode());
        verify(processedEvents).saveResultPayload(anyString(), anyString());
        verifyNoInteractions(outbox);
        assertEquals(1, httpCommands("create", "rejected", "insufficient_balance"));
    }

    @Test
    void nonPositiveAmountIsARecordedRejectionNotAnError() {
        firstDelivery();
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InvalidAmountException(BigDecimal.ZERO));

        HoldSyncRejectionException thrown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.create(context(CREATE), create(UUID.randomUUID().toString(), BigDecimal.ZERO,
                        HoldOrderType.DIRECT_PURCHASE)));

        assertEquals(ApiErrorCode.INVALID_AMOUNT, thrown.getErrorCode());
        verify(processedEvents).saveResultPayload(anyString(), anyString());
    }

    @Test
    void createRejectedForInsufficientBalanceCallsRecordRejectedPurchase() {
        firstDelivery();
        String order = UUID.randomUUID().toString();
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 100);
        HoldCommand.Create command = new HoldCommand.Create("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE,
                FIFTY, null, reference);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InsufficientBalanceException(UUID.randomUUID(), BigDecimal.TEN));

        assertThrows(HoldSyncRejectionException.class, () -> sync.create(context(CREATE), command));

        verify(holdService).recordRejectedPurchase("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE,
                FIFTY, reference);
    }

    @Test
    void createRejectedForAnotherReasonDoesNotCallRecordRejectedPurchase() {
        firstDelivery();
        String order = UUID.randomUUID().toString();
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 100);
        HoldCommand.Create command = new HoldCommand.Create("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE,
                BigDecimal.ZERO, null, reference);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InvalidAmountException(BigDecimal.ZERO));

        assertThrows(HoldSyncRejectionException.class, () -> sync.create(context(CREATE), command));

        verify(holdService, never()).recordRejectedPurchase(any(), any(), any(), any(), any(), any());
    }

    @Test
    void unknownOrNonDirectOrderTypeIsARecordedInvalidOrderType() {
        firstDelivery();

        HoldSyncRejectionException unknown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.create(context(CREATE), create(UUID.randomUUID().toString(), FIFTY, null)));
        HoldSyncRejectionException auction = assertThrows(HoldSyncRejectionException.class, () ->
                sync.create(context(CREATE), create(UUID.randomUUID().toString(), FIFTY,
                        HoldOrderType.AUCTION_BID)));

        assertEquals(ApiErrorCode.INVALID_ORDER_TYPE, unknown.getErrorCode());
        assertEquals(ApiErrorCode.INVALID_ORDER_TYPE, auction.getErrorCode());
        verifyNoInteractions(holdService);
        assertEquals(2, httpCommands("create", "rejected", "invalid_order_type"));
    }

    @Test
    void replayedCreateReturnsTheSavedHold() throws Exception {
        String order = UUID.randomUUID().toString();
        UUID holdId = UUID.randomUUID();
        savedReply(new StoredCommandReply(UUID.randomUUID().toString(), "HOLD_CREATED", "coin_hold",
                holdId.toString(), "s1:c1", created(holdId, order)));

        CoinHoldSyncResult<CoinHoldCreateResponse> result = sync.create(context(CREATE), create(order, FIFTY,
                HoldOrderType.DIRECT_PURCHASE));

        assertTrue(result.isReplay());
        assertEquals(holdId, result.body().holdId());
        verifyNoInteractions(outbox);
        assertEquals(1, httpCommands("create", "duplicate", "none"));
    }

    @Test
    void reusedRequestIdWithAnotherAmountIsAConflict() throws Exception {
        String order = UUID.randomUUID().toString();
        UUID holdId = UUID.randomUUID();
        savedReply(new StoredCommandReply(UUID.randomUUID().toString(), "HOLD_CREATED", "coin_hold",
                holdId.toString(), "s1:c1", created(holdId, order)));

        HoldSyncRejectionException thrown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.create(context(CREATE), create(order, new BigDecimal("60.00"), HoldOrderType.DIRECT_PURCHASE)));

        assertEquals(ApiErrorCode.REQUEST_ID_CONFLICT, thrown.getErrorCode());
        // Review of #499: a reused id is counted as a conflict, never as a duplicate.
        assertEquals(1, httpCommands("create", "conflict", "none"));
        assertEquals(0, httpCommands("create", "duplicate", "none"));
    }

    @Test
    void reusedRequestIdOfAConfirmIsAConflictOnCreate() throws Exception {
        savedReply(new StoredCommandReply(UUID.randomUUID().toString(), "HOLD_CONFIRMED", "coin_hold",
                UUID.randomUUID().toString(), "s1:c1", "{}"));

        HoldSyncRejectionException thrown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.create(context(CREATE), create(UUID.randomUUID().toString(), FIFTY,
                        HoldOrderType.DIRECT_PURCHASE)));

        assertEquals(ApiErrorCode.REQUEST_ID_CONFLICT, thrown.getErrorCode());
    }

    @Test
    void appliedConfirmReturnsTheCommittedHold() {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE);
        visible(hold);
        firstDelivery();
        when(holdService.confirmHold(hold.getId(), null)).thenReturn(hold);

        CoinHoldSyncResult<CoinHoldConfirmResponse> result = sync.confirm(context(CONFIRM),
                new HoldCommand.Confirm(hold.getId()));

        assertFalse(result.isReplay());
        assertEquals(hold.getId(), result.body().holdId());
        verifyNoInteractions(outbox);
        assertEquals(1, httpCommands("confirm", "applied", "none"));
    }

    @Test
    void confirmOfAnAuctionHoldIsInvalidOrderType() {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID);
        visible(hold);
        firstDelivery();

        HoldSyncRejectionException thrown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.confirm(context(CONFIRM), new HoldCommand.Confirm(hold.getId())));

        assertEquals(ApiErrorCode.INVALID_ORDER_TYPE, thrown.getErrorCode());
        verify(holdService, never()).confirmHold(any(), any());
    }

    @Test
    void confirmOfAHoldOfAnotherOrganizationReadsAsMissing() {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID);
        when(holdRepository.findById(hold.getId())).thenReturn(Optional.of(hold));
        when(accounts.findOptionalByKey(new AccountKey("s1", "c1"))).thenReturn(Optional.empty());
        firstDelivery();

        HoldSyncRejectionException thrown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.confirm(context(CONFIRM), new HoldCommand.Confirm(hold.getId())));

        assertEquals(ApiErrorCode.HOLD_NOT_FOUND, thrown.getErrorCode());
        verify(holdService, never()).confirmHold(any(), any());
        verify(processedEvents).saveResultPayload(anyString(), anyString());
    }

    @Test
    void reusedRequestIdOfAnotherHoldIsAConflictOnConfirm() throws Exception {
        savedReply(new StoredCommandReply(UUID.randomUUID().toString(), "HOLD_CONFIRMED", "coin_hold",
                UUID.randomUUID().toString(), "s1:c1", "{}"));

        HoldSyncRejectionException thrown = assertThrows(HoldSyncRejectionException.class, () ->
                sync.confirm(context(CONFIRM), new HoldCommand.Confirm(UUID.randomUUID())));

        assertEquals(ApiErrorCode.REQUEST_ID_CONFLICT, thrown.getErrorCode());
    }


    private HoldCommandContext context(CoinHoldCommandType type) {
        return new HoldCommandContext(eventId, type, PRODUCER, HoldCommandContext.Transport.HTTP);
    }

    private static HoldCommand.Create create(String order, BigDecimal amount, HoldOrderType type) {
        return new HoldCommand.Create("s1", "c1", order, type, amount, null, HoldPurchaseReference.NONE);
    }

    private void firstDelivery() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
    }

    private void savedReply(StoredCommandReply stored) throws Exception {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(eq(eventId))).thenReturn(Optional.of(mapper.writeValueAsString(stored)));
    }

    private void visible(CoinHoldEntity hold) {
        when(holdRepository.findById(hold.getId())).thenReturn(Optional.of(hold));
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(hold.getAccountId());
        when(accounts.findOptionalByKey(new AccountKey("s1", "c1"))).thenReturn(Optional.of(account));
    }

    private static String created(UUID holdId, String order) {
        return "{\"hold_id\":\"" + holdId + "\",\"student_id\":\"s1\",\"course_id\":\"c1\","
                + "\"order_id\":\"" + order + "\",\"order_type\":\"DIRECT_PURCHASE\",\"amount\":50.00,"
                + "\"status\":\"PENDING\",\"expires_at\":\"" + NOW.plusSeconds(60) + "\"}";
    }

    private static CoinHoldEntity hold(String order, HoldOrderType type) {
        return CoinHoldEntity.create(new HoldOwner(UUID.randomUUID(), "s1", "c1"),
                new HoldOrder(order, type, FIFTY), NOW.plusSeconds(60), "user");
    }

    private double httpCommands(String command, String result, String reason) {
        return registry.get(CoinHoldMetrics.COMMANDS).tag("command", command).tag("transport", "http")
                .tag("result", result).tag("reason", reason).counter().count();
    }
}
