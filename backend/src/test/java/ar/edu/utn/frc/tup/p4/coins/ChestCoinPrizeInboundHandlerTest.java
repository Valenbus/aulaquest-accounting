package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrize;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrizeRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.coins.ChestCoinPrizeInboundHandler;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService.Outcome;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Reading of Market's CHEST_REWARD_CREDIT (#419): a broken payload goes to the DLT as malformed,
 * a refused prize goes to the DLT with its reason as the rejection code, and the rest reaches the
 * service as Market sent it.
 */
class ChestCoinPrizeInboundHandlerTest {

    private static final String ORDER = "c73e1c66-419b-4b21-b0db-6e65b7f1165d";
    private static final String MARKET = "market-service";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final ChestCoinPrizeService service = mock(ChestCoinPrizeService.class);
    private final ChestCoinPrizeInboundHandler handler = new ChestCoinPrizeInboundHandler(service, mapper);

    @Test
    @DisplayName("atiende solo CHEST_REWARD_CREDIT en market.events")
    void handlesOnlyItsEvent() {
        assertEquals("market.events", handler.topic());
        assertEquals(Set.of("CHEST_REWARD_CREDIT"), handler.eventTypes());
    }

    @Test
    @DisplayName("un premio bien formado llega al servicio con los campos en snake_case y el monto entero")
    void aWellFormedPrizeReachesTheService() throws Exception {
        applies();
        InboundEvent event = event(payload("150"));

        handler.handle(event);

        ArgumentCaptor<ChestCoinPrize> prize = ArgumentCaptor.forClass(ChestCoinPrize.class);
        ArgumentCaptor<BigDecimal> amount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(service).credit(eq(event.eventId()), eq("CHEST_REWARD_CREDIT"), eq(MARKET), prize.capture(),
                amount.capture());
        assertEquals("s-1", prize.getValue().studentId());
        assertEquals("c-1", prize.getValue().courseCohortId());
        assertEquals(ORDER, prize.getValue().orderId());
        assertEquals(new BigDecimal("150"), amount.getValue());
    }

    @Test
    @DisplayName("un campo que Mercado agregue se ignora y un monto entero escrito con decimales cero se acepta")
    void anUnknownFieldIsIgnoredAndAZeroFractionIsWhole() throws Exception {
        applies();

        handler.handle(event("{\"student_id\":\"s-1\",\"course_id\":\"c-1\",\"order_id\":\"" + ORDER
                + "\",\"amount\":150.00,\"chest_id\":42}"));

        verify(service).credit(any(), any(), any(), any(), eq(new BigDecimal("150")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-5", "1.5", "1000000", "\"150\"", "null"})
    @DisplayName("un monto que no es un entero de 1 a 999.999 va al DLT como mal formado")
    void anAmountOutOfTheContractIsMalformed(String amount) throws Exception {
        InboundEvent event = event(payload(amount));

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event));
        verify(service, never()).credit(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "[]",
        "{\"course_id\":\"c-1\",\"order_id\":\"o-1\",\"amount\":10}",
        "{\"student_id\":7,\"course_id\":\"c-1\",\"order_id\":\"o-1\",\"amount\":10}",
        "{\"student_id\":\"s-1\",\"course_id\":\" \",\"order_id\":\"o-1\",\"amount\":10}",
        "{\"student_id\":\"s-1\",\"course_id\":\"c-1\",\"order_id\":\"0123456789012345678901234567890123456\","
                + "\"amount\":10}",
        "{\"student_id\":\"s-1\",\"course_id\":\"c-1\",\"order_id\":\"o-1\"}"
    })
    @DisplayName("una identidad rota, o un payload que no es objeto, va al DLT como mal formado")
    void aBrokenIdentityIsMalformed(String payload) throws Exception {
        InboundEvent event = event(payload);

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event));
        verify(service, never()).credit(any(), any(), any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(ChestCoinPrizeRejectionReason.class)
    @DisplayName("un premio rechazado va al DLT con su motivo como código de rechazo")
    void aRefusedPrizeGoesToTheDltWithItsReason(ChestCoinPrizeRejectionReason reason) throws Exception {
        when(service.credit(any(), any(), any(), any(), any())).thenReturn(Result.rejected(reason));
        InboundEvent event = event(payload("150"));

        RejectedInboundEventException rejected =
                assertThrows(RejectedInboundEventException.class, () -> handler.handle(event));

        assertEquals(reason.name(), rejected.getRejection());
        assertTrue(rejected.getMessage().contains(ORDER), "the message names the order of the chest");
    }

    @ParameterizedTest
    @EnumSource(value = Outcome.class, names = "REJECTED", mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("un premio acreditado, ya acreditado o repetido se confirma sin excepción")
    void anythingButARejectionIsConfirmed(Outcome outcome) throws Exception {
        when(service.credit(any(), any(), any(), any(), any())).thenReturn(Result.of(outcome));
        InboundEvent event = event(payload("150"));

        assertDoesNotThrow(() -> handler.handle(event));
    }

    private void applies() {
        when(service.credit(any(), any(), any(), any(), any())).thenReturn(Result.of(Outcome.APPLIED));
    }

    private static String payload(String amount) {
        return "{\"student_id\":\"s-1\",\"course_id\":\"c-1\",\"order_id\":\"" + ORDER + "\",\"amount\":" + amount
                + "}";
    }

    private InboundEvent event(String payload) throws Exception {
        return new InboundEvent("market.events", "c-1", UUID.randomUUID().toString(), "CHEST_REWARD_CREDIT",
                MARKET, "2026-11-08T10:00:00Z", mapper.readTree(payload));
    }
}
