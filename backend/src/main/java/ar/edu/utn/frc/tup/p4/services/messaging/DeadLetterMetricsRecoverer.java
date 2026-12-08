package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.DeadLetterReason;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;

/**
 * Manda el mensaje al DLT con el recuperador de siempre y, recien cuando el
 * envio salio bien, lo cuenta en accounting.messaging.dlt, lo avisa en un
 * WARN y deja una linea EVENT_SENT_TO_DLT en accounting.audit. Si agoto los
 * reintentos, antes del DLT se lo avisa a quien lo atiende para que conteste;
 * si esa respuesta falla, no va al DLT y Spring lo vuelve a entregar.
 */
@Slf4j
public class DeadLetterMetricsRecoverer implements ConsumerRecordRecoverer {

    /** Accion de auditoria de un mensaje mandado al DLT. */
    public static final String AUDIT_ACTION = "EVENT_SENT_TO_DLT";

    /** Lee el sobre solo para sacar eventId, eventType y producer. */
    private static final ObjectMapper ENVELOPE_READER = new ObjectMapper();

    /** Recuperador que publica en el Dead Letter Topic. */
    private final ConsumerRecordRecoverer delegate;

    /** Metricas de mensajeria. */
    private final MessagingMetrics metrics;

    /** Linea de auditoria de cada mensaje mandado al DLT. */
    private final AuditLogger auditLogger;

    /** Avisa a quien atiende el mensaje que agoto los reintentos. */
    private final BiConsumer<ConsumerRecord<?, ?>, Exception> exhaustedNotifier;

    /**
     * Envuelve al recuperador que publica en el DLT, sin avisar a nadie.
     * @param deadLetterRecoverer recuperador que publica en el DLT
     * @param messagingMetrics metricas de mensajeria
     * @param audit auditoria de Accounting
     */
    public DeadLetterMetricsRecoverer(ConsumerRecordRecoverer deadLetterRecoverer,
                                      MessagingMetrics messagingMetrics, AuditLogger audit) {
        this(deadLetterRecoverer, messagingMetrics, audit, (record, exception) -> { });
    }

    /**
     * Envuelve al recuperador del DLT y avisa si se agotan los reintentos.
     * @param deadLetterRecoverer recuperador que publica en el DLT
     * @param messagingMetrics metricas de mensajeria
     * @param audit auditoria de Accounting
     * @param notifier se llama al agotar reintentos, nunca con un mal formado
     */
    public DeadLetterMetricsRecoverer(ConsumerRecordRecoverer deadLetterRecoverer,
                                      MessagingMetrics messagingMetrics, AuditLogger audit,
                                      BiConsumer<ConsumerRecord<?, ?>, Exception> notifier) {
        this.delegate = Objects.requireNonNull(deadLetterRecoverer, "deadLetterRecoverer");
        this.metrics = Objects.requireNonNull(messagingMetrics, "messagingMetrics");
        this.auditLogger = Objects.requireNonNull(audit, "auditLogger");
        this.exhaustedNotifier = Objects.requireNonNull(notifier, "notifier");
    }

    /**
     * Publica el mensaje en su DLT, lo cuenta con su motivo y lo audita.
     * @param record mensaje que no se pudo procesar
     * @param exception por que no se pudo
     */
    // Spring Kafka (4.0.0) llama al manejador de errores, y con el a este
    // recuperador, antes de afterRecord: la traza que abrio el interceptor sigue
    // en el MDC y el WARN ya la lleva. KafkaDeadLetterTest lo detecta si cambia.
    @Override
    public void accept(ConsumerRecord<?, ?> record, Exception exception) {
        Optional<RejectedInboundEventException> rejected = RejectedInboundEventException.findIn(exception);
        DeadLetterReason reason = reasonOf(exception, rejected);
        if (reason == DeadLetterReason.RETRIES_EXHAUSTED) {
            // La respuesta va antes del DLT y lo que falle sube:
            // Spring no confirma el offset y lo vuelve a entregar,
            // asi nunca queda en el DLT sin su respuesta guardada.
            exhaustedNotifier.accept(record, exception);
        }
        delegate.accept(record, exception);
        metrics.deadLetter(record.topic(), reason);
        if (rejected.isPresent()) {
            // Un rechazo de negocio se explica solo: el motivo va en palabras simples.
            log.warn("Mensaje de {} (particion {}, offset {}) enviado al DLT: {} {}: {}", record.topic(),
                    record.partition(), record.offset(), reason, rejected.get().getRejection(),
                    rejected.get().getMessage());
        } else {
            log.warn("Mensaje de {} (particion {}, offset {}) enviado al DLT: {}", record.topic(),
                    record.partition(), record.offset(), reason);
        }
        audit(record, reason, rejected.map(RejectedInboundEventException::getRejection).orElse(null));
    }

    // El mensaje ya esta en el DLT y ya se conto: si auditar fallara y la
    // excepcion saliera de aca, Spring lo reintentaria y lo duplicaria.
    // Sin transaccion de negocio detras: recordNow escribe en el momento.
    private void audit(ConsumerRecord<?, ?> record, DeadLetterReason reason, String rejection) {
        try {
            auditLogger.recordNow(auditEvent(record, reason, rejection));
        } catch (RuntimeException failure) {
            log.error("No se pudo auditar el mensaje de {} (particion {}, offset {}) enviado al DLT",
                    record.topic(), record.partition(), record.offset(), failure);
        }
    }

    // Quien manda al DLT es Accounting: el actor es SYSTEM. El producer va como
    // detalle porque es lo que el mensaje declara, sin verificar (justo un mal
    // formado no paso la validacion). Lo ilegible sale como "-". Nunca el payload.
    // Un rechazo suma su codigo (rejection), de un conjunto fijo del codigo.
    private static AuditEvent auditEvent(ConsumerRecord<?, ?> record, DeadLetterReason reason, String rejection) {
        JsonNode envelope = envelopeOf(record.value());
        AuditEvent.Builder event = AuditEvent.of(AUDIT_ACTION, AuditActor.system(), AuditResult.REJECTED)
                .reference(text(envelope, "event_id"))
                .reason(reason)
                .detail("topic", record.topic())
                .detail("eventType", text(envelope, "event_type"))
                .detail("producer", text(envelope, "producer"))
                .detail("partition", record.partition())
                .detail("offset", record.offset());
        if (rejection != null) {
            event.detail("rejection", rejection);
        }
        return event.build();
    }

    private static JsonNode envelopeOf(Object value) {
        if (!(value instanceof String raw)) {
            return null;
        }
        try {
            return ENVELOPE_READER.readTree(raw);
        } catch (JsonProcessingException unreadable) {
            return null;
        }
    }

    private static String text(JsonNode envelope, String field) {
        if (envelope == null) {
            return null;
        }
        JsonNode node = envelope.path(field);
        return node.isTextual() && !node.asText().isBlank() ? node.asText() : null;
    }

    // Llega envuelta en ListenerExecutionFailedException: se busca en las causas.
    // Misma lista que el manejador de errores no reintenta.
    private static boolean isMalformed(Throwable exception) {
        return MalformedInboundFailures.isMalformed(exception);
    }

    // Mal formado primero: si un rechazo envolviera uno, sigue siendo un dato roto.
    private static DeadLetterReason reasonOf(Throwable exception, Optional<RejectedInboundEventException> rejected) {
        if (isMalformed(exception)) {
            return DeadLetterReason.MALFORMED;
        }
        return rejected.isPresent() ? DeadLetterReason.REJECTED : DeadLetterReason.RETRIES_EXHAUSTED;
    }
}
