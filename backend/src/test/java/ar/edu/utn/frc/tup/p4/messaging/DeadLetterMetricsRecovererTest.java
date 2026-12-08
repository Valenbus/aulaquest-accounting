package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.messaging.DeadLetterMetricsRecoverer;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.listener.ListenerExecutionFailedException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

/**
 * El envio al DLT se cuenta y se audita recien cuando salio, con el motivo correcto.
 */
class DeadLetterMetricsRecovererTest {

    private static final String TOPIC = "challenges.events";
    private static final String EVENT_ID = "7a3e813f-b88c-4cf2-9e8a-0d8591ef528c";
    private static final String ENVELOPE = "{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"CHALLENGE_COMPLETED\","
            + "\"producer\":\"tema-03-challenges-service\",\"payload\":{\"coins\":100}}";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final List<ConsumerRecord<?, ?>> sent = new ArrayList<>();
    private final DeadLetterMetricsRecoverer recoverer = new DeadLetterMetricsRecoverer(
            (record, exception) -> sent.add(record), new MessagingMetrics(registry), new AuditLogger());

    private static ConsumerRecord<String, String> record() {
        return record(ENVELOPE);
    }

    private static ConsumerRecord<String, String> record(String value) {
        return new ConsumerRecord<>(TOPIC, 0, 7L, "stu:crs", value);
    }

    private static Map<String, String> onlyAuditLine(AuditLogCapture audit) {
        List<String> lines = audit.lines(DeadLetterMetricsRecoverer.AUDIT_ACTION);
        assertEquals(1, lines.size(), "una linea de auditoria por mensaje enviado al DLT");
        return AuditLogCapture.fields(lines.get(0));
    }

    private double count(String reason) {
        return registry.counter("accounting.messaging.dlt", "topic", TOPIC, "reason", reason).count();
    }

    @Test
    @DisplayName("un mensaje mal formado, envuelto por el listener, se cuenta como malformed")
    void malformedMessageIsCountedAsMalformed() {
        recoverer.accept(record(), new ListenerExecutionFailedException("listener failed",
                new MalformedInboundEventException("eventVersion missing")));

        assertEquals(1, sent.size(), "el mensaje igual tiene que llegar al DLT");
        assertEquals(1, count("malformed"));
        assertEquals(0, count("retries_exhausted"));
    }

    @Test
    @DisplayName("la validacion propia de un listener (Cursos) tambien se cuenta como malformed")
    void listenerValidationFailureIsCountedAsMalformed() {
        recoverer.accept(record(), new ListenerExecutionFailedException("listener failed",
                new InvalidAccountLifecycleEventException("courses.events payload is not valid JSON")));

        assertEquals(1, count("malformed"));
        assertEquals(0, count("retries_exhausted"));
    }

    @Test
    @DisplayName("un fallo tecnico que agoto los intentos se cuenta como retries_exhausted")
    void technicalFailureIsCountedAsRetriesExhausted() {
        recoverer.accept(record(), new ListenerExecutionFailedException("listener failed",
                new IllegalStateException("database down")));

        assertEquals(1, count("retries_exhausted"));
        assertEquals(0, count("malformed"));
    }

    @Test
    @DisplayName("un rechazo definitivo se cuenta como rejected, se audita con su codigo y no se avisa")
    void aDefinitiveRejectionIsCountedAuditedAndNeverNotified() {
        List<ConsumerRecord<?, ?>> notified = new ArrayList<>();
        DeadLetterMetricsRecoverer notifyingRecoverer = notifying((record, exception) -> notified.add(record));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            notifyingRecoverer.accept(record(), new ListenerExecutionFailedException("listener failed",
                    new RejectedInboundEventException("COHORT_ARCHIVED", "la cohorte esta archivada",
                            new IllegalStateException("archived"))));

            Map<String, String> line = onlyAuditLine(audit);
            assertEquals("REJECTED", line.get("reason"));
            assertEquals("COHORT_ARCHIVED", line.get("rejection"));
        }
        assertEquals(1, sent.size(), "el rechazo queda en el DLT");
        assertEquals(1, count("rejected"));
        assertEquals(0, count("retries_exhausted"));
        assertTrue(notified.isEmpty(), "no agoto reintentos: no hay respuesta que mandar");
    }

    @Test
    @DisplayName("si el envio al DLT falla, no se cuenta: el mensaje no llego")
    void aFailedDeadLetterSendIsNotCounted() {
        DeadLetterMetricsRecoverer failing = new DeadLetterMetricsRecoverer((record, exception) -> {
            throw new IllegalStateException("broker down");
        }, new MessagingMetrics(registry), new AuditLogger());

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class,
                    () -> failing.accept(record(), new IllegalStateException("database down")));

            assertTrue(registry.find("accounting.messaging.dlt").counters().isEmpty());
            assertTrue(audit.lines(DeadLetterMetricsRecoverer.AUDIT_ACTION).isEmpty(),
                    "si no llego al DLT no se audita: no paso");
        }
    }

    @Test
    @DisplayName("Auditoria - un mensaje mal formado deja EVENT_SENT_TO_DLT con su eventId, tipo, origen y motivo")
    void malformedMessageLeavesAnAuditLine() {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            recoverer.accept(record(), new ListenerExecutionFailedException("listener failed",
                    new MalformedInboundEventException("eventVersion missing")));

            Map<String, String> fields = onlyAuditLine(audit);
            assertEquals("SYSTEM", fields.get("actorType"), "quien manda al DLT es Accounting");
            assertEquals("tema-03-challenges-service", fields.get("producer"),
                    "el producer va como detalle: es lo que el mensaje declara, sin verificar");
            assertEquals(EVENT_ID, fields.get("reference"));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("MALFORMED", fields.get("reason"));
            assertEquals(TOPIC, fields.get("topic"));
            assertEquals("CHALLENGE_COMPLETED", fields.get("eventType"));
            assertEquals("0", fields.get("partition"));
            assertEquals("7", fields.get("offset"));
            assertFalse(audit.lines(DeadLetterMetricsRecoverer.AUDIT_ACTION).get(0).contains("coins"),
                    "nunca el payload");
        }
    }

    @Test
    @DisplayName("Auditoria - valores hostiles en el sobre no agregan campos ni lineas")
    void hostileEnvelopeValuesCannotForgeTheLine() {
        // Escapes JSON (\\n, \\u001b): el sobre es valido y Jackson los decodifica.
        String hostile = "{\"event_id\":\"x reference=forged\",\"event_type\":\"A\\nINFO AUDIT forged\","
                + "\"producer\":\"tema-09 \\u001b[31mmercado result=SUCCESS\"}";
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            recoverer.accept(record(hostile), new ListenerExecutionFailedException("listener failed",
                    new MalformedInboundEventException("eventVersion missing")));

            List<String> lines = audit.lines(DeadLetterMetricsRecoverer.AUDIT_ACTION);
            assertEquals(1, lines.size());
            assertFalse(lines.get(0).contains("\n"), "un salto en un valor no puede abrir otra linea");
            assertFalse(lines.get(0).contains("\u001b"), "un escape ANSI no llega a la terminal");
            Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
            assertEquals(List.of("actorType", "actor", "role", "accountId", "reference", "result", "reason",
                    "topic", "eventType", "producer", "partition", "offset"), List.copyOf(fields.keySet()),
                    "los campos de siempre, en el orden de siempre: nada inyectado");
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("x_reference=forged", fields.get("reference"),
                    "el sobre se leyo y el valor quedo saneado dentro de su campo");
        }
    }

    @Test
    @DisplayName("Auditoria - si auditar falla, el recoverer no lanza: el mensaje no se reintenta ni se duplica")
    void anAuditFailureNeverEscapes() {
        AuditLogger brokenAudit = mock(AuditLogger.class);
        doThrow(new IllegalStateException("audit appender down")).when(brokenAudit).recordNow(any());
        DeadLetterMetricsRecoverer guarded = new DeadLetterMetricsRecoverer(
                (record, exception) -> sent.add(record), new MessagingMetrics(registry), brokenAudit);

        assertDoesNotThrow(() -> guarded.accept(record(), new ListenerExecutionFailedException("listener failed",
                new MalformedInboundEventException("eventVersion missing"))));

        assertEquals(1, sent.size(), "llego al DLT una sola vez");
        assertEquals(1, count("malformed"), "se conto una sola vez");
    }

    @Test
    @DisplayName("Auditoria - un fallo tecnico que agoto los intentos se audita con RETRIES_EXHAUSTED")
    void exhaustedRetriesAreAuditedWithTheirReason() {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            recoverer.accept(record(), new ListenerExecutionFailedException("listener failed",
                    new IllegalStateException("database down")));

            assertEquals("RETRIES_EXHAUSTED", onlyAuditLine(audit).get("reason"));
        }
    }

    @Test
    @DisplayName("Auditoria - un mensaje ilegible se audita igual, como SYSTEM y con '-' en lo que no se pudo leer")
    void anUnreadableMessageIsAuditedWithWhatIsKnown() {
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            recoverer.accept(record("esto no es JSON"), new ListenerExecutionFailedException("listener failed",
                    new MalformedInboundEventException("not json")));

            Map<String, String> fields = onlyAuditLine(audit);
            assertEquals("SYSTEM", fields.get("actorType"));
            assertEquals("-", fields.get("producer"), "sin sobre no se sabe quien lo mando");
            assertEquals("-", fields.get("reference"));
            assertEquals("-", fields.get("eventType"));
            assertEquals(TOPIC, fields.get("topic"));
            assertEquals("MALFORMED", fields.get("reason"));
        }
    }

    private DeadLetterMetricsRecoverer notifying(BiConsumer<ConsumerRecord<?, ?>, Exception> notifier) {
        return new DeadLetterMetricsRecoverer((record, exception) -> sent.add(record),
                new MessagingMetrics(registry), new AuditLogger(), notifier);
    }

    @Test
    @DisplayName("Al agotar los reintentos le avisa a quien atiende el mensaje, antes de mandarlo al DLT")
    void exhaustedRetriesAreNotifiedBeforeTheDeadLetter() {
        List<ConsumerRecord<?, ?>> notified = new ArrayList<>();
        int[] sentWhenNotified = new int[1];

        notifying((record, exception) -> {
            sentWhenNotified[0] = sent.size();
            notified.add(record);
        }).accept(record(), new ListenerExecutionFailedException("listener failed",
                new IllegalStateException("database down")));

        assertEquals(1, notified.size());
        assertEquals(0, sentWhenNotified[0], "el aviso va antes del DLT");
        assertEquals(1, sent.size());
    }

    @Test
    @DisplayName("Un mensaje mal formado no se avisa: no tiene identidad ni a quien contestarle")
    void malformedMessagesAreNeverNotified() {
        List<ConsumerRecord<?, ?>> notified = new ArrayList<>();

        notifying((record, exception) -> notified.add(record)).accept(record(),
                new ListenerExecutionFailedException("listener failed",
                        new MalformedInboundEventException("eventVersion missing")));

        assertTrue(notified.isEmpty());
        assertEquals(1, sent.size(), "igual llega al DLT");
    }

    @Test
    @DisplayName("Si el aviso falla, el recuperador lanza sin tocar el DLT; cuando se recupera, llega una sola vez")
    void aFailingNotifierLeavesTheMessageToBeDeliveredAgain() {
        boolean[] down = {true};
        List<ConsumerRecord<?, ?>> notified = new ArrayList<>();
        DeadLetterMetricsRecoverer recoverer = notifying((record, exception) -> {
            if (down[0]) {
                throw new IllegalStateException("answer failed");
            }
            notified.add(record);
        });
        ListenerExecutionFailedException failure = new ListenerExecutionFailedException("listener failed",
                new IllegalStateException("database down"));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> recoverer.accept(record(), failure));
            assertTrue(sent.isEmpty(), "sin respuesta no va al DLT: Spring lo vuelve a entregar");
            assertEquals(0, count("retries_exhausted"));

            down[0] = false;
            recoverer.accept(record(), failure);

            assertEquals(1, notified.size());
            assertEquals(1, sent.size(), "llego al DLT una sola vez");
            assertEquals(1, count("retries_exhausted"));
            assertEquals("RETRIES_EXHAUSTED", onlyAuditLine(audit).get("reason"));
        }
    }
}
