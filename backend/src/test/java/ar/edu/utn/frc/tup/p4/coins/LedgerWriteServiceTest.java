package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerEventPayload;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerPosting;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsDebitMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerWriteServiceImpl;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.event.Level;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Coordination tests of the append-only writer; persistence guarantees live in the H2 suite. */
@ExtendWith(MockitoExtension.class)
class LedgerWriteServiceTest {
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final CoinsLedgerRepository repository = mock(CoinsLedgerRepository.class);
    private final CoinsAccountPort accountPort = mock(CoinsAccountPort.class);
    private final OutboxEventPort outboxPort = mock(OutboxEventPort.class);

    private final LedgerWriteServiceImpl writer = new LedgerWriteServiceImpl(repository, accountPort, outboxPort,
            new MappersConfig().objectMapper(), new CoinsDebitMetrics(new SimpleMeterRegistry()));

    @Test
    void creditEntryEmitsBalanceCreditedWithExactPayload() throws Exception {
        UUID entryId = UUID.randomUUID();
        CoinsAccountHandleStub identity = identity(new BigDecimal("0.00"));
        when(accountPort.findById(ACCOUNT)).thenReturn(identity);

        CoinsLedgerEntryEntity entry = writer.recordEntry(creditDraft(entryId, new BigDecimal("25.50"),
                new BigDecimal("100.00"), "challenge-1"));

        assertEquals(entryId, entry.getId());
        verify(repository).insert(entry);
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        OutboxMessage message = captured.getValue();
        assertEquals("BALANCE_CREDITED", message.getEventType());
        assertEquals("COINS_LEDGER", message.getAggregateType());
        assertEquals("coins-student:coins-cohort", message.getPartitionKey());
        JsonNode payload = new MappersConfig().objectMapper().readTree(message.getPayload());
        assertEquals(0, new BigDecimal("25.50").compareTo(payload.get("amount").decimalValue()));
        assertEquals(0, new BigDecimal("100.00").compareTo(payload.get("total_balance").decimalValue()));
        assertEquals("CHALLENGE_CREDIT", payload.get("movement_type").asText());
        assertEquals("challenge-1", payload.get("source_reference_id").asText());
        assertEquals("coins-student", payload.get("student_id").asText());
        assertEquals("coins-cohort", payload.get("course_id").asText());
    }

    @Test
    void directPurchaseDebitEmitsBalanceDebited() {
        when(accountPort.lockById(ACCOUNT)).thenReturn(identity(new BigDecimal("60.00")));
        when(accountPort.findById(ACCOUNT)).thenReturn(identity(new BigDecimal("60.00")));

        CoinsLedgerEntryEntity entry = writer.appendDebitEntry(ACCOUNT, new BigDecimal("40.00"),
                CoinDebitType.DIRECT_PURCHASE_DEBIT, "order-7", null);

        assertEquals(0, new BigDecimal("-40.00").compareTo(entry.getAmount()));
        assertEquals(0, new BigDecimal("60.00").compareTo(entry.getBalanceAfter()));
        assertEquals(CoinMovementType.DIRECT_PURCHASE_DEBIT, entry.getMovementType());
        assertEquals("order-7", entry.getSourceReferenceId());
        assertEventType("BALANCE_DEBITED");
        verify(repository).insert(entry);
    }

    @Test
    void auctionDebitKeepsItsMovementType() {
        when(accountPort.lockById(ACCOUNT)).thenReturn(identity(new BigDecimal("60.00")));
        when(accountPort.findById(ACCOUNT)).thenReturn(identity(new BigDecimal("60.00")));

        CoinsLedgerEntryEntity entry = writer.appendDebitEntry(ACCOUNT, new BigDecimal("40.00"),
                CoinDebitType.AUCTION_WIN_DEBIT, "order-9", null);

        assertEquals(CoinMovementType.AUCTION_WIN_DEBIT, entry.getMovementType());
        assertEventType("BALANCE_DEBITED");
    }

    @Test
    void collectivePurchaseDebitIsNegativeAndEmitsBalanceDebited() {
        assertCollectiveDebit(CoinDebitType.COLLECTIVE_PURCHASE_DEBIT, CoinMovementType.COLLECTIVE_PURCHASE_DEBIT);
    }

    @Test
    void collectiveForfeitDebitIsNegativeAndEmitsBalanceDebited() {
        assertCollectiveDebit(CoinDebitType.COLLECTIVE_FORFEIT_DEBIT, CoinMovementType.COLLECTIVE_FORFEIT_DEBIT);
    }

    @Test
    void reversalOfADebitEmitsMovementReversedEvenWithPositiveAmount() {
        UUID original = UUID.randomUUID();
        UUID admin = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
        when(accountPort.findById(ACCOUNT)).thenReturn(identity(new BigDecimal("0.00")));
        LedgerEntryDraft draft = new LedgerEntryDraft(UUID.randomUUID(), ACCOUNT, new BigDecimal("40.00"),
                new BigDecimal("100.00"), CoinMovementType.COINS_REVERSAL, "order-7", original, admin,
                ActorRole.ADMIN, "Cancel repeated purchase", "admin-id", null);
        writer.recordEntry(draft);

        assertEventType("MOVEMENT_REVERSED");
    }

    @Test
    void reversalStoresItsFreeTextReasonButNeverPublishesItInTheEvent() throws Exception {
        UUID admin = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
        when(accountPort.findById(ACCOUNT)).thenReturn(identity(new BigDecimal("0.00")));
        LedgerEntryDraft draft = new LedgerEntryDraft(UUID.randomUUID(), ACCOUNT, new BigDecimal("40.00"),
                new BigDecimal("100.00"), CoinMovementType.COINS_REVERSAL, "order-7", UUID.randomUUID(), admin,
                ActorRole.ADMIN, "Motivo libre con datos personales", "admin-id", null);

        CoinsLedgerEntryEntity entry = writer.recordEntry(draft);

        // The reason stays in the ledger entry, which is the audit trail...
        assertEquals("Motivo libre con datos personales", entry.getDescription());
        // ...but the free text does not travel to the other teams on accounting.events.
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        JsonNode payload = new MappersConfig().objectMapper().readTree(captured.getValue().getPayload());
        assertFalse(payload.hasNonNull("description"));
        assertFalse(captured.getValue().getPayload().contains("datos personales"));
    }

    @Test
    void anAdjustmentWithoutTheRevisionOfItsRectificationIsRefusedBeforeTheInsert() {
        LedgerEntryDraft draft = new LedgerEntryDraft(UUID.randomUUID(), ACCOUNT, new BigDecimal("25.00"),
                new BigDecimal("125.00"), CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT, "challenge-1", null, null,
                null, null, SystemActor.SYSTEM_USER_ID, null);

        assertThrows(IllegalArgumentException.class, () -> writer.recordEntry(draft));
        verifyNoInteractions(repository, outboxPort);
    }

    @Test
    void anOrdinaryEntryStillPublishesItsDescription() throws Exception {
        when(accountPort.findById(ACCOUNT)).thenReturn(identity(new BigDecimal("0.00")));
        LedgerEntryDraft draft = new LedgerEntryDraft(UUID.randomUUID(), ACCOUNT, new BigDecimal("25.00"),
                new BigDecimal("125.00"), CoinMovementType.CHALLENGE_CREDIT, "challenge-1", null, null, null,
                "Desafio aprobado", SystemActor.SYSTEM_USER_ID, null);

        writer.recordEntry(draft);

        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        JsonNode payload = new MappersConfig().objectMapper().readTree(captured.getValue().getPayload());
        assertEquals("Desafio aprobado", payload.get("description").asText());
    }

    @Test
    void postWritesTheEntryThenMovesAndSavesTheBalance() {
        CoinsAccountHandleStub account = identity(new BigDecimal("100.00"));
        when(accountPort.findById(ACCOUNT)).thenReturn(account);

        CoinsLedgerEntryEntity entry = writer.post(account, creditDraft(UUID.randomUUID(), new BigDecimal("25.00"),
                new BigDecimal("125.00"), "challenge-1"));

        assertEquals(0, new BigDecimal("125.00").compareTo(entry.getBalanceAfter()));
        assertEquals(0, new BigDecimal("125.00").compareTo(account.getTotalBalance()));
        InOrder order = inOrder(repository, outboxPort, accountPort);
        order.verify(repository).insert(entry);
        order.verify(outboxPort).append(any());
        order.verify(accountPort).saveLocked(account);
    }

    @Test
    void postRejectsABalanceAfterThatDoesNotMatchTheAccountWithoutWriting() {
        CoinsAccountHandleStub account = identity(new BigDecimal("100.00"));

        try (LogCapture log = LogCapture.start(LedgerWriteServiceImpl.class, Level.ERROR)) {
            assertThrows(IllegalStateException.class, () -> writer.post(account,
                    creditDraft(UUID.randomUUID(), new BigDecimal("25.00"), new BigDecimal("120.00"), "c-1")));
            assertThrows(IllegalStateException.class, () -> writer.post(account,
                    creditDraft(UUID.randomUUID(), new BigDecimal("25.00"), null, "c-1")));
            assertEquals(2, log.messages().size());
            assertTrue(log.messages().get(0).startsWith("CRITICAL: "));
        }
        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
        verify(repository, never()).insert(any());
        verify(accountPort, never()).saveLocked(any());
    }

    @Test
    void postAllWritesEveryEntryAndSavesEveryBalanceOnce() {
        CoinsAccountHandleStub first = identity(new BigDecimal("100.00"));
        UUID otherId = UUID.randomUUID();
        CoinsAccountHandleStub second = new CoinsAccountHandleStub(otherId, "s-2", "coins-cohort", true,
                new BigDecimal("40.00"));
        when(accountPort.findById(ACCOUNT)).thenReturn(first);
        when(accountPort.findById(otherId)).thenReturn(second);

        List<CoinsLedgerEntryEntity> entries = writer.postAll(List.of(
                new LedgerPosting(first, creditDraft(UUID.randomUUID(), new BigDecimal("10.00"),
                        new BigDecimal("110.00"), "grant-1")),
                new LedgerPosting(second, draftOf(otherId, new BigDecimal("10.00"), new BigDecimal("50.00")))));

        assertEquals(2, entries.size());
        assertEquals(0, new BigDecimal("110.00").compareTo(first.getTotalBalance()));
        assertEquals(0, new BigDecimal("50.00").compareTo(second.getTotalBalance()));
        verify(repository, times(2)).insert(any());
        verify(accountPort, times(1)).saveAllLocked(List.of(first, second));
        verify(accountPort, never()).saveLocked(any());
    }

    @Test
    void postAllChecksEveryDraftBeforeWritingAny() {
        CoinsAccountHandleStub first = identity(new BigDecimal("100.00"));
        UUID otherId = UUID.randomUUID();
        CoinsAccountHandleStub second = new CoinsAccountHandleStub(otherId, "s-2", "coins-cohort", true,
                new BigDecimal("40.00"));

        // The second draft records a balance the movement does not leave: nothing is written.
        assertThrows(IllegalStateException.class, () -> writer.postAll(List.of(
                new LedgerPosting(first, creditDraft(UUID.randomUUID(), new BigDecimal("10.00"),
                        new BigDecimal("110.00"), "grant-1")),
                new LedgerPosting(second, draftOf(otherId, new BigDecimal("10.00"), new BigDecimal("99.00"))))));

        assertEquals(0, new BigDecimal("100.00").compareTo(first.getTotalBalance()));
        verify(repository, never()).insert(any());
        verify(accountPort, never()).saveAllLocked(any());
    }

    @Test
    void aDebitThatUncoversTheReservedBalanceIsRejectedBeforeTheEntry() {
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "coins-student", "coins-cohort", true,
                new BigDecimal("100.00"), new BigDecimal("80.00"));
        LedgerEntryDraft debit = new LedgerEntryDraft(UUID.randomUUID(), ACCOUNT, new BigDecimal("-30.00"),
                new BigDecimal("70.00"), CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT, "attempt-1", null, null, null,
                null, SystemActor.SYSTEM_USER_ID, null);

        try (LogCapture log = LogCapture.start(LedgerWriteServiceImpl.class, Level.ERROR)) {
            assertThrows(IllegalStateException.class, () -> writer.post(account, debit));
            assertEquals(1, log.messages().size());
            assertTrue(log.messages().get(0).startsWith("CRITICAL: "));
        }
        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
        verify(accountPort, never()).saveLocked(any());
    }

    @Test
    void postAllWritesNothingWhenALaterDebitUncoversTheReservedBalance() {
        CoinsAccountHandleStub first = identity(new BigDecimal("100.00"));
        UUID otherId = UUID.randomUUID();
        CoinsAccountHandleStub second = new CoinsAccountHandleStub(otherId, "s-2", "coins-cohort", true,
                new BigDecimal("100.00"), new BigDecimal("80.00"));
        LedgerEntryDraft debit = new LedgerEntryDraft(UUID.randomUUID(), otherId, new BigDecimal("-30.00"),
                new BigDecimal("70.00"), CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT, "grant-1", null, null, null,
                null, SystemActor.SYSTEM_USER_ID, null);

        // The first posting is valid: the batch is rejected before its entry too.
        assertThrows(IllegalStateException.class, () -> writer.postAll(List.of(
                new LedgerPosting(first, creditDraft(UUID.randomUUID(), new BigDecimal("10.00"),
                        new BigDecimal("110.00"), "grant-1")),
                new LedgerPosting(second, debit))));

        assertEquals(0, new BigDecimal("100.00").compareTo(first.getTotalBalance()));
        assertEquals(0, new BigDecimal("100.00").compareTo(second.getTotalBalance()));
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
        verify(accountPort, never()).saveAllLocked(any());
    }

    @Test
    void postAllRejectsTheSameAccountTwiceWithoutWriting() {
        CoinsAccountHandleStub account = identity(new BigDecimal("100.00"));

        // The second draft would be checked against the balance before the first one.
        assertThrows(IllegalArgumentException.class, () -> writer.postAll(List.of(
                new LedgerPosting(account, creditDraft(UUID.randomUUID(), new BigDecimal("10.00"),
                        new BigDecimal("110.00"), "grant-1")),
                new LedgerPosting(account, creditDraft(UUID.randomUUID(), new BigDecimal("10.00"),
                        new BigDecimal("110.00"), "grant-1")))));
        verify(repository, never()).insert(any());
        verify(accountPort, never()).saveAllLocked(any());
    }

    @Test
    void postRejectsAnEntryOfAnotherAccount() {
        CoinsAccountHandleStub other = new CoinsAccountHandleStub(UUID.randomUUID(), "s", "c", true,
                new BigDecimal("100.00"));

        assertThrows(IllegalArgumentException.class, () -> writer.post(other,
                creditDraft(UUID.randomUUID(), new BigDecimal("25.00"), new BigDecimal("125.00"), "c-1")));
        verify(repository, never()).insert(any());
    }

    @Test
    void postNeverMovesTheBalanceOfAnInvalidEntry() {
        CoinsAccountHandleStub account = identity(new BigDecimal("100.00"));

        assertThrows(RuntimeException.class, () -> writer.post(account,
                creditDraft(UUID.randomUUID(), new BigDecimal("-5.00"), new BigDecimal("95.00"), "c-1")));
        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
        verify(accountPort, never()).saveLocked(any());
    }

    // ---------------------------------------------------- postReversal (#517)

    @Test
    void postReversalWritesEveryEntryAndMovesTheBalanceOnceByTheNet() {
        // 150 with 60 reserved: the first step leaves 50, below the reservations,
        // and the second brings it to 90. Only the net counts (#552).
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "coins-student", "coins-cohort", true,
                new BigDecimal("150.00"), new BigDecimal("60.00"));
        when(accountPort.findById(ACCOUNT)).thenReturn(account);

        List<CoinsLedgerEntryEntity> entries = writer.postReversal(account, List.of(
                reversalDraft("-100.00", "50.00"), reversalDraft("40.00", "90.00")));

        assertEquals(2, entries.size());
        assertEquals(0, new BigDecimal("90.00").compareTo(account.getTotalBalance()));
        InOrder order = inOrder(repository, accountPort);
        order.verify(repository, times(2)).insert(any());
        order.verify(accountPort).saveLocked(account);
        verify(outboxPort, times(2)).append(any());
    }

    @Test
    void postReversalLetsANetThatAddsCoinsThroughOnAnAccountUnderItsReservations() {
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "coins-student", "coins-cohort", true,
                new BigDecimal("50.00"), new BigDecimal("80.00"));
        when(accountPort.findById(ACCOUNT)).thenReturn(account);

        writer.postReversal(account, List.of(reversalDraft("-20.00", "30.00"), reversalDraft("30.00", "60.00")));

        assertEquals(0, new BigDecimal("60.00").compareTo(account.getTotalBalance()));
    }

    @Test
    void postReversalChecksTheWholeChainBeforeWritingAny() {
        CoinsAccountHandleStub account = identity(new BigDecimal("100.00"));

        // The second draft does not follow the first: nothing is written.
        try (LogCapture log = LogCapture.start(LedgerWriteServiceImpl.class, Level.ERROR)) {
            assertThrows(IllegalStateException.class, () -> writer.postReversal(account, List.of(
                    reversalDraft("-10.00", "90.00"), reversalDraft("-10.00", "90.00"))));
            assertTrue(log.messages().get(0).startsWith("CRITICAL: "));
        }
        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
        verifyNoInteractions(repository, outboxPort);
        verify(accountPort, never()).saveLocked(any());
    }

    @Test
    void postReversalRejectsANetDebitThatUncoversTheReservedBalanceBeforeWriting() {
        CoinsAccountHandleStub account = new CoinsAccountHandleStub(ACCOUNT, "coins-student", "coins-cohort", true,
                new BigDecimal("100.00"), new BigDecimal("80.00"));

        try (LogCapture log = LogCapture.start(LedgerWriteServiceImpl.class, Level.ERROR)) {
            assertThrows(IllegalStateException.class, () -> writer.postReversal(account, List.of(
                    reversalDraft("10.00", "110.00"), reversalDraft("-40.00", "70.00"))));
            assertEquals(1, log.messages().size());
            assertTrue(log.messages().get(0).startsWith("CRITICAL: "));
        }
        assertEquals(0, new BigDecimal("100.00").compareTo(account.getTotalBalance()));
        verifyNoInteractions(repository, outboxPort);
        verify(accountPort, never()).saveLocked(any());
    }

    @Test
    void postReversalOnlyPostsReversalsOfItsAccount() {
        CoinsAccountHandleStub account = identity(new BigDecimal("100.00"));
        LedgerEntryDraft ofAnother = new LedgerEntryDraft(UUID.randomUUID(), UUID.randomUUID(),
                new BigDecimal("-10.00"), new BigDecimal("90.00"), CoinMovementType.COINS_REVERSAL, "attempt-1",
                UUID.randomUUID(), UUID.randomUUID(), ActorRole.ADMIN, "reason", "admin", null);

        assertThrows(IllegalArgumentException.class, () -> writer.postReversal(account, List.of()));
        // Any other movement goes through post, with the check of each step.
        assertThrows(IllegalArgumentException.class, () -> writer.postReversal(account, List.of(
                creditDraft(UUID.randomUUID(), new BigDecimal("10.00"), new BigDecimal("110.00"), "c-1"))));
        assertThrows(IllegalArgumentException.class, () -> writer.postReversal(account, List.of(ofAnother)));
        verifyNoInteractions(repository, outboxPort);
        verify(accountPort, never()).saveLocked(any());
    }

    private static LedgerEntryDraft reversalDraft(String amount, String balanceAfter) {
        UUID admin = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
        return new LedgerEntryDraft(UUID.randomUUID(), ACCOUNT, new BigDecimal(amount), new BigDecimal(balanceAfter),
                CoinMovementType.COINS_REVERSAL, "attempt-1", UUID.randomUUID(), admin, ActorRole.PROFESSOR,
                "Intento invalidado", admin.toString(), null);
    }

    @Test
    void debitRejectsNonPositiveMagnitude() {
        assertThrows(InvalidLedgerAmountException.class,
                () -> writer.appendDebitEntry(ACCOUNT, BigDecimal.ZERO, CoinDebitType.DIRECT_PURCHASE_DEBIT,
                        "order-7", null));
    }

    @Test
    void debitRejectsNullType() {
        assertThrows(IllegalArgumentException.class,
                () -> writer.appendDebitEntry(ACCOUNT, new BigDecimal("5.00"), null, "order-7", null));
    }

    @Test
    void debitRejectsNegativeResultingBalanceWithoutWriting() {
        when(accountPort.lockById(ACCOUNT)).thenReturn(identity(new BigDecimal("-5.00")));
        assertThrows(NegativeBalanceDebitException.class,
                () -> writer.appendDebitEntry(ACCOUNT, new BigDecimal("40.00"),
                        CoinDebitType.DIRECT_PURCHASE_DEBIT, "order-7", null));
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void ordinaryEntriesCarrySystemCreatorWhenWriterBuildsThem() {
        when(accountPort.lockById(ACCOUNT)).thenReturn(identity(new BigDecimal("100.00")));
        when(accountPort.findById(ACCOUNT)).thenReturn(identity(new BigDecimal("100.00")));
        CoinsLedgerEntryEntity entry = writer.appendDebitEntry(ACCOUNT, new BigDecimal("25.00"),
                CoinDebitType.DIRECT_PURCHASE_DEBIT, "order-1", null);
        assertEquals(SystemActor.SYSTEM_USER_ID, entry.getCreatedUser());
    }

    private CoinsAccountHandleStub identity(BigDecimal balance) {
        return new CoinsAccountHandleStub(ACCOUNT, "coins-student", "coins-cohort", true, balance);
    }

    private static LedgerEntryDraft draftOf(UUID accountId, BigDecimal amount, BigDecimal balance) {
        return new LedgerEntryDraft(UUID.randomUUID(), accountId, amount, balance, CoinMovementType.CHALLENGE_CREDIT,
                "grant-1", null, null, null, null, SystemActor.SYSTEM_USER_ID, null);
    }

    private LedgerEntryDraft creditDraft(UUID entryId, BigDecimal amount, BigDecimal balance, String ref) {
        return new LedgerEntryDraft(entryId, ACCOUNT, amount, balance, CoinMovementType.CHALLENGE_CREDIT,
                ref, null, null, null, null, SystemActor.SYSTEM_USER_ID, null);
    }

    private void assertCollectiveDebit(CoinDebitType type, CoinMovementType expected) {
        when(accountPort.lockById(ACCOUNT)).thenReturn(identity(new BigDecimal("60.00")));
        when(accountPort.findById(ACCOUNT)).thenReturn(identity(new BigDecimal("60.00")));

        CoinsLedgerEntryEntity entry = writer.appendDebitEntry(ACCOUNT, new BigDecimal("40.00"),
                type, "goal-3", null);

        assertEquals(0, new BigDecimal("-40.00").compareTo(entry.getAmount()));
        assertEquals(expected, entry.getMovementType());
        assertEquals("goal-3", entry.getSourceReferenceId());
        assertEventType("BALANCE_DEBITED");
        verify(repository).insert(entry);
    }

    private void assertEventType(String expected) {
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        assertEquals(expected, captured.getValue().getEventType());
    }
}
