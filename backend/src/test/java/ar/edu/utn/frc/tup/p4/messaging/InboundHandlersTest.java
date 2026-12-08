package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldCommandsInboundHandler;
import ar.edu.utn.frc.tup.p4.listeners.coins.CoinReversalInboundHandler;
import ar.edu.utn.frc.tup.p4.listeners.inventory.ItemConfirmedInboundHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import ar.edu.utn.frc.tup.p4.listeners.inventory.ItemEquipInboundHandler;
import ar.edu.utn.frc.tup.p4.listeners.lives.LifePurchaseConfirmedInboundHandler;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import ar.edu.utn.frc.tup.p4.services.lives.LifePurchaseConfirmedHandler;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/**
 * Los adaptadores que conectan cada dominio con el despacho comun: que topico
 * y tipos reclaman, y como leen el payload. La logica de negocio no es de aca.
 */
class InboundHandlersTest {

    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String ITEM_ID = "3fa85f64-5717-4562-b3fc-2c963f66afa6";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final ItemCreditFailureReporter reporter = mock(ItemCreditFailureReporter.class);

    private InboundEvent event(String topic, String eventType, String payloadJson) throws Exception {
        return new InboundEvent(topic, "stu-1:crs-1", EVENT_ID, eventType, "tema-09-market-service",
                "2026-09-27T20:00:00Z", mapper.readTree(payloadJson));
    }

    @Test
    @DisplayName("Holds: los cinco comandos de Mercado, por accounting.events, llegan a HoldEventListener")
    void holdCommandsReachTheHoldListener() throws Exception {
        HoldEventListener listener = mock(HoldEventListener.class);
        HoldCommandsInboundHandler handler = new HoldCommandsInboundHandler(listener);

        handler.handle(event("accounting.events", "HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"h-1\"}"));

        ArgumentCaptor<EventEnvelope> sent = ArgumentCaptor.forClass(EventEnvelope.class);
        verify(listener).onCommand(sent.capture());
        assertEquals(EVENT_ID, sent.getValue().getEventId());
        assertEquals("HOLD_CONFIRM_REQUESTED", sent.getValue().getEventType());
        assertEquals("tema-09-market-service", sent.getValue().getProducer());
        assertEquals("h-1", mapper.readTree(sent.getValue().getPayload()).path("hold_id").asText());
        assertEquals("accounting.events", handler.topic());
        assertEquals(Set.of("HOLD_CREATE_REQUESTED", "HOLD_INCREASE_REQUESTED", "HOLD_CONFIRM_REQUESTED",
                "HOLD_RELEASE_REQUESTED", "HOLD_EXPIRY_EXTEND_REQUESTED"), handler.eventTypes());
    }

    @Test
    @DisplayName("Equipar y desequipar: el payload de Roadmap se lee y el tipo decide la operacion")
    void equipAndUnequipCommandsAreRead() throws Exception {
        ItemEquipRequestedHandler domain = mock(ItemEquipRequestedHandler.class);
        ItemEquipInboundHandler handler = new ItemEquipInboundHandler(domain, mapper);
        String payload = "{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\",\"item_instance_ids\":[\"" + ITEM_ID + "\"]}";

        handler.handle(event("accounting.events", "ITEM_EQUIP_REQUESTED", payload));
        handler.handle(event("accounting.events", "ITEM_UNEQUIP_REQUESTED", payload));

        ItemEquipRequested expected = new ItemEquipRequested("stu-1", "crs-1", List.of(UUID.fromString(ITEM_ID)));
        verify(domain).handle(EVENT_ID, "ITEM_EQUIP_REQUESTED", "tema-09-market-service", expected, true);
        verify(domain).handle(EVENT_ID, "ITEM_UNEQUIP_REQUESTED", "tema-09-market-service", expected, false);
    }

    @Test
    @DisplayName("Equipar con un itemInstanceId que no es UUID va al DLT")
    void unreadableEquipPayloadIsMalformed() throws Exception {
        ItemEquipRequestedHandler domain = mock(ItemEquipRequestedHandler.class);
        ItemEquipInboundHandler handler = new ItemEquipInboundHandler(domain, mapper);

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("accounting.events",
                "ITEM_EQUIP_REQUESTED", "{\"student_id\":\"s\",\"course_id\":\"c\",\"item_instance_ids\":[\"x\"]}")));
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any(), anyBoolean());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED de market.events se lee con los nombres del contrato de Mercado")
    void itemConfirmedIsRead() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        handler.handle(event("market.events", "ITEM_CONFIRMED", itemConfirmedJson("2", "\"PRACTICAL_ONLY\"")));

        verify(domain).handle(EVENT_ID, "ITEM_CONFIRMED", "tema-09-market-service", new ItemConfirmed("stu-1",
                "crs-1", "3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c", "42", "Escudo del Guardian", "SHIELD",
                "ABSORB_FAILURE", 2, "PRACTICAL_ONLY", null, null, null, null, null, BooleanNode.TRUE));
        assertEquals("market.events", handler.topic());
    }

    // Before 2026-10-21 Mercado sent the orderId of an ITEM_CONFIRMED as a JSON number and
    // Accounting read it as text. Mercado confirmed in tpi-market#209 that in the deployed
    // environments it is always the UUID of the order (order_ref), so anything else is a broken
    // message and goes to the DLT, like the same id of the holds.
    @Test
    @DisplayName("ITEM_CONFIRMED con un orderId que no es UUID va al DLT, sin acreditar")
    void itemConfirmedWithAnOrderIdThatIsNotAUuidIsMalformed() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        for (String orderId : List.of("2305", "\"1\"", "\"ord-7\"", "\"" + "x".repeat(36) + "\"",
                "\"1-1-1-1-1\"", "\"3f2b8c1e7a4d4e9b8c6a1d2e3f4a5b6c\"",
                "\"3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c0\"", "\"3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6g\"")) {
            assertThrows(MalformedInboundEventException.class, () -> handler.handle(
                    event("market.events", "ITEM_CONFIRMED", itemConfirmedJson("2", "null", orderId))), orderId);
        }
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED con orderId ausente, null, vacio o de mas de 36 caracteres va al DLT, sin acreditar")
    void itemConfirmedWithoutAUsableOrderIdIsMalformed() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        for (String orderId : List.of("null", "\"\"", "\" \"", "\"" + "x".repeat(37) + "\"")) {
            assertThrows(MalformedInboundEventException.class, () -> handler.handle(
                    event("market.events", "ITEM_CONFIRMED", itemConfirmedJson("2", "null", orderId))));
        }
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("market.events",
                "ITEM_CONFIRMED", itemConfirmedJson("2", "null", "\"1\"").replace("\"order_id\":\"1\",", ""))));
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED con un orderId UUID, en minusculas o mayusculas, se acredita")
    void itemConfirmedWithACanonicalUuidOrderIdIsRead() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        handler.handle(event("market.events", "ITEM_CONFIRMED",
                itemConfirmedJson("2", "null", "\"3F2B8C1E-7A4D-4E9B-8C6A-1D2E3F4A5B6C\"")));
        handler.handle(event("market.events", "ITEM_CONFIRMED",
                itemConfirmedJson("2", "null", "\"3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c\"")));

        ArgumentCaptor<ItemConfirmed> sent = ArgumentCaptor.forClass(ItemConfirmed.class);
        verify(domain, times(2)).handle(eq(EVENT_ID), eq("ITEM_CONFIRMED"), anyString(), sent.capture());
        assertEquals("3F2B8C1E-7A4D-4E9B-8C6A-1D2E3F4A5B6C", sent.getAllValues().get(0).orderId());
        assertEquals("3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c", sent.getAllValues().get(1).orderId());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED sin scope (o con scope null) se acredita sin restriccion")
    void itemConfirmedWithoutScopeIsRead() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        handler.handle(event("market.events", "ITEM_CONFIRMED", itemConfirmedJson("3", "null")));

        ArgumentCaptor<ItemConfirmed> sent = ArgumentCaptor.forClass(ItemConfirmed.class);
        verify(domain).handle(anyString(), anyString(), anyString(), sent.capture());
        assertEquals(3, sent.getValue().maxCharges());
        assertNull(sent.getValue().applicableChallengeScope());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED con campos que Accounting no conoce se acredita igual, sin ir al DLT")
    void itemConfirmedWithUnknownFieldsIsStillRead() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);
        String withExtras = itemConfirmedJson("2", "\"PRACTICAL_ONLY\"").replaceFirst("\\}$",
                ",\"attributes\":{\"multiplier\":2.00,\"boost_mode\":\"PER_EXAM\"},\"extra\":1}");

        handler.handle(event("market.events", "ITEM_CONFIRMED", withExtras));

        verify(domain).handle(EVENT_ID, "ITEM_CONFIRMED", "tema-09-market-service", new ItemConfirmed("stu-1",
                "crs-1", "3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c", "42", "Escudo del Guardian", "SHIELD",
                "ABSORB_FAILURE", 2, "PRACTICAL_ONLY", null, null, null, null, null, BooleanNode.TRUE));
    }

    @Test
    @DisplayName("ITEM_CONFIRMED sin maxCharges o con null va al DLT, sin acreditar")
    void itemConfirmedWithoutACeilingIsMalformed() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(
                event("market.events", "ITEM_CONFIRMED", itemConfirmedJson("null", "null"))));
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("market.events",
                "ITEM_CONFIRMED", itemConfirmedJson("2", "null").replace("\"max_charges\":2,", ""))));
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED con maxCharges en cero o negativo se entrega, para contestar INVALID_ITEM")
    void itemConfirmedWithAZeroOrNegativeCeilingIsHandedOver() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        for (String maxCharges : List.of("0", "-1")) {
            handler.handle(event("market.events", "ITEM_CONFIRMED", itemConfirmedJson(maxCharges, "null")));
        }

        verify(domain, times(2)).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED con un scope que no existe va al DLT, sin acreditar")
    void itemConfirmedWithAnUnknownScopeIsMalformed() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(
                event("market.events", "ITEM_CONFIRMED", itemConfirmedJson("2", "\"LIVES\""))));
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any());
    }

    /** ITEM_CONFIRMED as Mercado documents it, with a UUID order and an arbitrary offer id. */
    private static String itemConfirmedJson(String maxCharges, String scope) {
        return itemConfirmedJson(maxCharges, scope, "\"3f2b8c1e-7a4d-4e9b-8c6a-1d2e3f4a5b6c\"");
    }

    /** Same message with the orderId as a raw JSON value: "text", a number or null. */
    private static String itemConfirmedJson(String maxCharges, String scope, String orderId) {
        return "{\"student_id\":\"stu-1\",\"course_id\":\"crs-1\","
                + "\"order_id\":" + orderId + ",\"catalog_item_id\":\"42\","
                + "\"item_name\":\"Escudo del Guardian\",\"item_type\":\"SHIELD\",\"effect\":\"ABSORB_FAILURE\","
                + "\"max_charges\":" + maxCharges + ",\"applicable_challenge_scope\":" + scope
                + ",\"usable_in_exams\":true}";
    }

    @Test
    @DisplayName("LIFE_PURCHASE_CONFIRMED de market.events se lee con courseId y la cantidad exacta")
    void lifePurchaseConfirmedIsRead() throws Exception {
        LifePurchaseConfirmedHandler domain = mock(LifePurchaseConfirmedHandler.class);
        LifePurchaseConfirmedInboundHandler handler = new LifePurchaseConfirmedInboundHandler(domain, mapper);

        handler.handle(event("market.events", "LIFE_PURCHASE_CONFIRMED", "{\"student_id\":\"stu-1\","
                + "\"course_id\":\"crs-1\",\"order_id\":\"ord-1\",\"quantity\":2}"));

        verify(domain).handle(EVENT_ID, "LIFE_PURCHASE_CONFIRMED", "tema-09-market-service",
                new LifePurchaseConfirmed("stu-1", "crs-1", "ord-1", new BigDecimal("2")));
        assertEquals("market.events", handler.topic());
        assertEquals(Set.of("LIFE_PURCHASE_CONFIRMED"), handler.eventTypes());

        // 36 caracteres, el largo de las columnas CHAR(36), todavia es valido;
        // un campo que Mercado agregue despues se ignora.
        handler.handle(event("market.events", "LIFE_PURCHASE_CONFIRMED", "{\"student_id\":\"stu-1\","
                + "\"course_id\":\"crs-1\",\"order_id\":\"" + ITEM_ID + "\",\"quantity\":1,\"offer_id\":\"of-9\"}"));
        verify(domain).handle(EVENT_ID, "LIFE_PURCHASE_CONFIRMED", "tema-09-market-service",
                new LifePurchaseConfirmed("stu-1", "crs-1", ITEM_ID, BigDecimal.ONE));
    }

    @Test
    @DisplayName("LIFE_PURCHASE_CONFIRMED incompleto, con un id de mas de 36 o con cantidad invalida es mal formado")
    void lifePurchaseMalformedPayloadIsRejected() throws Exception {
        LifePurchaseConfirmedHandler domain = mock(LifePurchaseConfirmedHandler.class);
        LifePurchaseConfirmedInboundHandler handler = new LifePurchaseConfirmedInboundHandler(domain, mapper);
        String base = "\"student_id\":\"stu-1\",\"course_id\":\"crs-1\"";
        String tooLong = "x".repeat(37);

        for (String payload : List.of(
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":\"muchas\"}",
                "{" + base + ",\"quantity\":1}",
                "{" + base + ",\"order_id\":\" \",\"quantity\":1}",
                "{\"course_id\":\"crs-1\",\"order_id\":\"ord-1\",\"quantity\":1}",
                "{\"student_id\":\"stu-1\",\"order_id\":\"ord-1\",\"quantity\":1}",
                "{" + base + ",\"order_id\":\"ord-1\"}",
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":0}",
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":-1}",
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":1.5}",
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":3000000000}",
                "{" + base + ",\"order_id\":\"" + tooLong + "\",\"quantity\":1}",
                "{\"student_id\":\"" + tooLong + "\",\"course_id\":\"crs-1\",\"order_id\":\"ord-1\",\"quantity\":1}",
                "{\"student_id\":\"stu-1\",\"course_id\":\"" + tooLong + "\",\"order_id\":\"ord-1\",\"quantity\":1}",
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":\"2\"}",
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":2.0}",
                "{" + base + ",\"order_id\":\"ord-1\",\"quantity\":1e2}",
                "{" + base + ",\"order_id\":2201,\"quantity\":1}",
                "{\"student_id\":7,\"course_id\":\"crs-1\",\"order_id\":\"ord-1\",\"quantity\":1}",
                "[1]")) {
            InboundEvent event = event("market.events", "LIFE_PURCHASE_CONFIRMED", payload);
            assertThrows(MalformedInboundEventException.class, () -> handler.handle(event), payload);
        }
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("Reversion de monedas: UUID y monto se leen con su tipo")
    void coinReversalIsRead() throws Exception {
        CoinReversalRequestHandler domain = mock(CoinReversalRequestHandler.class);
        CoinReversalInboundHandler handler = new CoinReversalInboundHandler(domain);
        String ledgerEntryId = UUID.randomUUID().toString();
        String actorId = UUID.randomUUID().toString();

        handler.handle(event("accounting.events", "COIN_LEDGER_REVERSAL_REQUESTED", "{\"ledger_entry_id\":\""
                + ledgerEntryId + "\",\"expected_amount\":300.00,\"description\":\"Compra duplicada\",\"actor_id\":\""
                + actorId + "\",\"actor_role\":\"ADMIN\"}"));

        ArgumentCaptor<CoinLedgerReversalRequest> sent = ArgumentCaptor.forClass(CoinLedgerReversalRequest.class);
        verify(domain).handle(sent.capture());
        assertEquals(UUID.fromString(ledgerEntryId), sent.getValue().ledgerEntryId());
        assertEquals(0, new BigDecimal("300.00").compareTo(sent.getValue().expectedAmount()));
        assertEquals(UUID.fromString(actorId), sent.getValue().actorId());
        assertEquals("ADMIN", sent.getValue().actorRole());
        assertEquals(EVENT_ID, sent.getValue().eventId());
    }

    @Test
    @DisplayName("Reversion con ledgerEntryId invalido o sin monto va al DLT")
    void malformedCoinReversalIsRejected() {
        CoinReversalRequestHandler domain = mock(CoinReversalRequestHandler.class);
        CoinReversalInboundHandler handler = new CoinReversalInboundHandler(domain);
        String actor = UUID.randomUUID().toString();

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("accounting.events",
                "COIN_LEDGER_REVERSAL_REQUESTED", "{\"ledger_entry_id\":\"le-1\",\"expected_amount\":1,\"actor_id\":\""
                        + actor + "\"}")));
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("accounting.events",
                "COIN_LEDGER_REVERSAL_REQUESTED", "{\"ledger_entry_id\":\"" + UUID.randomUUID()
                        + "\",\"actor_id\":\"" + actor + "\"}")));
        verify(domain, never()).handle(any());
    }

    @Test
    @DisplayName("LIFE_PURCHASE_CONFIRMED que agota los reintentos se contesta con la misma lectura")
    void lifePurchaseExhaustedRetriesAreAnswered() throws Exception {
        LifePurchaseConfirmedHandler domain = mock(LifePurchaseConfirmedHandler.class);
        LifePurchaseConfirmedInboundHandler handler = new LifePurchaseConfirmedInboundHandler(domain, mapper);

        handler.onRetriesExhausted(event("market.events", "LIFE_PURCHASE_CONFIRMED", "{\"student_id\":\"stu-1\","
                + "\"course_id\":\"crs-1\",\"order_id\":\"ord-1\",\"quantity\":2}"), new IllegalStateException());

        verify(domain).rejectAfterRetries(EVENT_ID, "LIFE_PURCHASE_CONFIRMED", "tema-09-market-service",
                new LifePurchaseConfirmed("stu-1", "crs-1", "ord-1", new BigDecimal("2")));
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("LIFE_PURCHASE_CONFIRMED mal formado no se contesta al agotar los reintentos")
    void lifePurchaseMalformedIsNotAnswered() throws Exception {
        LifePurchaseConfirmedHandler domain = mock(LifePurchaseConfirmedHandler.class);
        LifePurchaseConfirmedInboundHandler handler = new LifePurchaseConfirmedInboundHandler(domain, mapper);

        assertThrows(MalformedInboundEventException.class, () -> handler.onRetriesExhausted(
                event("market.events", "LIFE_PURCHASE_CONFIRMED", "{\"student_id\":\"stu-1\"}"),
                new IllegalStateException()));
        verify(domain, never()).rejectAfterRetries(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED que agota los reintentos se contesta con TECHNICAL_FAILURE")
    void itemConfirmedExhaustedRetriesAreAnswered() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        handler.onRetriesExhausted(event("market.events", "ITEM_CONFIRMED", itemConfirmedJson("2", "\"ALL\"")),
                new IllegalStateException());

        verify(reporter).reportTechnicalFailure(eq(EVENT_ID), eq("tema-09-market-service"), any(ItemConfirmed.class));
        verify(domain, never()).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED mal formado no se contesta al agotar los reintentos")
    void itemConfirmedMalformedIsNotAnswered() throws Exception {
        ItemConfirmedHandler domain = mock(ItemConfirmedHandler.class);
        ItemConfirmedInboundHandler handler = new ItemConfirmedInboundHandler(domain, reporter, mapper);

        assertThrows(MalformedInboundEventException.class, () -> handler.onRetriesExhausted(
                event("market.events", "ITEM_CONFIRMED", "{\"order_id\":\"no-uuid\"}"),
                new IllegalStateException()));
        verify(reporter, never()).reportTechnicalFailure(anyString(), anyString(), any());
    }
}
