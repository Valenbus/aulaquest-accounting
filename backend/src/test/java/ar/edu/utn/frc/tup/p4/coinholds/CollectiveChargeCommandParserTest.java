package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.MalformedCollectiveChargeException;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.CollectiveChargeCommandParser;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Format of COLLECTIVE_PURCHASE_CONFIRM_REQUESTED. Everything here is answered
 * HOLD_REJECTED/MALFORMED_COMMAND, never retried and never sent to the DLT: Market has to learn
 * instead of waiting. Whether the holds exist and add up is not format and lives in the processor.
 */
class CollectiveChargeCommandParserTest {

    private static final String ORDER = "11111111-1111-1111-1111-111111111111";
    private static final String COHORT = "22222222-2222-2222-2222-222222222222";
    private static final String HOLD_A = "aaaaaaaa-1111-1111-1111-111111111111";
    private static final String HOLD_B = "bbbbbbbb-2222-2222-2222-222222222222";

    private final CollectiveChargeCommandParser parser =
            new CollectiveChargeCommandParser(new MappersConfig().objectMapper());

    @Test
    @DisplayName("Lee el comando completo, en snake_case")
    void readsTheWholeCommandInSnakeCase() {
        CollectiveChargeCommand command = parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s","%s"],
                 "expected_total_amount":25.00,"settlement":"GOAL_REACHED"}"""));

        assertEquals(ORDER, command.orderId());
        assertEquals(COHORT, command.courseCohortId());
        assertEquals(2, command.size());
        assertEquals(CollectiveSettlement.GOAL_REACHED, command.settlement());
        assertEquals(0, command.expectedTotalAmount().compareTo(new BigDecimal("25.00")));
    }

    @Test
    @DisplayName("Una perdida se lee como GOAL_FORFEITED")
    void aForfeitedGoalIsRead() {
        CollectiveChargeCommand command = parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":10.00,"settlement":"GOAL_FORFEITED"}""", HOLD_A));

        assertEquals(CollectiveSettlement.GOAL_FORFEITED, command.settlement());
    }

    @Test
    @DisplayName("Un hold repetido se rechaza: dentro del mismo lote se cobraria dos veces")
    void aRepeatedHoldIsRejectedBecauseItWouldBeChargedTwice() {
        MalformedCollectiveChargeException malformed = assertThrows(MalformedCollectiveChargeException.class,
                () -> parser.parse(payload("""
                        {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s","%s"],
                         "expected_total_amount":20.00,"settlement":"GOAL_REACHED"}""", HOLD_A, HOLD_A)));

        assertTrue(malformed.getMessage().contains("repeats"), malformed.getMessage());
    }

    @Test
    @DisplayName("Sin settlement se rechaza: no hay valor por defecto")
    void withoutSettlementItIsRejectedBecauseThereIsNoDefault() {
        // Asumir GOAL_REACHED le cobraria a un alumno monedas que habia que devolverle.
        MalformedCollectiveChargeException malformed = assertThrows(MalformedCollectiveChargeException.class,
                () -> parser.parse(payload("""
                        {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                         "expected_total_amount":10.00}""", HOLD_A)));

        assertTrue(malformed.getMessage().contains("settlement"), malformed.getMessage());
    }

    @Test
    @DisplayName("Un settlement desconocido se rechaza, no se adivina")
    void anUnknownSettlementIsRejectedAndNotGuessed() {
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":10.00,"settlement":"GOAL_PARTIAL"}""", HOLD_A)));
    }

    @Test
    @DisplayName("La lista vacia se rechaza")
    void anEmptyListIsRejected() {
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":[],
                 "expected_total_amount":10.00,"settlement":"GOAL_REACHED"}""".formatted(ORDER, COHORT)));
    }

    @Test
    @DisplayName("Un hold que no es UUID se rechaza")
    void aHoldThatIsNotAUuidIsRejected() {
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["not-a-uuid"],
                 "expected_total_amount":10.00,"settlement":"GOAL_REACHED"}""")));
    }

    @Test
    @DisplayName("Un total ausente, cero o negativo se rechaza")
    void aMissingZeroOrNegativeTotalIsRejected() {
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "settlement":"GOAL_REACHED"}""", HOLD_A)));
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":0,"settlement":"GOAL_REACHED"}""", HOLD_A)));
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":-5.00,"settlement":"GOAL_REACHED"}""", HOLD_A)));
    }

    @Test
    @DisplayName("Sin order_id o sin course_id se rechaza")
    void withoutTheOrderOrTheCohortItIsRejected() {
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse("""
                {"course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":10.00,"settlement":"GOAL_REACHED"}""".formatted(COHORT, HOLD_A)));
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse("""
                {"order_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":10.00,"settlement":"GOAL_REACHED"}""".formatted(ORDER, HOLD_A)));
    }

    @Test
    @DisplayName("Un id mas largo que la columna se rechaza")
    void anIdLongerThanTheColumnIsRejected() {
        // order_id viaja a una columna CHAR(36).
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":10.00,"settlement":"GOAL_REACHED"}"""
                .formatted(ORDER + "-de-mas", COHORT, HOLD_A)));
    }

    @Test
    @DisplayName("Un payload ilegible se rechaza como formato, no explota")
    void anUnreadablePayloadIsRejectedAsFormat() {
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse("{no es json"));
        assertThrows(MalformedCollectiveChargeException.class, () -> parser.parse(null));
    }

    @Test
    @DisplayName("Un campo de mas de Mercado no rompe la lectura")
    void anExtraFieldFromMarketDoesNotBreakTheRead() {
        CollectiveChargeCommand command = parser.parse(payload("""
                {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s"],
                 "expected_total_amount":10.00,"settlement":"GOAL_REACHED","goal_title":"Un escudo"}""",
                HOLD_A));

        assertEquals(1, command.size());
    }

    @Test
    @DisplayName("Un order_id que no es UUID se rechaza como formato, no como lote que no cuadra")
    void anOrderIdThatIsNotAUuidIsRejectedAsFormat() {
        // El AsyncAPI lo declara format: uuid, y el parser hermano de holds tambien lo valida.
        // Sin esto terminaba en HOLD_SET_MISMATCH, que le dice a Mercado que recalcule un lote
        // cuyo problema es el formato del pedido.
        MalformedCollectiveChargeException malformed = assertThrows(MalformedCollectiveChargeException.class,
                () -> parser.parse("""
                        {"order_id":"no-es-uuid","course_id":"%s","expected_hold_ids":["%s"],
                         "expected_total_amount":10.00,"settlement":"GOAL_REACHED"}"""
                        .formatted(COHORT, HOLD_A)));

        assertTrue(malformed.getMessage().contains("order_id"), malformed.getMessage());
    }

    @Test
    @DisplayName("Un hold repetido con otra capitalizacion tambien se rechaza")
    void aRepeatedHoldInAnotherCapitalisationIsAlsoRejected() {
        // Es el mismo UUID: comparado como texto pasaba y se habria cobrado dos veces.
        MalformedCollectiveChargeException malformed = assertThrows(MalformedCollectiveChargeException.class,
                () -> parser.parse(payload("""
                        {"order_id":"%s","course_id":"%s","expected_hold_ids":["%s","%s"],
                         "expected_total_amount":20.00,"settlement":"GOAL_REACHED"}""",
                        HOLD_A, HOLD_A.toUpperCase(java.util.Locale.ROOT))));

        assertTrue(malformed.getMessage().contains("repeats"), malformed.getMessage());
    }

    private static String payload(String template) {
        return template.formatted(ORDER, COHORT, HOLD_A, HOLD_B);
    }

    private static String payload(String template, String... holds) {
        Object[] args = new Object[holds.length + 2];
        args[0] = ORDER;
        args[1] = COHORT;
        System.arraycopy(holds, 0, args, 2, holds.length);
        return template.formatted(args);
    }
}
