package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor.Outcome;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundCommand;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyingCommand;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import ar.edu.utn.frc.tup.p4.services.messaging.SyncReply;
import ar.edu.utn.frc.tup.p4.services.messaging.SyncReplyingCommand;
import ar.edu.utn.frc.tup.p4.services.messaging.SyncResult;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.event.Level;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Flujo comun de los comandos con respuesta guardada: las dos transacciones, el
 * reenvio con el mismo eventId, la respuesta guardada vieja o rota y la defensa
 * contra una transaccion del llamador.
 */
class CommandReplyProcessorTest {

    private static final String EVENT_ID = UUID.randomUUID().toString();
    private static final InboundCommand COMMAND = new InboundCommand(EVENT_ID, "HOLD_CREATE_REQUESTED",
            "tema-09-market-service");

    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final CommandReplyProcessor processor = new CommandReplyProcessor(transactionManager, processedEvents,
            outbox, mapper);

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(processedEvents.saveResultPayload(anyString(), anyString())).thenReturn(1);
    }

    @Test
    void appliedCommandWritesItsReplyAndSavesItInOneTransaction() throws Exception {
        OutboxMessage reply = message("HOLD_CREATED");
        when(processedEvents.registerIfAbsent(EVENT_ID, "HOLD_CREATE_REQUESTED", "tema-09-market-service"))
                .thenReturn(1);

        Outcome outcome = processor.process(COMMAND, () -> reply);

        assertEquals(Outcome.APPLIED, outcome);
        verify(outbox).append(reply);
        assertEquals(StoredCommandReply.of(reply), savedReply());
        verify(transactionManager, times(1)).commit(any());
        verify(transactionManager, never()).rollback(any());
    }

    // HU133: every command locks the account and then reads; both transactions, the attempt and
    // the rejection, run in READ COMMITTED (CommandReplyReadCommittedMySqlIntegrationTest shows why).
    @Test
    void theAttemptAndTheRejectionRunInReadCommitted() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);

        processor.process(COMMAND, rejecting(message("HOLD_REJECTED")));

        ArgumentCaptor<TransactionDefinition> definitions = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager, times(2)).getTransaction(definitions.capture());
        for (TransactionDefinition definition : definitions.getAllValues()) {
            assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED, definition.getIsolationLevel());
        }
    }

    @Test
    void businessRejectionRollsBackTheAttemptAndAnswersInANewTransaction() throws Exception {
        OutboxMessage rejection = message("HOLD_REJECTED");
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);

        Outcome outcome = processor.process(COMMAND, rejecting(rejection));

        assertEquals(Outcome.REJECTED, outcome);
        verify(transactionManager, times(1)).rollback(any());
        verify(transactionManager, times(1)).commit(any());
        verify(processedEvents, times(2)).registerIfAbsent(EVENT_ID, "HOLD_CREATE_REQUESTED",
                "tema-09-market-service");
        verify(outbox, times(1)).append(any());
        verify(outbox).append(rejection);
        assertEquals(StoredCommandReply.of(rejection), savedReply());
    }

    @Test
    void redeliveryResendsTheSavedReplyWithItsEventIdWithoutRunningTheCommand() throws Exception {
        StoredCommandReply stored = StoredCommandReply.of(message("HOLD_CREATED"));
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        Outcome outcome = processor.process(COMMAND, () -> fail("a redelivered command never runs again"));

        assertEquals(Outcome.RESENT, outcome);
        assertTrue(outcome.isRedelivery());
        verify(outbox).resend(stored.toMessage());
        verify(outbox, never()).append(any());
        verify(processedEvents, never()).saveResultPayload(anyString(), anyString());
    }

    @Test
    void rejectionAlreadyAnsweredByAnotherDeliveryResendsThatReply() throws Exception {
        StoredCommandReply stored = StoredCommandReply.of(message("HOLD_REJECTED"));
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1, 0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));
        ReplyingCommand rejected = new ReplyingCommand() {
            @Override
            public OutboxMessage apply() {
                throw new CommandRejectedException("insufficient balance", null);
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                return fail("another delivery already answered the command");
            }
        };

        Outcome outcome = processor.process(COMMAND, rejected);

        assertEquals(Outcome.RESENT, outcome);
        verify(outbox).resend(stored.toMessage());
        verify(outbox, never()).append(any());
    }

    @Test
    void rejectAnswersWithoutAttemptingAnything() throws Exception {
        OutboxMessage rejection = message("HOLD_REJECTED");
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);

        Outcome outcome = processor.reject(COMMAND, () -> rejection);

        assertEquals(Outcome.REJECTED, outcome);
        verify(processedEvents, times(1)).registerIfAbsent(anyString(), anyString(), anyString());
        verify(outbox).append(rejection);
        assertEquals(StoredCommandReply.of(rejection), savedReply());
        verify(transactionManager, times(1)).commit(any());
    }

    @Test
    void savedReplyWithTheOldShapeIsNotResent() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of("{\"correlation_id\":\"x\"}"));

        try (LogCapture captured = LogCapture.start(CommandReplyProcessor.class, Level.WARN)) {
            Outcome outcome = processor.process(COMMAND, () -> fail("a redelivered command never runs again"));

            assertEquals(Outcome.NOT_RESENT, outcome);
            assertTrue(outcome.isRedelivery());
            assertEquals(1, captured.lines(Level.WARN).size());
            assertTrue(captured.lines(Level.WARN).get(0).message().contains(EVENT_ID));
        }
        verify(outbox, never()).resend(any());
        verify(outbox, never()).append(any());
    }

    @Test
    void incompleteSavedReplyIsATechnicalFailure() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of(
                "{\"event_id\":\"e\",\"event_type\":\"HOLD_CREATED\",\"aggregate_type\":\"COIN_HOLD\"}"));

        assertThrows(IllegalStateException.class, () -> processor.process(COMMAND, () -> message("HOLD_CREATED")));

        verify(outbox, never()).resend(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void unreadableSavedReplyIsATechnicalFailure() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of("not json"));

        assertThrows(IllegalStateException.class, () -> processor.process(COMMAND, () -> message("HOLD_CREATED")));

        verify(outbox, never()).resend(any());
    }

    @Test
    void registeredCommandWithoutSavedReplyIsATechnicalFailure() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> processor.process(COMMAND, () -> message("HOLD_CREATED")));

        verify(outbox, never()).resend(any());
    }

    @Test
    void technicalFailurePropagatesWithoutAnyReply() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);

        assertThrows(IllegalStateException.class, () -> processor.process(COMMAND, () -> {
            throw new IllegalStateException("database down");
        }));

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
        verifyNoInteractions(outbox);
        verify(processedEvents, never()).saveResultPayload(anyString(), anyString());
    }

    @Test
    void aReplyThatCannotBeSavedRollsTheAttemptBack() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(processedEvents.saveResultPayload(anyString(), anyString())).thenReturn(0);

        assertThrows(IllegalStateException.class, () -> processor.process(COMMAND, () -> message("HOLD_CREATED")));

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void aRejectionFromACommandWithoutRejectionsIsATechnicalFailure() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);

        assertThrows(IllegalStateException.class, () -> processor.process(COMMAND, () -> {
            throw new CommandRejectedException("unexpected", null);
        }));

        verify(outbox, never()).append(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    void callerTransactionIsRejectedBeforeWritingAnything() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(IllegalTransactionStateException.class,
                    () -> processor.process(COMMAND, () -> message("HOLD_CREATED")));
            assertThrows(IllegalTransactionStateException.class,
                    () -> processor.reject(COMMAND, () -> message("HOLD_REJECTED")));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(processedEvents, outbox);
        verify(transactionManager, never()).getTransaction(any());
    }

    @Test
    void onlyARedeliveryCountsAsOne() {
        List<Outcome> answered = List.of(Outcome.APPLIED, Outcome.REJECTED, Outcome.CONFLICT);
        answered.forEach(outcome -> assertFalse(outcome.isRedelivery(), outcome.name()));
    }

    @Test
    void appliedSyncCommandSavesReplyWithoutWritingToOutbox() throws Exception {
        OutboxMessage reply = message("HOLD_CREATED");
        when(processedEvents.registerIfAbsent(EVENT_ID, "HOLD_CREATE_REQUESTED", "tema-09-market-service"))
                .thenReturn(1);

        SyncResult<String> result = processor.processSync(COMMAND, new SyncReplyingCommand<String>() {
            @Override
            public SyncReply<String> apply() {
                return new SyncReply<>("success-data", reply);
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                return message("HOLD_REJECTED");
            }

            @Override
            public String deserializeSuccess(StoredCommandReply reply) {
                return "deserialized";
            }
        });

        assertEquals(Outcome.APPLIED, result.outcome());
        assertEquals("success-data", result.result());
        assertFalse(result.isRejection());
        assertFalse(result.isRedelivery());
        verify(outbox, never()).append(any());
        verify(outbox, never()).resend(any());
        assertEquals(StoredCommandReply.of(reply), savedReply());
        verify(transactionManager, times(1)).commit(any());
    }

    @Test
    void rejectedSyncCommandSavesRejectionWithoutWritingToOutbox() throws Exception {
        OutboxMessage rejection = message("HOLD_REJECTED");
        when(processedEvents.registerIfAbsent(EVENT_ID, "HOLD_CREATE_REQUESTED", "tema-09-market-service"))
                .thenReturn(1);

        SyncResult<String> result = processor.processSync(COMMAND, new SyncReplyingCommand<String>() {
            @Override
            public SyncReply<String> apply() {
                throw new CommandRejectedException("insufficient balance", null);
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rej) {
                return rejection;
            }

            @Override
            public String deserializeSuccess(StoredCommandReply reply) {
                return "deserialized";
            }
        });

        assertEquals(Outcome.REJECTED, result.outcome());
        assertTrue(result.isRejection());
        assertFalse(result.isRedelivery());
        verify(outbox, never()).append(any());
        verify(outbox, never()).resend(any());
        assertEquals(StoredCommandReply.of(rejection), savedReply());
        verify(transactionManager, times(2)).getTransaction(any());
    }

    @Test
    void redeliveredSyncCommandReturnsSavedResultWithoutWritingToOutbox() throws Exception {
        OutboxMessage reply = message("HOLD_CREATED");
        StoredCommandReply stored = StoredCommandReply.of(reply);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        SyncResult<String> result = processor.processSync(COMMAND, new SyncReplyingCommand<String>() {
            @Override
            public SyncReply<String> apply() {
                fail("apply should not be called on redelivery");
                return null;
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                fail("rejectionReply should not be called on redelivery");
                return null;
            }

            @Override
            public String deserializeSuccess(StoredCommandReply r) {
                return "from-saved";
            }
        });

        assertEquals(Outcome.RESENT, result.outcome());
        assertEquals("from-saved", result.result());
        assertFalse(result.isRejection());
        assertTrue(result.isRedelivery());
        verify(outbox, never()).append(any());
        verify(outbox, never()).resend(any());
    }

    @Test
    void redeliveredRejectedSyncCommandReturnsSavedRejectionWithoutWritingToOutbox() throws Exception {
        OutboxMessage rejection = message("HOLD_REJECTED");
        StoredCommandReply stored = StoredCommandReply.of(rejection);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        SyncResult<String> result = processor.processSync(COMMAND, new SyncReplyingCommand<String>() {
            @Override
            public SyncReply<String> apply() {
                fail("apply should not be called on redelivery");
                return null;
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException r) {
                fail("rejectionReply should not be called on redelivery");
                return null;
            }

            @Override
            public String deserializeSuccess(StoredCommandReply r) {
                fail("deserializeSuccess should not be called on rejection redelivery");
                return null;
            }
        });

        assertEquals(Outcome.RESENT, result.outcome());
        assertTrue(result.isRejection());
        assertTrue(result.isRedelivery());
        verify(outbox, never()).append(any());
        verify(outbox, never()).resend(any());
    }

    @Test
    void syncCommandDetectsIncompatibleReplyAndReturnsConflictOutcome() throws Exception {
        OutboxMessage incompatible = message("HOLD_CONFIRMED");
        StoredCommandReply stored = StoredCommandReply.of(incompatible);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT_ID)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        SyncResult<String> result = processor.processSync(COMMAND, new SyncReplyingCommand<String>() {
            @Override
            public SyncReply<String> apply() {
                fail("apply should not be called on redelivery");
                return null;
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException r) {
                fail("rejectionReply should not be called on redelivery");
                return null;
            }

            @Override
            public String deserializeSuccess(StoredCommandReply r) {
                fail("deserializeSuccess should not be called on conflict");
                return null;
            }

            @Override
            public boolean isCompatibleReply(StoredCommandReply reply) {
                return false;
            }
        });

        assertEquals(Outcome.CONFLICT, result.outcome());
        assertTrue(result.isConflict());
        // A reused id is another request, not a redelivery (review of #499).
        assertFalse(result.isRedelivery());
        assertEquals(stored, result.storedReply());
    }

    @Test
    void syncCommandWithActiveTransactionFailsBeforeAnything() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            assertThrows(IllegalTransactionStateException.class,
                    () -> processor.processSync(COMMAND, mock(SyncReplyingCommand.class)));
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
        }
        verifyNoInteractions(processedEvents, outbox);
        verify(transactionManager, never()).getTransaction(any());
    }

    private StoredCommandReply savedReply() throws Exception {
        ArgumentCaptor<String> saved = ArgumentCaptor.forClass(String.class);
        verify(processedEvents).saveResultPayload(eq(EVENT_ID), saved.capture());
        return mapper.readValue(saved.getValue(), StoredCommandReply.class);
    }

    private static ReplyingCommand rejecting(OutboxMessage rejectionReply) {
        return new ReplyingCommand() {
            @Override
            public OutboxMessage apply() {
                throw new CommandRejectedException("insufficient balance", null);
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                assertEquals("insufficient balance", rejection.getMessage());
                return rejectionReply;
            }
        };
    }

    private static OutboxMessage message(String eventType) {
        return OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .eventType(eventType)
                .aggregateType("COIN_HOLD")
                .aggregateId(UUID.randomUUID().toString())
                .partitionKey("s1:c1")
                .payload("{\"correlation_id\":\"" + EVENT_ID + "\"}")
                .build();
    }
}
