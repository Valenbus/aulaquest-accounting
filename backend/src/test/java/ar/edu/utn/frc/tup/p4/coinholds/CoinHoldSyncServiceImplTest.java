package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldSyncResult;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldSyncRejectionException;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldSyncServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandSyncProcessor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CoinHoldSyncServiceImplTest {

    private final HoldCommandSyncProcessor processor = mock(HoldCommandSyncProcessor.class);
    private CoinHoldSyncServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new CoinHoldSyncServiceImpl(processor);
    }

    @Test
    void createHoldDelegatesToTheSyncProcessor() {
        UUID requestId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID holdId = UUID.randomUUID();
        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                requestId, "student-1", orderId, "DIRECT_PURCHASE", new BigDecimal("50"), "offer-1", 2);

        CoinHoldCreateResponse response = new CoinHoldCreateResponse(
                holdId, orderId.toString(), HoldOrderType.DIRECT_PURCHASE, HoldStatus.PENDING,
                BigDecimal.valueOf(50), Instant.now(), "student-1", "course-1");
        when(processor.create(any(), any())).thenReturn(new CoinHoldSyncResult<>(response, false));

        CoinHoldSyncResult<CoinHoldCreateResponse> result = service.createHold("course-1", request, "market-service");

        assertFalse(result.isReplay());
        assertEquals(holdId, result.body().holdId());

        ArgumentCaptor<HoldCommandContext> contextCaptor = ArgumentCaptor.forClass(HoldCommandContext.class);
        ArgumentCaptor<HoldCommand.Create> commandCaptor = ArgumentCaptor.forClass(HoldCommand.Create.class);
        verify(processor).create(contextCaptor.capture(), commandCaptor.capture());

        assertEquals(requestId.toString(), contextCaptor.getValue().eventId());
        assertEquals("market-service", contextCaptor.getValue().producer());
        assertEquals("student-1", commandCaptor.getValue().studentId());
        assertEquals("course-1", commandCaptor.getValue().courseId());
        assertEquals(orderId.toString(), commandCaptor.getValue().orderId());
        assertEquals(HoldOrderType.DIRECT_PURCHASE, commandCaptor.getValue().orderType());
        assertEquals(BigDecimal.valueOf(50), commandCaptor.getValue().amount());
        assertEquals("offer-1", commandCaptor.getValue().reference().offerId());
        assertEquals(2, commandCaptor.getValue().reference().creditsQuantity());
    }

    // Review of #499: http on with the commands off used to fail with a missing bean.
    @Test
    void withoutTheHoldCommandsTheStartupStopsNamingBothFlags() {
        @SuppressWarnings("unchecked")
        ObjectProvider<HoldCommandSyncProcessor> none = mock(ObjectProvider.class);

        IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> new CoinHoldSyncServiceImpl(none));

        assertEquals("app.holds.http.enabled=true requires app.holds.commands.enabled=true", thrown.getMessage());
    }

    @Test
    void createHoldLeavesAmountAndOrderTypeRulesToTheProcessor() {
        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                UUID.randomUUID(), "student-1", UUID.randomUUID(), "UNKNOWN_TYPE", new BigDecimal("-10"), null, null);
        when(processor.create(any(), any())).thenReturn(new CoinHoldSyncResult<>(null, false));

        service.createHold("course-1", request, "market");

        ArgumentCaptor<HoldCommandContext> contextCaptor = ArgumentCaptor.forClass(HoldCommandContext.class);
        ArgumentCaptor<HoldCommand.Create> commandCaptor = ArgumentCaptor.forClass(HoldCommand.Create.class);
        verify(processor).create(contextCaptor.capture(), commandCaptor.capture());
        assertEquals(HoldCommandContext.Transport.HTTP, contextCaptor.getValue().transport());
        assertNull(commandCaptor.getValue().orderType());
        assertEquals(BigDecimal.valueOf(-10), commandCaptor.getValue().amount());
    }

    @Test
    void confirmHoldDelegatesToTheSyncProcessor() {
        UUID requestId = UUID.randomUUID();
        UUID holdId = UUID.randomUUID();
        CoinHoldConfirmRequest request = new CoinHoldConfirmRequest(requestId, null);

        CoinHoldConfirmResponse response = new CoinHoldConfirmResponse(
                holdId, UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE, HoldStatus.COMMITTED,
                BigDecimal.valueOf(50), "student-1", "course-1");
        when(processor.confirm(any(), any())).thenReturn(new CoinHoldSyncResult<>(response, false));

        CoinHoldSyncResult<CoinHoldConfirmResponse> result = service.confirmHold(holdId, request, "market-service");

        assertFalse(result.isReplay());
        assertEquals(holdId, result.body().holdId());

        ArgumentCaptor<HoldCommandContext> contextCaptor = ArgumentCaptor.forClass(HoldCommandContext.class);
        ArgumentCaptor<HoldCommand.Confirm> commandCaptor = ArgumentCaptor.forClass(HoldCommand.Confirm.class);
        verify(processor).confirm(contextCaptor.capture(), commandCaptor.capture());

        assertEquals(requestId.toString(), contextCaptor.getValue().eventId());
        assertEquals("market-service", contextCaptor.getValue().producer());
        assertEquals(holdId, commandCaptor.getValue().holdId());
        assertNull(commandCaptor.getValue().settlement());
    }

    @Test
    void confirmHoldRejectsUnknownSettlementAsMalformedCommand() {
        UUID holdId = UUID.randomUUID();
        CoinHoldConfirmRequest request = new CoinHoldConfirmRequest(UUID.randomUUID(), "INVALID_SETTLEMENT");

        HoldSyncRejectionException ex = assertThrows(HoldSyncRejectionException.class,
                () -> service.confirmHold(holdId, request, "market-service"));
        assertEquals(ApiErrorCode.MALFORMED_COMMAND, ex.getErrorCode());
    }
}
