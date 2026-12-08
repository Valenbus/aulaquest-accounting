package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldCommandRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.CollectiveChargeService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Batch charge of a collective goal over the real CommandReplyProcessor. Only the transaction
 * manager, the idempotency registry, the outbox and the per-contribution write are doubles:
 * the lock order, the all-or-nothing rule and the reply are what these tests pin.
 */
class CollectiveChargeProcessorTest {

    private static final String PRODUCER = "market-service";
    private static final String ORDER = "11111111-1111-1111-1111-111111111111";
    private static final String COHORT = "22222222-2222-2222-2222-222222222222";
    private static final Instant NOW = Instant.parse("2026-10-16T12:00:00Z");
    private static final int MAX_BATCH = 3;
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final CollectiveChargeService collectiveCharge = mock(CollectiveChargeService.class);
    private final CoinHoldRepository holdRepository = mock(CoinHoldRepository.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private CollectiveChargeProcessor processor;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(processedEvents.saveResultPayload(anyString(), anyString())).thenReturn(1);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        processor = new CollectiveChargeProcessor(new CommandReplyProcessor(transactionManager, processedEvents,
                outbox, mapper), collectiveCharge, holdRepository, mapper, new AuditLogger(), CLOCK, MAX_BATCH);
    }

    @Test
    @DisplayName("Cobra las contribuciones y contesta con lo que efectivamente debito")
    void chargesEveryContributionAndAnswersWithWhatItDebited() throws Exception {
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);
        charging(first, second);

        processor.process(context(), command(new BigDecimal("25.00"), first, second));

        JsonNode payload = replyPayload("COLLECTIVE_PURCHASE_CONFIRMED");
        assertEquals(ORDER, payload.get("order_id").asText());
        assertEquals(COHORT, payload.get("course_id").asText());
        assertEquals("GOAL_REACHED", payload.get("settlement").asText());
        assertEquals(0, new BigDecimal(payload.get("total_amount").asText())
                .compareTo(new BigDecimal("25.00")), "the charged total, whatever scale the mapper writes");
        assertEquals(2, payload.get("hold_ids").size());
    }

    @Test
    @DisplayName("Bloquea las cuentas ordenadas por cuenta, no en el orden en que Mercado las listo")
    void locksTheAccountsSortedByAccountAndNotAsMarketListedThem() {
        // Two batches that took the locks in a different order would deadlock, so the order
        // cannot depend on the payload. Listed from the highest account to the lowest.
        CoinHoldEntity low = contribution(account(1), "10.00");
        CoinHoldEntity middle = contribution(account(2), "10.00");
        CoinHoldEntity high = contribution(account(3), "10.00");
        stored(low, middle, high);
        charging(low, middle, high);

        processor.process(context(), command(new BigDecimal("30.00"), high, low, middle));

        List<UUID> chargedInOrder = chargedHoldIdsInOrder();
        assertEquals(List.of(low.getId(), middle.getId(), high.getId()), chargedInOrder,
                "the batch charges by ascending account, whatever order the command listed");
        assertNotEquals(List.of(high.getId(), low.getId(), middle.getId()), chargedInOrder);
    }

    @Test
    @DisplayName("Bloquea en el orden de texto de la base, el mismo que usa la extensión de vencimiento")
    void locksTheAccountsInTheTextOrderOfTheDatabaseLikeTheExpiryExtension() {
        // The extension locks in "order by h.accountId" over CHAR(36). As signed numbers 0x9... and
        // 0xf... are negative and sort before 0x1...: two orders that could deadlock each other.
        CoinHoldEntity one = contribution(UUID.fromString("10000000-0000-0000-0000-000000000001"), "10.00");
        CoinHoldEntity nine = contribution(UUID.fromString("90000000-0000-0000-0000-000000000001"), "10.00");
        CoinHoldEntity last = contribution(UUID.fromString("f0000000-0000-0000-0000-000000000001"), "10.00");
        stored(one, nine, last);
        charging(one, nine, last);

        processor.process(context(), command(new BigDecimal("30.00"), last, nine, one));

        assertEquals(List.of(one.getId(), nine.getId(), last.getId()), chargedHoldIdsInOrder());
    }

    @Test
    @DisplayName("Un hold que no existe rechaza el lote entero sin cobrarle a nadie")
    void aMissingHoldRejectsTheWholeBatchWithoutChargingAnyone() throws Exception {
        CoinHoldEntity present = contribution(account(1), "10.00");
        CoinHoldEntity absent = contribution(account(2), "15.00");
        stored(present);
        when(holdRepository.findById(absent.getId())).thenReturn(Optional.empty());

        processor.process(context(), command(new BigDecimal("25.00"), present, absent));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Un hold que ya no esta PENDING rechaza el lote sin cobrarle a nadie")
    void aHoldThatIsNoLongerPendingRejectsTheBatch() throws Exception {
        CoinHoldEntity pending = contribution(account(1), "10.00");
        CoinHoldEntity released = contribution(account(2), "15.00");
        released.release(HoldReleaseReason.ACCOUNT_DEACTIVATED, "user");
        stored(pending, released);

        processor.process(context(), command(new BigDecimal("25.00"), pending, released));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Si los montos guardados no suman lo que Mercado espera, no se cobra nada")
    void whenTheStoredAmountsDoNotAddUpToTheExpectedTotalNothingIsCharged() throws Exception {
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);

        processor.process(context(), command(new BigDecimal("99.00"), first, second));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Un hold de otra orden rechaza el lote")
    void aHoldOfAnotherOrderRejectsTheBatch() throws Exception {
        CoinHoldEntity mine = contribution(account(1), "10.00");
        CoinHoldEntity other = CoinHoldEntity.create(new HoldOwner(account(2), "s2", COHORT),
                new HoldOrder("33333333-3333-3333-3333-333333333333", HoldOrderType.COLLECTIVE_PURCHASE,
                        new BigDecimal("15.00")), NOW.plusSeconds(600), "user");
        stored(mine, other);

        processor.process(context(), command(new BigDecimal("25.00"), mine, other));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Un lote mas grande que el tope se rechaza antes de leer un solo hold")
    void aBatchOverTheLimitIsRejectedBeforeReadingAnyHold() throws Exception {
        CoinHoldEntity[] tooMany = new CoinHoldEntity[MAX_BATCH + 1];
        for (int index = 0; index < tooMany.length; index++) {
            tooMany[index] = contribution(account(index + 1), "10.00");
        }

        processor.process(context(), command(new BigDecimal("40.00"), tooMany));

        assertEquals("BATCH_TOO_LARGE", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
        verify(holdRepository, never()).findById(any());
    }

    @Test
    @DisplayName("Un hold que cambio entre la lectura y su escritura rechaza el lote")
    void aHoldThatChangedBetweenTheReadAndItsWriteRejectsTheBatch() throws Exception {
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);
        when(collectiveCharge.chargeOne(first.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenReturn(new BigDecimal("10.00"));
        when(collectiveCharge.chargeOne(second.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenThrow(new InvalidHoldStateException(second.getId(), HoldStatus.COMMITTED));

        processor.process(context(), command(new BigDecimal("25.00"), first, second));

        // The whole transaction rolls back, so the first charge is undone with it.
        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
    }

    @Test
    @DisplayName("Si la escritura ve otro tipo de orden, el lote se rechaza en vez de reintentarse")
    void anOrderTypeSeenOnlyByTheWriteRejectsTheBatchInsteadOfRetrying() throws Exception {
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);
        when(collectiveCharge.chargeOne(first.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenReturn(new BigDecimal("10.00"));
        when(collectiveCharge.chargeOne(second.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenThrow(new InvalidHoldOrderTypeException(second.getId(), HoldOrderType.DIRECT_PURCHASE));

        processor.process(context(), command(new BigDecimal("25.00"), first, second));

        // Left technical it would retry three times and reach the DLT with no reply to Market.
        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
    }

    @Test
    @DisplayName("Una perdida llega al cobro como GOAL_FORFEITED")
    void aForfeitedGoalReachesTheChargeAsForfeited() {
        CoinHoldEntity only = contribution(account(1), "10.00");
        stored(only);
        when(collectiveCharge.chargeOne(only.getId(), CollectiveSettlement.GOAL_FORFEITED))
                .thenReturn(new BigDecimal("10.00"));

        processor.process(context(), new CollectiveChargeCommand(ORDER, COHORT, List.of(only.getId()),
                new BigDecimal("10.00"), CollectiveSettlement.GOAL_FORFEITED));

        verify(collectiveCharge).chargeOne(only.getId(), CollectiveSettlement.GOAL_FORFEITED);
    }

    @Test
    @DisplayName("Un reenvio del mismo comando no vuelve a cobrar")
    void aRedeliveryOfTheSameCommandDoesNotChargeAgain() {
        CoinHoldEntity only = contribution(account(1), "10.00");
        stored(only);
        charging(only);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(anyString())).thenReturn(Optional.of(savedReply()));

        processor.process(context(), command(new BigDecimal("10.00"), only));

        verify(collectiveCharge, never()).chargeOne(any(), any());
        verify(outbox).resend(any());
    }

    @Test
    @DisplayName("La clave de particion es course_id:order_id, porque el mensaje no es de un alumno")
    void thePartitionKeyIsTheCohortAndTheOrderBecauseTheMessageIsNotAboutOneStudent() {
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);
        charging(first, second);

        processor.process(context(), command(new BigDecimal("25.00"), first, second));

        assertEquals(COHORT + ":" + ORDER, reply().getPartitionKey());
        assertEquals(ORDER, reply().getAggregateId());
    }

    @Test
    @DisplayName("El lote cobrado deja una linea de auditoria con conteos, nunca con ids de alumno")
    void theChargedBatchLeavesAnAuditLineWithCountsAndNoStudentIds() {
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);
        charging(first, second);

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            processor.process(context(), command(new BigDecimal("25.00"), first, second));

            List<String> lines = captured.lines("COLLECTIVE_PURCHASE_CONFIRM");
            assertEquals(1, lines.size());
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals("SERVICE", fields.get("actorType"));
            assertEquals(PRODUCER, fields.get("actor"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals(ORDER, fields.get("reference"));
            assertEquals("GOAL_REACHED", fields.get("settlement"));
            assertEquals("2", fields.get("holds"));
            assertEquals("25.00", fields.get("amount"));
            assertTrue(lines.get(0).contains("holds=2"), "the line counts, it does not list");
        }
    }

    @Test
    @DisplayName("Si lo cobrado no da el total esperado, el lote se rechaza igual")
    void whenWhatWasChargedDoesNotMatchTheExpectedTotalTheBatchIsRejected() throws Exception {
        // La segunda verificacion, despues de cobrar: el puerto devolvio menos de lo que decia
        // el hold, asi que algo se movio bajo el lock y nadie puede quedar cobrado a medias.
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);
        when(collectiveCharge.chargeOne(first.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenReturn(new BigDecimal("10.00"));
        when(collectiveCharge.chargeOne(second.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenReturn(new BigDecimal("1.00"));

        processor.process(context(), command(new BigDecimal("25.00"), first, second));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
    }

    @Test
    @DisplayName("Un hold que no es de una meta colectiva rechaza el lote")
    void aHoldThatIsNotACollectiveContributionRejectsTheBatch() throws Exception {
        CoinHoldEntity contribution = contribution(account(1), "10.00");
        CoinHoldEntity auctionBid = CoinHoldEntity.create(new HoldOwner(account(2),
                UUID.randomUUID().toString(), COHORT),
                new HoldOrder(ORDER, HoldOrderType.AUCTION_BID, new BigDecimal("15.00")),
                NOW.plusSeconds(600), "user");
        stored(contribution, auctionBid);

        processor.process(context(), command(new BigDecimal("25.00"), contribution, auctionBid));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Un hold ya COMMITTED rechaza el lote: la meta ya se cobro")
    void anAlreadyCommittedHoldRejectsTheBatch() throws Exception {
        CoinHoldEntity pending = contribution(account(1), "10.00");
        CoinHoldEntity committed = contribution(account(2), "15.00");
        committed.commit("user");
        stored(pending, committed);

        processor.process(context(), command(new BigDecimal("25.00"), pending, committed));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Un tope de lote invalido no arranca, en vez de rechazar todo lote")
    void anInvalidBatchLimitDoesNotStart() {
        // Con 0 o negativo todo lote responderia BATCH_TOO_LARGE, que se lee como un problema
        // de contrato con Mercado y no como la mala configuracion que es.
        assertThrows(IllegalArgumentException.class, () -> new CollectiveChargeProcessor(
                new CommandReplyProcessor(transactionManager, processedEvents, outbox, mapper),
                collectiveCharge, holdRepository, mapper, new AuditLogger(), CLOCK, 0));
    }

    @Test
    @DisplayName("Una contribucion vencida rechaza el lote antes de cobrarle a la anterior")
    void anExpiredContributionRejectsTheBatchBeforeChargingTheEarlierOne() throws Exception {
        // El cobro por contribucion tambien rechaza un hold vencido, pero recien al llegar a el:
        // sin este control se cobraria la primera y se revertiria despues.
        CoinHoldEntity valid = contribution(account(1), "10.00");
        CoinHoldEntity expired = CoinHoldEntity.create(
                new HoldOwner(account(2), UUID.randomUUID().toString(), COHORT),
                new HoldOrder(ORDER, HoldOrderType.COLLECTIVE_PURCHASE, new BigDecimal("15.00")),
                NOW.minusSeconds(1), "user");
        stored(valid, expired);

        processor.process(context(), command(new BigDecimal("25.00"), valid, expired));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Un saldo negativo en una contribucion contesta el lote, no lo deja sin respuesta")
    void aNegativeBalanceOnOneContributionStillAnswersTheBatch() throws Exception {
        // Como excepcion tecnica serian 3 reintentos, el DLT y una meta sin respuesta: Mercado
        // nunca sabria que paso. Se contesta igual que el confirm de a uno.
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity broken = contribution(account(2), "15.00");
        stored(first, broken);
        charging(first);
        when(collectiveCharge.chargeOne(broken.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenThrow(new NegativeBalanceDebitException("Debit would leave the account negative"));

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            processor.process(context(), command(new BigDecimal("25.00"), first, broken));

            JsonNode reply = replyPayload("COLLECTIVE_PURCHASE_REJECTED");
            assertEquals("INSUFFICIENT_BALANCE", reply.get("reason").asText());
            assertFalse(reply.get("message").asText().contains("negative"),
                    "the internal detail stays in the log (#516): " + reply.get("message").asText());
            List<String> lines = captured.lines("COLLECTIVE_PURCHASE_CONFIRM");
            assertEquals(2, lines.size(), "the broken invariant and the rejection of the batch");
            Map<String, String> critical = AuditLogCapture.fields(lines.get(0));
            assertEquals("CRITICAL", critical.get("result"));
            assertEquals("TOTAL_BALANCE_BELOW_RESERVED", critical.get("reason"));
            assertEquals(ORDER, critical.get("reference"));
            assertEquals(broken.getId().toString(), critical.get("holdId"),
                    "the contribution that broke it, since the rejection carries no hold_id");
            Map<String, String> rejected = AuditLogCapture.fields(lines.get(1));
            assertEquals("REJECTED", rejected.get("result"));
            assertEquals("INSUFFICIENT_BALANCE", rejected.get("reason"));
        }
    }

    @Test
    @DisplayName("El rechazo del lote lleva la meta y la cohorte, que es como Mercado la resuelve")
    void theBatchRejectionCarriesTheGoalAndItsCohort() throws Exception {
        // Mercado resuelve la meta por order_id + course_id del payload. Con HOLD_REJECTED, que no
        // los lleva, un lote rechazado era un callejon sin salida de su lado.
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);

        processor.process(context(), command(new BigDecimal("99.00"), first, second));

        JsonNode payload = replyPayload("COLLECTIVE_PURCHASE_REJECTED");
        assertEquals(ORDER, payload.get("order_id").asText());
        assertEquals(COHORT, payload.get("course_id").asText());
        assertEquals("HOLD_SET_MISMATCH", payload.get("reason").asText());
        assertTrue(payload.hasNonNull("message"), "the detail travels for the log");
        assertTrue(payload.get("hold_id") == null, "a batch rejection names no single contribution");
    }

    @Test
    @DisplayName("Un comando ilegible se rechaza con la meta en nulo, nunca con el eventId disfrazado")
    void anUnreadableCommandRejectsWithANullGoal() throws Exception {
        CollectiveChargeContext context = context();

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            processor.reject(context, null, null, new HoldCommandRejectedException(
                    HoldRejectionReason.MALFORMED_COMMAND, "no se pudo leer", null));

            Map<String, String> fields = AuditLogCapture.fields(
                    captured.lines("COLLECTIVE_PURCHASE_CONFIRM").get(0));
            assertEquals("-", fields.get("reference"),
                    "la referencia es la orden; el eventId ya va como detalle, no se hace pasar por una");
            assertEquals(context.eventId(), fields.get("eventId"));
        }

        JsonNode payload = replyPayload("COLLECTIVE_PURCHASE_REJECTED");
        assertEquals(context.eventId(), payload.get("correlation_id").asText());
        assertTrue(payload.get("order_id") == null || payload.get("order_id").isNull(),
                "sin order_id no se inventa uno: Mercado solo puede correlacionar");
        assertEquals(context.eventId(), reply().getPartitionKey(),
                "sin cohorte ni orden, el eventId mantiene la respuesta en una particion");
    }

    // ---------- a goal asked again after it was charged (HU134, issue 311) ----------

    @Test
    @DisplayName("Lote de una meta ya cobrada con otro event_id: la confirmacion original, sin cobrar de nuevo")
    void aGoalChargedBeforeAnswersTheOriginalConfirmationWithoutChargingAgain() throws Exception {
        CoinHoldEntity first = chargedContribution(account(1), "10.00", CollectiveSettlement.GOAL_REACHED);
        CoinHoldEntity second = chargedContribution(account(2), "15.00", CollectiveSettlement.GOAL_REACHED);
        committedGoal(first, second);
        CollectiveChargeContext context = context();

        processor.process(context, command(new BigDecimal("25.00"), second, first));

        JsonNode payload = replyPayload("COLLECTIVE_PURCHASE_CONFIRMED");
        assertEquals(context.eventId(), payload.get("correlation_id").asText(), "answers this command");
        assertEquals(ORDER, payload.get("order_id").asText());
        assertEquals("GOAL_REACHED", payload.get("settlement").asText());
        assertEquals(List.of(first.getId().toString(), second.getId().toString()),
                List.of(payload.get("hold_ids").get(0).asText(), payload.get("hold_ids").get(1).asText()),
                "the charge order of the first batch, by account");
        assertEquals(0, new BigDecimal(payload.get("total_amount").asText()).compareTo(new BigDecimal("25.00")));
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("El reenvio ordena los hold_ids como el cobro, por texto y no como numeros con signo")
    void theResentHoldIdsFollowTheChargeOrderAndNotTheSignedOrderOfTheUuid() throws Exception {
        // As text "1..." sorts before "8...", but UUID.compareTo compares signed numbers and puts
        // 0x8... (negative) first. The first batch charged them by text.
        UUID textFirst = UUID.fromString("10000000-0000-0000-0000-000000000001");
        UUID signedFirst = UUID.fromString("80000000-0000-0000-0000-000000000001");
        CoinHoldEntity low = chargedContribution(textFirst, "10.00", CollectiveSettlement.GOAL_REACHED);
        CoinHoldEntity high = chargedContribution(signedFirst, "15.00", CollectiveSettlement.GOAL_REACHED);
        committedGoal(low, high);

        processor.process(context(), command(new BigDecimal("25.00"), low, high));

        JsonNode ids = replyPayload("COLLECTIVE_PURCHASE_CONFIRMED").get("hold_ids");
        assertEquals(List.of(low.getId().toString(), high.getId().toString()),
                List.of(ids.get(0).asText(), ids.get(1).asText()));
    }

    @Test
    @DisplayName("La confirmacion reenviada deja una linea DUPLICATE con ALREADY_CHARGED, sin ids de alumnos")
    void theResentConfirmationLeavesADuplicateAuditLine() {
        CoinHoldEntity only = chargedContribution(account(1), "10.00", CollectiveSettlement.GOAL_REACHED);
        committedGoal(only);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            processor.process(context(), command(new BigDecimal("10.00"), only));

            List<String> lines = audit.lines("COLLECTIVE_PURCHASE_CONFIRM");
            assertEquals(1, lines.size());
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals("DUPLICATE", fields.get("result"));
            assertEquals("ALREADY_CHARGED", fields.get("reason"));
            assertEquals(ORDER, fields.get("reference"));
            assertEquals("1", fields.get("holds"));
            assertFalse(lines.get(0).contains(only.getStudentId()), "never a student id");
        }
    }

    @Test
    @DisplayName("Otro settlement que el del primer cobro no es un reenvio: HOLD_SET_MISMATCH")
    void anotherSettlementThanTheFirstChargeIsAMismatch() throws Exception {
        CoinHoldEntity only = chargedContribution(account(1), "10.00", CollectiveSettlement.GOAL_REACHED);
        committedGoal(only);

        processor.process(context(), new CollectiveChargeCommand(ORDER, COHORT, List.of(only.getId()),
                new BigDecimal("10.00"), CollectiveSettlement.GOAL_FORFEITED));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
        verify(collectiveCharge, never()).chargeOne(any(), any());
    }

    @Test
    @DisplayName("Un lote con solo parte de los aportes cobrados no es un reenvio: HOLD_SET_MISMATCH")
    void aBatchWithOnlyPartOfTheChargedContributionsIsAMismatch() throws Exception {
        CoinHoldEntity first = chargedContribution(account(1), "10.00", CollectiveSettlement.GOAL_REACHED);
        CoinHoldEntity second = chargedContribution(account(2), "15.00", CollectiveSettlement.GOAL_REACHED);
        committedGoal(first, second);

        processor.process(context(), command(new BigDecimal("10.00"), first));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
    }

    @Test
    @DisplayName("Un total distinto del primer cobro no es un reenvio: HOLD_SET_MISMATCH")
    void anotherTotalThanTheFirstChargeIsAMismatch() throws Exception {
        CoinHoldEntity first = chargedContribution(account(1), "10.00", CollectiveSettlement.GOAL_REACHED);
        CoinHoldEntity second = chargedContribution(account(2), "15.00", CollectiveSettlement.GOAL_REACHED);
        committedGoal(first, second);

        processor.process(context(), command(new BigDecimal("30.00"), first, second));

        assertEquals("HOLD_SET_MISMATCH", replyPayload("COLLECTIVE_PURCHASE_REJECTED").get("reason").asText());
    }

    @Test
    @DisplayName("Dos lotes a la vez: el que encontro los aportes ya cobrados contesta la confirmacion")
    void aBatchThatFoundTheGoalChargedByAnotherOneAnswersTheConfirmation() throws Exception {
        CoinHoldEntity first = contribution(account(1), "10.00");
        CoinHoldEntity second = contribution(account(2), "15.00");
        stored(first, second);
        // Read PENDING, then the other batch charged them while this one waited for the locks.
        when(collectiveCharge.chargeOne(first.getId(), CollectiveSettlement.GOAL_REACHED))
                .thenThrow(new InvalidHoldStateException(first.getId(), HoldStatus.COMMITTED));
        CoinHoldEntity firstCharged = chargedContribution(account(1), "10.00", CollectiveSettlement.GOAL_REACHED);
        CoinHoldEntity secondCharged = chargedContribution(account(2), "15.00", CollectiveSettlement.GOAL_REACHED);
        when(holdRepository.findCommittedByCourseOrder(COHORT, ORDER))
                .thenReturn(List.of(), List.of(firstCharged, secondCharged));

        processor.process(context(), new CollectiveChargeCommand(ORDER, COHORT,
                List.of(firstCharged.getId(), secondCharged.getId()), new BigDecimal("25.00"),
                CollectiveSettlement.GOAL_REACHED));

        assertEquals("COLLECTIVE_PURCHASE_CONFIRMED", reply().getEventType());
    }

    // ---------- helpers ----------

    /** A contribution the first batch already charged, with the settlement its debit recorded. */
    private CoinHoldEntity chargedContribution(UUID accountId, String amount, CollectiveSettlement settlement) {
        CoinHoldEntity hold = contribution(accountId, amount);
        hold.commit("user");
        when(collectiveCharge.chargedSettlementOf(accountId, ORDER)).thenReturn(Optional.of(settlement));
        return hold;
    }

    /** The COMMITTED contributions of the goal, in the charge order of the first batch. */
    private void committedGoal(CoinHoldEntity... holds) {
        stored(holds);
        when(holdRepository.findCommittedByCourseOrder(COHORT, ORDER)).thenReturn(List.of(holds));
    }

    private static UUID account(int order) {
        return UUID.fromString(String.format("00000000-0000-0000-0000-%012d", order));
    }

    private static CoinHoldEntity contribution(UUID accountId, String amount) {
        // studentId is a CHAR(36) column, so it holds a UUID and nothing longer.
        return CoinHoldEntity.create(new HoldOwner(accountId, UUID.randomUUID().toString(), COHORT),
                new HoldOrder(ORDER, HoldOrderType.COLLECTIVE_PURCHASE, new BigDecimal(amount)),
                NOW.plusSeconds(600), "user");
    }

    private void stored(CoinHoldEntity... holds) {
        for (CoinHoldEntity hold : holds) {
            when(holdRepository.findById(hold.getId())).thenReturn(Optional.of(hold));
        }
    }

    private void charging(CoinHoldEntity... holds) {
        for (CoinHoldEntity hold : holds) {
            when(collectiveCharge.chargeOne(hold.getId(), CollectiveSettlement.GOAL_REACHED))
                    .thenReturn(hold.getAmount());
        }
    }

    private static CollectiveChargeContext context() {
        return new CollectiveChargeContext(UUID.randomUUID().toString(),
                "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED", PRODUCER);
    }

    private static CollectiveChargeCommand command(BigDecimal total, CoinHoldEntity... holds) {
        List<UUID> ids = new ArrayList<>(holds.length);
        for (CoinHoldEntity hold : holds) {
            ids.add(hold.getId());
        }
        return new CollectiveChargeCommand(ORDER, COHORT, ids, total, CollectiveSettlement.GOAL_REACHED);
    }

    private List<UUID> chargedHoldIdsInOrder() {
        ArgumentCaptor<UUID> charged = ArgumentCaptor.forClass(UUID.class);
        verify(collectiveCharge, org.mockito.Mockito.atLeastOnce())
                .chargeOne(charged.capture(), any());
        return charged.getAllValues();
    }

    private OutboxMessage reply() {
        ArgumentCaptor<OutboxMessage> written = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(written.capture());
        return written.getValue();
    }

    private JsonNode replyPayload(String expectedEventType) throws Exception {
        OutboxMessage message = reply();
        assertEquals(expectedEventType, message.getEventType());
        return mapper.readTree(message.getPayload());
    }

    private String savedReply() {
        StoredCommandReply stored = new StoredCommandReply(UUID.randomUUID().toString(),
                "COLLECTIVE_PURCHASE_CONFIRMED", "COIN_HOLD", ORDER, COHORT + ":" + ORDER,
                "{\"order_id\":\"" + ORDER + "\"}");
        try {
            return mapper.writeValueAsString(stored);
        } catch (com.fasterxml.jackson.core.JsonProcessingException unexpected) {
            throw new IllegalStateException(unexpected);
        }
    }
}
