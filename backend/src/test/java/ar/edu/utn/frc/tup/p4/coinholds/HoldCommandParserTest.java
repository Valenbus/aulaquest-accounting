package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.shared.Uuids;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionTarget;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.MalformedHoldCommandException;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldCommandParser;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.core.JsonProcessingException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lectura de los comandos de hold que manda Mercado por accounting.events,
 * con el mapper real del servicio (snake_case de contratos-kafka v8). Cada
 * rechazo tiene que nombrar a quien responderle: el hold, la orden o, si no se
 * sabe ninguno, el evento. Con ese destino se arma el HOLD_REJECTED.
 */
class HoldCommandParserTest {

    private static final String EVENT_ID = "11111111-1111-4111-8111-111111111111";
    private static final String ORDER_ID = "22222222-2222-4222-8222-222222222222";
    private static final String HOLD_ID = "33333333-3333-4333-8333-333333333333";
    private static final String STUDENT = "stu-8821";
    private static final String COURSE = "crs-14";

    private final HoldCommandParser parser = new HoldCommandParser(new MappersConfig().objectMapper());

    private static HoldCommandContext context(CoinHoldCommandType type) {
        return new HoldCommandContext(EVENT_ID, type, InventoryItemFixtures.MARKET_PRODUCER);
    }

    private HoldCommand parse(CoinHoldCommandType type, String payload) {
        return parser.parse(context(type), payload);
    }

    private MalformedHoldCommandException rejected(CoinHoldCommandType type, String payload) {
        return assertThrows(MalformedHoldCommandException.class, () -> parse(type, payload));
    }

    private static String createPayload(String studentId, String courseId, String orderId, String orderType,
                                        String amount) {
        return "{\"student_id\": " + quoted(studentId) + ", \"course_id\": " + quoted(courseId)
                + ", \"order_id\": " + quoted(orderId) + ", \"order_type\": " + quoted(orderType)
                + ", \"amount\": " + amount + ", \"ttl_seconds\": 300}";
    }

    private static String quoted(String value) {
        return value == null ? "null" : "\"" + value + "\"";
    }

    @Test
    @DisplayName("HOLD_CREATE_REQUESTED valido se lee con todos sus campos")
    void readsAValidCreate() {
        HoldCommand command = parse(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                createPayload(STUDENT, COURSE, ORDER_ID, "AUCTION_BID", "1500.50"));

        HoldCommand.Create create = assertInstanceOf(HoldCommand.Create.class, command);
        assertEquals(STUDENT, create.studentId());
        assertEquals(COURSE, create.courseId());
        assertEquals(ORDER_ID, create.orderId());
        assertEquals(HoldOrderType.AUCTION_BID, create.orderType());
        assertEquals(new BigDecimal("1500.50"), create.amount());
        assertEquals(300L, create.ttlSeconds());
        assertEquals(CoinHoldCommandType.HOLD_CREATE_REQUESTED, create.type());
        assertEquals(HoldPurchaseReference.NONE, create.reference());
    }

    @Test
    @DisplayName("offer_id y credits_quantity opcionales se leen como datos opacos de la compra (#434)")
    void readsThePurchaseReference() {
        String payload = createPayload(STUDENT, COURSE, ORDER_ID, "DIRECT_PURCHASE", "40")
                .replace("}", ", \"offer_id\": \"1234\", \"credits_quantity\": 50}");

        HoldCommand.Create create = assertInstanceOf(HoldCommand.Create.class,
                parse(CoinHoldCommandType.HOLD_CREATE_REQUESTED, payload));
        assertEquals(new HoldPurchaseReference("1234", 50), create.reference());
    }

    @Test
    @DisplayName("credits_quantity null explicito es lo mismo que ausente")
    void nullCreditsQuantityIsAbsent() {
        String payload = createPayload(STUDENT, COURSE, ORDER_ID, "DIRECT_PURCHASE", "40")
                .replace("}", ", \"offer_id\": \"1234\", \"credits_quantity\": null}");

        HoldCommand.Create create = assertInstanceOf(HoldCommand.Create.class,
                parse(CoinHoldCommandType.HOLD_CREATE_REQUESTED, payload));
        assertEquals(new HoldPurchaseReference("1234", null), create.reference());
    }

    @Test
    @DisplayName("Uno solo de los dos datos de la compra tambien vale")
    void readsAnOfferWithoutCredits() {
        String payload = createPayload(STUDENT, COURSE, ORDER_ID, "DIRECT_PURCHASE", "40")
                .replace("}", ", \"offer_id\": \"1234\"}");

        HoldCommand.Create create = assertInstanceOf(HoldCommand.Create.class,
                parse(CoinHoldCommandType.HOLD_CREATE_REQUESTED, payload));
        assertEquals(new HoldPurchaseReference("1234", null), create.reference());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"offer_id\": \"  \"", "\"credits_quantity\": 0", "\"credits_quantity\": -3",
        "\"credits_quantity\": 1.5", "\"credits_quantity\": 50.0", "\"credits_quantity\": \"50\"",
        "\"credits_quantity\": 3000000000", "\"credits_quantity\": true", "\"credits_quantity\": {}"})
    @DisplayName("Un offer_id vacio o un credits_quantity que no es un entero positivo se rechazan, sin truncar")
    void invalidPurchaseReferenceIsRejected(String field) {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                createPayload(STUDENT, COURSE, ORDER_ID, "DIRECT_PURCHASE", "40").replace("}", ", " + field + "}"));

        assertEquals(ORDER_ID, failure.getTarget().aggregateId());
    }

    @Test
    @DisplayName("Un offer_id de mas de 64 caracteres no entra en coin_holds y se rechaza")
    void oversizedOfferIdIsRejected() {
        String payload = createPayload(STUDENT, COURSE, ORDER_ID, "DIRECT_PURCHASE", "40")
                .replace("}", ", \"offer_id\": \"" + "9".repeat(65) + "\"}");

        assertEquals("Blank or oversized offer_id",
                rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED, payload).getMessage());
    }

    @Test
    @DisplayName("Un campo que Mercado agregue y Accounting no conoce no rompe la lectura")
    void unknownFieldsAreIgnored() {
        String payload = createPayload(STUDENT, COURSE, ORDER_ID, "DIRECT_PURCHASE", "10")
                .replace("}", ", \"auction_round\": 3}");

        assertInstanceOf(HoldCommand.Create.class, parse(CoinHoldCommandType.HOLD_CREATE_REQUESTED, payload));
    }

    @Test
    @DisplayName("Un order_id que no es UUID se rechaza contra el evento, pero en la clave del alumno")
    void orderIdWithoutUuidFormatAnswersToTheEvent() {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                createPayload(STUDENT, COURSE, "ord-1123", "AUCTION_BID", "10"));

        HoldRejectionTarget target = failure.getTarget();
        assertEquals("order_id without UUID format", failure.getMessage());
        assertNull(target.holdId());
        assertEquals(EVENT_ID, target.aggregateId());
        assertEquals(STUDENT + ":" + COURSE, target.partitionKey(), "the rejection stays ordered with the student");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "1234567890123456789012345678901234567"})
    @DisplayName("Un student_id vacio o de mas de 36 caracteres se rechaza contra la orden, en la clave del evento")
    void invalidStudentIdAnswersToTheOrder(String studentId) {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                createPayload(studentId, COURSE, ORDER_ID, "AUCTION_BID", "10"));

        assertEquals("Missing or oversized student_id or course_id", failure.getMessage());
        assertEquals(ORDER_ID, failure.getTarget().aggregateId());
        assertEquals(EVENT_ID, failure.getTarget().partitionKey(),
                "without a valid student there is no student key to order by");
    }

    @Test
    @DisplayName("Un student_id de exactamente 36 caracteres se acepta")
    void studentIdAsLongAsTheColumnIsAccepted() {
        String studentId = "1".repeat(36);
        HoldCommand.Create create = assertInstanceOf(HoldCommand.Create.class,
                parse(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                        createPayload(studentId, COURSE, ORDER_ID, "AUCTION_BID", "10")));

        assertEquals(studentId, create.studentId());
    }

    @Test
    @DisplayName("Sin course_id tambien se rechaza contra la orden")
    void missingCourseIdAnswersToTheOrder() {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                createPayload(STUDENT, null, ORDER_ID, "AUCTION_BID", "10"));

        assertEquals("Missing or oversized student_id or course_id", failure.getMessage());
        assertEquals(ORDER_ID, failure.getTarget().aggregateId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"auction_bid", "RAFFLE", ""})
    @DisplayName("Un order_type desconocido o en minusculas se rechaza: el contrato distingue mayusculas")
    void unknownOrderTypeIsRejected(String orderType) {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                createPayload(STUDENT, COURSE, ORDER_ID, orderType, "10"));

        assertEquals("Unknown order_type", failure.getMessage());
        assertEquals(ORDER_ID, failure.getTarget().aggregateId());
        assertEquals(STUDENT + ":" + COURSE, failure.getTarget().partitionKey());
    }

    @Test
    @DisplayName("Un HOLD_CREATE_REQUESTED sin amount se rechaza contra la orden")
    void missingAmountIsRejected() {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED,
                createPayload(STUDENT, COURSE, ORDER_ID, "DIRECT_PURCHASE", "null"));

        assertEquals("Missing amount", failure.getMessage());
        assertEquals(ORDER_ID, failure.getTarget().aggregateId());
    }

    @Test
    @DisplayName("HOLD_INCREASE_REQUESTED valido trae el hold y el nuevo total")
    void readsAValidIncrease() {
        HoldCommand command = parse(CoinHoldCommandType.HOLD_INCREASE_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\", \"new_total_amount\": 2000.00}");

        HoldCommand.Increase increase = assertInstanceOf(HoldCommand.Increase.class, command);
        assertEquals(UUID.fromString(HOLD_ID), increase.holdId());
        assertEquals(new BigDecimal("2000.00"), increase.newTotalAmount());
    }

    @Test
    @DisplayName("Un HOLD_INCREASE_REQUESTED sin new_total_amount se rechaza contra el hold")
    void increaseWithoutNewTotalAnswersToTheHold() {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_INCREASE_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\"}");

        assertEquals("Missing new_total_amount", failure.getMessage());
        assertEquals(HOLD_ID, failure.getTarget().holdId());
        assertEquals(HOLD_ID, failure.getTarget().aggregateId());
        assertNull(failure.getTarget().partitionKey(), "the reply reuses the key of the hold");
    }

    @ParameterizedTest
    @EnumSource(value = CoinHoldCommandType.class, names = {"HOLD_INCREASE_REQUESTED", "HOLD_CONFIRM_REQUESTED",
            "HOLD_RELEASE_REQUESTED"})
    @DisplayName("Un hold_id que no es UUID se rechaza contra el evento, en cualquier comando sobre un hold")
    void holdIdWithoutUuidFormatAnswersToTheEvent(CoinHoldCommandType type) {
        MalformedHoldCommandException failure = rejected(type,
                "{\"hold_id\": \"h-9f21\", \"new_total_amount\": 10, \"release_reason\": \"AUCTION_LOST\"}");

        assertEquals("hold_id without UUID format", failure.getMessage());
        assertEquals(HoldRejectionTarget.ofEvent(EVENT_ID), failure.getTarget());
    }

    @Test
    @DisplayName("HOLD_CONFIRM_REQUESTED valido trae solo el hold")
    void readsAValidConfirm() {
        HoldCommand command = parse(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED, "{\"hold_id\": \"" + HOLD_ID + "\"}");

        assertEquals(new HoldCommand.Confirm(UUID.fromString(HOLD_ID)), command);
        assertNull(((HoldCommand.Confirm) command).settlement(), "sin settlement, el debito sale del tipo de orden");
    }

    @Test
    @DisplayName("Un settlement null explicito es lo mismo que ausente")
    void nullSettlementIsAbsent() {
        HoldCommand command = parse(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\", \"settlement\": null}");

        assertEquals(new HoldCommand.Confirm(UUID.fromString(HOLD_ID), null), command);
    }

    @ParameterizedTest
    @EnumSource(AuctionSettlement.class)
    @DisplayName("HOLD_CONFIRM_REQUESTED lee settlement AUCTION_WON y AUCTION_LOST (#453)")
    void readsTheAuctionSettlement(AuctionSettlement settlement) {
        HoldCommand command = parse(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\", \"settlement\": \"" + settlement.name() + "\"}");

        assertEquals(new HoldCommand.Confirm(UUID.fromString(HOLD_ID), settlement), command);
    }

    @ParameterizedTest
    @ValueSource(strings = {"auction_lost", "LOST", "", "GOAL_REACHED"})
    @DisplayName("Un settlement que no es exacto se rechaza contra el hold, nunca se ignora")
    void unknownSettlementIsRejected(String settlement) {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\", \"settlement\": \"" + settlement + "\"}");

        assertEquals("Unknown settlement: " + settlement, failure.getMessage());
        assertEquals(HOLD_ID, failure.getTarget().holdId());
        assertEquals(HOLD_ID, failure.getTarget().aggregateId());
    }

    @ParameterizedTest
    @EnumSource(value = HoldReleaseReason.class,
            names = {"TTL_EXPIRED", "ACCOUNT_DEACTIVATED", "PURCHASE_REJECTED"},
            mode = EnumSource.Mode.EXCLUDE)
    @DisplayName("Mercado puede liberar por subasta perdida, cancelada o retirada, compra no completada "
            + "y los tres motivos de la meta colectiva")
    void marketReleaseReasonsAreAccepted(HoldReleaseReason reason) {
        HoldCommand command = parse(CoinHoldCommandType.HOLD_RELEASE_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\", \"release_reason\": \"" + reason.name() + "\"}");

        assertEquals(new HoldCommand.Release(UUID.fromString(HOLD_ID), reason), command);
    }

    @ParameterizedTest
    @EnumSource(value = HoldReleaseReason.class,
            names = {"TTL_EXPIRED", "ACCOUNT_DEACTIVATED", "PURCHASE_REJECTED"})
    @DisplayName("TTL_EXPIRED, ACCOUNT_DEACTIVATED y PURCHASE_REJECTED los decide Accounting: si los manda Mercado, se rechazan")
    void accountingOnlyReleaseReasonsAreRejected(HoldReleaseReason reason) {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_RELEASE_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\", \"release_reason\": \"" + reason.name() + "\"}");

        assertEquals("release_reason not accepted from Market: " + reason.name(), failure.getMessage());
        assertEquals(HOLD_ID, failure.getTarget().holdId());
    }

    @Test
    @DisplayName("Un release sin release_reason tambien se rechaza")
    void releaseWithoutReasonIsRejected() {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_RELEASE_REQUESTED,
                "{\"hold_id\": \"" + HOLD_ID + "\"}");

        assertEquals("release_reason not accepted from Market: null", failure.getMessage());
    }

    @Test
    @DisplayName("Un payload que no es JSON se rechaza contra el evento, con la causa de lectura")
    void unreadablePayloadAnswersToTheEvent() {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED,
                "{\"hold_id\": ");

        assertEquals("Unreadable payload", failure.getMessage());
        assertEquals(HoldRejectionTarget.ofEvent(EVENT_ID), failure.getTarget());
        assertInstanceOf(JsonProcessingException.class, failure.getCause());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"null"})
    @DisplayName("Sin payload, o con un payload JSON null, se rechaza contra el evento")
    void missingPayloadAnswersToTheEvent(String payload) {
        MalformedHoldCommandException failure = rejected(CoinHoldCommandType.HOLD_CREATE_REQUESTED, payload);

        assertEquals("Missing payload", failure.getMessage());
        assertEquals(HoldRejectionTarget.ofEvent(EVENT_ID), failure.getTarget());
    }

    @Test
    @DisplayName("isUuid acepta mayusculas y minusculas y rechaza el resto")
    void isUuidChecksTheCanonicalFormat() {
        assertTrue(Uuids.isUuid(HOLD_ID));
        assertTrue(Uuids.isUuid(HOLD_ID.toUpperCase()));
        assertFalse(Uuids.isUuid(null));
        assertFalse(Uuids.isUuid(""));
        assertFalse(Uuids.isUuid("h-9f21"));
        assertFalse(Uuids.isUuid(HOLD_ID.replace("-", "")));
        assertFalse(Uuids.isUuid(" " + HOLD_ID));
    }

    // ---- HOLD_EXPIRY_EXTEND_REQUESTED (HU102) ----

    private HoldExpiryExtendCommand parseExtension(String payload) {
        return parser.parseExpiryExtension(context(CoinHoldCommandType.HOLD_EXPIRY_EXTEND_REQUESTED), payload);
    }

    private MalformedHoldCommandException rejectedExtension(String payload) {
        return assertThrows(MalformedHoldCommandException.class, () -> parseExtension(payload));
    }

    private static String extensionPayload(String orderId, String courseId, String newExpiresAt) {
        return "{\"order_id\": " + quoted(orderId) + ", \"course_id\": " + quoted(courseId)
                + ", \"new_expires_at\": " + quoted(newExpiresAt) + "}";
    }

    @Test
    @DisplayName("Lee una extension de vencimiento valida, en snake_case")
    void readsAValidExpiryExtension() {
        HoldExpiryExtendCommand command = parseExtension(
                extensionPayload(ORDER_ID, COURSE, "2026-10-20T15:30:00Z"));

        assertEquals(new HoldExpiryExtendCommand(COURSE, ORDER_ID, Instant.parse("2026-10-20T15:30:00Z")),
                command);
    }

    @Test
    @DisplayName("Una extension con order_id que no es UUID se rechaza contra el evento")
    void expiryExtensionWithoutUuidOrderAnswersToTheEvent() {
        MalformedHoldCommandException failure = rejectedExtension(
                extensionPayload("ord-1", COURSE, "2026-10-20T15:30:00Z"));

        assertEquals(HoldRejectionTarget.ofEvent(EVENT_ID), failure.getTarget());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "0123456789012345678901234567890123456"})
    @DisplayName("Una extension sin course_id valido se rechaza contra la orden; sin curso, la key es solo la orden")
    void expiryExtensionWithoutValidCourseAnswersToTheOrder(String courseId) {
        MalformedHoldCommandException failure = rejectedExtension(
                extensionPayload(ORDER_ID, courseId, "2026-10-20T15:30:00Z"));

        assertEquals(new HoldRejectionTarget(null, ORDER_ID, ORDER_ID), failure.getTarget());
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "2026-10-20", "2026-10-20 15:30:00", "tomorrow"})
    @DisplayName("Una extension sin fecha, o con una fecha que no es ISO-8601, se rechaza contra la orden, con key curso:orden")
    void expiryExtensionWithoutReadableDateAnswersToTheOrder(String newExpiresAt) {
        MalformedHoldCommandException failure = rejectedExtension(extensionPayload(ORDER_ID, COURSE, newExpiresAt));

        assertEquals(new HoldRejectionTarget(null, ORDER_ID, COURSE + ":" + ORDER_ID), failure.getTarget());
    }

    @Test
    @DisplayName("Una fecha pasada no es un error de formato: la rechaza el servicio con INVALID_TTL")
    void aPastDateIsWellFormed() {
        assertEquals(Instant.parse("2020-01-01T00:00:00Z"),
                parseExtension(extensionPayload(ORDER_ID, COURSE, "2020-01-01T00:00:00Z")).newExpiresAt());
    }

    @Test
    @DisplayName("parse no lee la extension: tiene su propio metodo, porque no es un comando sobre un hold")
    void parseRefusesTheExpiryExtension() {
        assertThrows(IllegalArgumentException.class, () -> parse(CoinHoldCommandType.HOLD_EXPIRY_EXTEND_REQUESTED,
                extensionPayload(ORDER_ID, COURSE, "2026-10-20T15:30:00Z")));
    }
}
