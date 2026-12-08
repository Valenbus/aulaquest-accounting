package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.services.impl.accounts.CohortArchiveLookupImpl;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.dtos.coins.StoredCoinGrant;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortArchiveJobRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerPosting;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantWriter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The configuration, the replay and how the balances are saved: what does not need a database.
 * The writing is in its MySQL test.
 */
class CoinGrantWriterTest {

    private static final Set<ActorRole> ROLES = EnumSet.of(ActorRole.PROFESSOR);
    private static final Set<CoinGrantTarget> ALL_TARGETS = EnumSet.allOf(CoinGrantTarget.class);
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000b2";

    private final CoinsAccountPort accounts = mock(CoinsAccountPort.class);
    private final ProcessedEventRepository idempotency = mock(ProcessedEventRepository.class);
    private final CohortArchiveJobRepository archives = mock(CohortArchiveJobRepository.class);
    private final LedgerWriteService ledger = mock(LedgerWriteService.class);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private BigDecimal limit = new BigDecimal("1000000");

    private CoinGrantWriter writer(CoinGrantProperties properties, int registered) {
        when(idempotency.registerIfAbsent(any(), any(), any())).thenReturn(registered);
        return new CoinGrantWriter(accounts, ledger, idempotency, new CohortArchiveLookupImpl(archives), properties,
                () -> limit, mock(AuditLogger.class), mapper);
    }

    private static CoinGrantProperties open() {
        return new CoinGrantProperties(ROLES, ALL_TARGETS, true, null);
    }

    private static CoinGrantCommand command(CoinGrantOperation operation, String amount, CoinGrantTarget target) {
        List<String> students = target == CoinGrantTarget.ALL_ACTIVE ? List.of() : List.of(STUDENT);
        return new CoinGrantCommand(UUID.randomUUID(), "cohort-1", operation, new BigDecimal(amount), "r", target,
                students, UUID.randomUUID(), ActorRole.PROFESSOR);
    }

    private void assertRejected(CoinGrantRejection expected, CoinGrantWriter writer, CoinGrantCommand command) {
        CoinGrantRejectedException rejected = assertThrows(CoinGrantRejectedException.class,
                () -> writer.apply(command));
        assertEquals(expected, rejected.getRejection());
    }

    private void stored(String payload) {
        when(idempotency.findResultPayload(any())).thenReturn(Optional.ofNullable(payload));
    }

    @Test
    void aDebitIsRefusedWhileTurnedOff() {
        assertRejected(CoinGrantRejection.DEBIT_DISABLED,
                writer(new CoinGrantProperties(ROLES, ALL_TARGETS, false, null), 1),
                command(CoinGrantOperation.DEBIT, "1.00", CoinGrantTarget.SINGLE));
        verifyNoInteractions(accounts);
    }

    @Test
    void aTargetTurnedOffIsRefused() {
        assertRejected(CoinGrantRejection.TARGET_NOT_ALLOWED,
                writer(new CoinGrantProperties(ROLES, EnumSet.of(CoinGrantTarget.SINGLE), false, null), 1),
                command(CoinGrantOperation.CREDIT, "1.00", CoinGrantTarget.ALL_ACTIVE));
        verifyNoInteractions(accounts);
    }

    @Test
    void anAmountOverTheLimitIsRefused() {
        limit = new BigDecimal("100");
        assertRejected(CoinGrantRejection.AMOUNT_LIMIT_EXCEEDED,
                writer(new CoinGrantProperties(ROLES, ALL_TARGETS, false, null), 1),
                command(CoinGrantOperation.CREDIT, "100.01", CoinGrantTarget.SINGLE));
        verifyNoInteractions(accounts);
    }

    @Test
    void tooManyListedStudentsAreRefusedBeforeReadingAnyAccount() {
        CoinGrantCommand command = new CoinGrantCommand(UUID.randomUUID(), "cohort-1", CoinGrantOperation.CREDIT,
                BigDecimal.ONE, "r", CoinGrantTarget.SELECTED, List.of(STUDENT, UUID.randomUUID().toString()),
                UUID.randomUUID(), ActorRole.PROFESSOR);

        assertRejected(CoinGrantRejection.TOO_MANY_STUDENTS,
                writer(new CoinGrantProperties(ROLES, ALL_TARGETS, false, 1), 1), command);
        verifyNoInteractions(accounts);
    }

    @Test
    void aCohortOverTheLimitIsRefusedWithoutLockingAnyAccount() {
        CoinsAccountHandle active = mock(CoinsAccountHandle.class);
        when(active.isActive()).thenReturn(true);
        when(accounts.findAccountIdsByCohort(eq("cohort-1"), any(), anyInt()))
                .thenReturn(List.of(UUID.randomUUID(), UUID.randomUUID()));
        when(accounts.findById(any())).thenReturn(active);

        assertRejected(CoinGrantRejection.TOO_MANY_STUDENTS,
                writer(new CoinGrantProperties(ROLES, ALL_TARGETS, false, 1), 1),
                command(CoinGrantOperation.CREDIT, "1.00", CoinGrantTarget.ALL_ACTIVE));
        verify(accounts, never()).lockById(any());
    }

    @Test
    void theLimitOfTheAmountIsInclusive() {
        limit = new BigDecimal("100");
        CoinGrantWriter writer = writer(new CoinGrantProperties(ROLES, ALL_TARGETS, false, null), 1);

        // Past the limit, up to the next rule: the student has no account.
        assertRejected(CoinGrantRejection.NO_ELIGIBLE_STUDENTS, writer,
                command(CoinGrantOperation.CREDIT, "100.00", CoinGrantTarget.SINGLE));
    }

    @Test
    void aRetryAnswersEvenIfTheConfigurationChangedSince() throws JsonProcessingException {
        CoinGrantCommand command = command(CoinGrantOperation.DEBIT, "1.00", CoinGrantTarget.SINGLE);
        stored(mapper.writeValueAsString(new StoredCoinGrant(command.fingerprint(), null)));

        limit = BigDecimal.ONE.movePointLeft(1);
        assertTrue(writer(new CoinGrantProperties(ROLES, EnumSet.of(CoinGrantTarget.SELECTED), false, null), 0)
                .apply(command).replayed());
    }

    @Test
    void anIdOfAKafkaMessageWithoutAnAnswerIsAConflict() {
        stored(null);

        assertRejected(CoinGrantRejection.ID_CONFLICT, writer(open(), 0),
                command(CoinGrantOperation.CREDIT, "1.00", CoinGrantTarget.SINGLE));
    }

    @Test
    void anIdOfACommandWithAnotherAnswerIsAConflict() {
        stored("{\"event_type\": \"HOLD_CREATED\"}");

        assertRejected(CoinGrantRejection.ID_CONFLICT, writer(open(), 0),
                command(CoinGrantOperation.CREDIT, "1.00", CoinGrantTarget.SINGLE));
    }

    @Test
    void everyBalanceIsSavedOnceTogetherAndNeverOneByOne() {
        String other = "00000000-0000-4000-8000-0000000000b3";
        // Listed first, but with the higher id: the batch comes back reversed.
        CoinsAccountHandle first = recipient(STUDENT, UUID.fromString("ffffffff-0000-4000-8000-000000000001"));
        CoinsAccountHandle second = recipient(other, UUID.fromString("00000000-0000-4000-8000-000000000002"));
        CoinsLedgerEntryEntity entry = mock(CoinsLedgerEntryEntity.class);
        when(entry.getId()).thenReturn(UUID.randomUUID());
        when(ledger.postAll(any())).thenReturn(List.of(entry, entry));
        CoinGrantCommand command = new CoinGrantCommand(UUID.randomUUID(), "cohort-1", CoinGrantOperation.CREDIT,
                BigDecimal.TEN, "r", CoinGrantTarget.SELECTED, List.of(STUDENT, other), UUID.randomUUID(),
                ActorRole.PROFESSOR);

        writer(open(), 1).apply(command);

        // postAll saves every balance once (LedgerWriteServiceTest), so the
        // writer never posts nor saves one account at a time.
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LedgerPosting>> batch = ArgumentCaptor.forClass(List.class);
        verify(ledger, times(1)).postAll(batch.capture());
        List<CoinsAccountHandle> posted = batch.getValue().stream().map(LedgerPosting::account).toList();
        assertEquals(Set.of(first, second), Set.copyOf(posted));
        assertEquals(2, posted.size());
        // Locked by account id, so two concurrent grants never wait on each
        // other: the batch keeps that order, not the order of the request.
        assertEquals(List.of(second, first), posted);
        verify(ledger, never()).post(any(), any());
        verify(accounts, never()).saveLocked(any());
    }

    private CoinsAccountHandle recipient(String student, UUID accountId) {
        CoinsAccountHandle account = mock(CoinsAccountHandle.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(account.getStudentId()).thenReturn(student);
        when(account.isActive()).thenReturn(true);
        when(account.getTotalBalance()).thenReturn(BigDecimal.ZERO);
        when(account.getReservedBalance()).thenReturn(BigDecimal.ZERO);
        when(accounts.findAccountIdByKey(student, "cohort-1")).thenReturn(Optional.of(accountId));
        when(accounts.lockById(accountId)).thenReturn(account);
        return account;
    }
}
