package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldLookupImpl;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.PurchaseRefundRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.PurchaseRefundService.Refund;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Every rule of the purchase refund (#435) with the collaborators mocked: the order of the checks,
 * one reason each, and the refund found again for an order refunded before.
 */
class PurchaseRefundServiceImplTest {

    private static final String STUDENT = "student-1";
    private static final String COURSE = "course-1";
    private static final String MARKET = "market-service";
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID ORDER = UUID.randomUUID();
    private static final UUID HOLD_ID = UUID.randomUUID();
    private static final UUID DEBIT_ID = UUID.randomUUID();

    private final CoinsAccountPort accounts = mock(CoinsAccountPort.class);
    private final CoinHoldRepository holds = mock(CoinHoldRepository.class);
    private final LedgerReversalService reversals = mock(LedgerReversalService.class);
    private final PurchaseRefundServiceImpl service = new PurchaseRefundServiceImpl(accounts, new CoinHoldLookupImpl(holds), reversals);

    private final CoinsAccountHandle account = mock(CoinsAccountHandle.class);
    private final CoinHoldEntity hold = mock(CoinHoldEntity.class);

    @BeforeEach
    void aCommittedAiCreditsPurchase() {
        when(accounts.findAccountIdByKey(STUDENT, COURSE)).thenReturn(Optional.of(ACCOUNT));
        when(accounts.lockById(ACCOUNT)).thenReturn(account);
        when(account.getAccountId()).thenReturn(ACCOUNT);
        when(holds.findById(HOLD_ID)).thenReturn(Optional.of(hold));
        when(hold.getId()).thenReturn(HOLD_ID);
        when(hold.getAccountId()).thenReturn(ACCOUNT);
        when(hold.getStudentId()).thenReturn(STUDENT);
        when(hold.getCourseId()).thenReturn(COURSE);
        when(hold.getOrderId()).thenReturn(ORDER.toString());
        when(hold.getOrderType()).thenReturn(HoldOrderType.DIRECT_PURCHASE);
        when(hold.getOfferId()).thenReturn("market-offer:7");
        when(hold.getStatus()).thenReturn(HoldStatus.COMMITTED);
        when(reversals.findOrderEntries(ACCOUNT, ORDER.toString()))
                .thenReturn(List.of(debit(CoinMovementType.DIRECT_PURCHASE_DEBIT)));
        when(reversals.findReversalOf(DEBIT_ID)).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("una compra cobrada se devuelve revirtiendo su debito")
    void aChargedPurchaseIsRefunded() {
        CoinsLedgerEntryEntity reversal = reversalEntry();
        when(reversals.reversePurchaseDebit(DEBIT_ID, MARKET, "not delivered")).thenReturn(reversal);

        Refund refund = service.refund(command("30.00"));

        assertSame(reversal, refund.reversal());
        assertEquals(DEBIT_ID, refund.original().getId());
        assertFalse(refund.alreadyRefunded());
    }

    @Test
    @DisplayName("una orden ya devuelta devuelve esa reversion y no escribe otra")
    void anOrderRefundedBeforeIsFoundAgain() {
        CoinsLedgerEntryEntity reversal = reversalEntry();
        when(reversals.findReversalOf(DEBIT_ID)).thenReturn(Optional.of(reversal));

        Refund refund = service.refund(command("30.00"));

        assertSame(reversal, refund.reversal());
        assertTrue(refund.alreadyRefunded());
        verify(reversals, never()).reversePurchaseDebit(any(), any(), any());
    }

    @Test
    @DisplayName("amount ausente, que no es numero o no positivo: INVALID_AMOUNT")
    void anInvalidAmountIsRejected() {
        assertReason(PurchaseRefundRejectionReason.INVALID_AMOUNT, withAmount(null));
        assertReason(PurchaseRefundRejectionReason.INVALID_AMOUNT, withAmount(new TextNode("30.00")));
        assertReason(PurchaseRefundRejectionReason.INVALID_AMOUNT, withAmount(IntNode.valueOf(0)));
        assertReason(PurchaseRefundRejectionReason.INVALID_AMOUNT, withAmount(new DecimalNode(new BigDecimal("-1"))));
    }

    @Test
    @DisplayName("reason ausente, vacio, que no es texto o de mas de 100 caracteres: INVALID_REASON")
    void anInvalidReasonIsRejected() {
        assertReason(PurchaseRefundRejectionReason.INVALID_REASON, withReason(null));
        assertReason(PurchaseRefundRejectionReason.INVALID_REASON, withReason(new TextNode(" ")));
        assertReason(PurchaseRefundRejectionReason.INVALID_REASON, withReason(IntNode.valueOf(5)));
        assertReason(PurchaseRefundRejectionReason.INVALID_REASON, withReason(new TextNode("x".repeat(101))));
    }

    @Test
    @DisplayName("llm_order_status que no es texto o de mas de 64 caracteres: INVALID_LLM_ORDER_STATUS")
    void anInvalidLlmOrderStatusIsRejected() {
        assertReason(PurchaseRefundRejectionReason.INVALID_LLM_ORDER_STATUS, withStatus(IntNode.valueOf(1)));
        assertReason(PurchaseRefundRejectionReason.INVALID_LLM_ORDER_STATUS, withStatus(new TextNode("")));
        assertReason(PurchaseRefundRejectionReason.INVALID_LLM_ORDER_STATUS,
                withStatus(new TextNode("S".repeat(65))));
    }

    @Test
    @DisplayName("llm_order_status ausente o null es valido: es opcional")
    void aMissingLlmOrderStatusIsValid() {
        when(reversals.reversePurchaseDebit(DEBIT_ID, MARKET, "not delivered")).thenReturn(reversalEntry());

        service.refund(withStatus(null));
        service.refund(withStatus(NullNode.getInstance()));

        verify(reversals, org.mockito.Mockito.times(2)).reversePurchaseDebit(DEBIT_ID, MARKET, "not delivered");
    }

    @Test
    @DisplayName("sin cuenta para el alumno y el curso: ACCOUNT_NOT_FOUND")
    void anUnknownAccountIsRejected() {
        when(accounts.findAccountIdByKey(STUDENT, COURSE)).thenReturn(Optional.empty());

        assertReason(PurchaseRefundRejectionReason.ACCOUNT_NOT_FOUND, command("30.00"));
    }

    @Test
    @DisplayName("un hold inexistente: HOLD_NOT_FOUND")
    void anUnknownHoldIsRejected() {
        when(holds.findById(HOLD_ID)).thenReturn(Optional.empty());

        assertReason(PurchaseRefundRejectionReason.HOLD_NOT_FOUND, command("30.00"));
    }

    @Test
    @DisplayName("un hold de otra orden o de otra cuenta: ORDER_HOLD_MISMATCH")
    void aHoldOfAnotherOrderOrAccountIsAMismatch() {
        when(hold.getOrderId()).thenReturn(UUID.randomUUID().toString());
        assertReason(PurchaseRefundRejectionReason.ORDER_HOLD_MISMATCH, command("30.00"));

        // Another account of the same organization: its hold exists here, so it is a mismatch.
        UUID another = UUID.randomUUID();
        when(hold.getOrderId()).thenReturn(ORDER.toString().toUpperCase(java.util.Locale.ROOT));
        when(hold.getStudentId()).thenReturn("student-2");
        when(hold.getAccountId()).thenReturn(another);
        when(accounts.findAccountIdByKey("student-2", COURSE)).thenReturn(Optional.of(another));
        assertReason(PurchaseRefundRejectionReason.ORDER_HOLD_MISMATCH, command("30.00"));
    }

    @Test
    @DisplayName("un hold de una cuenta de otra organizacion se lee como inexistente: HOLD_NOT_FOUND")
    void aHoldOfAnotherOrganizationIsNotFound() {
        // The account lookup only sees the current organization, so the hold's own account is a miss.
        when(hold.getStudentId()).thenReturn("student-2");
        when(hold.getAccountId()).thenReturn(UUID.randomUUID());
        when(accounts.findAccountIdByKey("student-2", COURSE)).thenReturn(Optional.empty());

        assertReason(PurchaseRefundRejectionReason.HOLD_NOT_FOUND, command("30.00"));
    }

    @Test
    @DisplayName("un aporte a una meta colectiva no se devuelve por este camino: HOLD_NOT_REFUNDABLE")
    void aCollectiveContributionIsNotRefundable() {
        when(hold.getOrderType()).thenReturn(HoldOrderType.COLLECTIVE_PURCHASE);

        assertReason(PurchaseRefundRejectionReason.HOLD_NOT_REFUNDABLE, command("30.00"));
    }

    @Test
    @DisplayName("la entrada a una sala del casino no se devuelve por este camino: HOLD_NOT_REFUNDABLE")
    void aLegacyCasinoBuyInIsNotRefundable() {
        when(hold.getOrderType()).thenReturn(HoldOrderType.CASINO_BUY_IN);

        assertReason(PurchaseRefundRejectionReason.HOLD_NOT_REFUNDABLE, command("30.00"));
    }

    @Test
    @DisplayName("un hold sin offer_id: HOLD_NOT_REFUNDABLE, antes que el estado")
    void aHoldWithoutOfferIsNotRefundableWhateverItsState() {
        when(hold.getOfferId()).thenReturn(null);
        when(hold.getStatus()).thenReturn(HoldStatus.PENDING);

        assertReason(PurchaseRefundRejectionReason.HOLD_NOT_REFUNDABLE, command("30.00"));
    }

    @Test
    @DisplayName("un hold liberado: HOLD_NOT_COMMITTED")
    void aReleasedHoldIsNotCommitted() {
        when(hold.getStatus()).thenReturn(HoldStatus.RELEASED);

        assertReason(PurchaseRefundRejectionReason.HOLD_NOT_COMMITTED, command("30.00"));
    }

    @Test
    @DisplayName("una oferta perdedora cobrada por regla no se devuelve: HOLD_NOT_REFUNDABLE")
    void aLosingBidChargedByRuleIsNotRefundable() {
        // Any debit other than the two purchases: today a manual one stands for the losing bid of #465.
        when(hold.getOrderType()).thenReturn(HoldOrderType.AUCTION_BID);
        when(reversals.findOrderEntries(ACCOUNT, ORDER.toString()))
                .thenReturn(List.of(debit(CoinMovementType.MANUAL_GRANT_DEBIT)));

        assertReason(PurchaseRefundRejectionReason.HOLD_NOT_REFUNDABLE, command("30.00"));
    }

    @Test
    @DisplayName("un hold COMMITTED sin su debito es una inconsistencia tecnica, no un rechazo")
    void aCommittedHoldWithoutItsDebitIsATechnicalFailure() {
        when(reversals.findOrderEntries(ACCOUNT, ORDER.toString())).thenReturn(List.of());

        assertThrows(IllegalStateException.class, () -> service.refund(command("30.00")));
    }

    @Test
    @DisplayName("un monto distinto del debito: AMOUNT_MISMATCH, tambien si la orden ya se devolvio")
    void anotherAmountIsAMismatch() {
        assertReason(PurchaseRefundRejectionReason.AMOUNT_MISMATCH, command("30.01"));

        when(reversals.findReversalOf(DEBIT_ID)).thenReturn(Optional.of(reversalEntry()));
        assertReason(PurchaseRefundRejectionReason.AMOUNT_MISMATCH, command("29.99"));
    }

    @Test
    @DisplayName("el mismo monto con otra escala coincide")
    void theSameAmountWithAnotherScaleMatches() {
        when(reversals.reversePurchaseDebit(DEBIT_ID, MARKET, "not delivered")).thenReturn(reversalEntry());

        assertFalse(service.refund(command("30")).alreadyRefunded());
    }

    @Test
    @DisplayName("regla provisoria: una cuenta inactiva se rechaza con ACCOUNT_INACTIVE")
    void anInactiveAccountIsRejected() {
        when(reversals.reversePurchaseDebit(DEBIT_ID, MARKET, "not delivered"))
                .thenThrow(new AccountInactiveException(ACCOUNT));

        assertReason(PurchaseRefundRejectionReason.ACCOUNT_INACTIVE, command("30.00"));
    }

    private void assertReason(PurchaseRefundRejectionReason expected, PurchaseRefundCommand command) {
        PurchaseRefundRejectedException rejection = assertThrows(PurchaseRefundRejectedException.class,
                () -> service.refund(command));
        assertEquals(expected, rejection.getReason());
    }

    private static PurchaseRefundCommand command(String amount) {
        return withAmount(new DecimalNode(new BigDecimal(amount)));
    }

    private static PurchaseRefundCommand withAmount(JsonNode amount) {
        return build(amount, new TextNode("not delivered"), new TextNode("CLOSED"));
    }

    private static PurchaseRefundCommand withReason(JsonNode reason) {
        return build(new DecimalNode(new BigDecimal("30.00")), reason, null);
    }

    private static PurchaseRefundCommand withStatus(JsonNode status) {
        return build(new DecimalNode(new BigDecimal("30.00")), new TextNode("not delivered"), status);
    }

    private static PurchaseRefundCommand build(JsonNode amount, JsonNode reason, JsonNode status) {
        return new PurchaseRefundCommand(UUID.randomUUID().toString(), "PURCHASE_REFUND_REQUESTED", MARKET, ORDER,
                HOLD_ID, STUDENT, COURSE, amount, reason, status);
    }

    private static CoinsLedgerEntryEntity debit(CoinMovementType type) {
        UUID actor = type == CoinMovementType.MANUAL_GRANT_DEBIT ? UUID.randomUUID() : null;
        ActorRole role = actor == null ? null : ActorRole.PROFESSOR;
        String note = actor == null ? null : "fixture";
        return CoinsLedgerEntryEntity.record(DEBIT_ID, ACCOUNT, new BigDecimal("-30.00"), new BigDecimal("70.00"),
                type, ORDER.toString(), null, actor, role, note, "system");
    }

    private static CoinsLedgerEntryEntity reversalEntry() {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT, new BigDecimal("30.00"),
                new BigDecimal("100.00"), CoinMovementType.COINS_REVERSAL, ORDER.toString(), DEBIT_ID,
                UUID.randomUUID(), ActorRole.SERVICE, "not delivered", "system");
    }
}
