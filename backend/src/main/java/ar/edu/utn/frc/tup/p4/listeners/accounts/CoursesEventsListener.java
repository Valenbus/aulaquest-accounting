package ar.edu.utn.frc.tup.p4.listeners.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortArchivedEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAcceptance;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.messaging.MalformedInboundFailures;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.InboundResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import lombok.RequiredArgsConstructor;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.format.DateTimeParseException;

// courses.events es compartido: los eventos de cohorte y de profesores que no
// son de Accounting se ignoran y se confirman (no van al DLT). Alta, baja y
// archivado nunca se descartan: si un puerto no esta disponible (por ejemplo,
// por un flag apagado) o falla el procesamiento, quedan guardados (DLT o
// cohort_archive_jobs) para no perder ninguna baja.
// La idempotencia y la transaccion viven en los casos de uso: el listener
// solo traduce el sobre de Cursos y no toma decisiones de negocio.
/**
 * Unico consumer de courses.events: alta, baja y archivado de cuentas.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
// One branch per course event and per malformed envelope is the listener's job;
// moving the parsing out would scatter the contract it has to enforce.
@SuppressWarnings("PMD.GodClass")
public class CoursesEventsListener {
    /** Log del listener. */
    private static final Logger LOGGER = LoggerFactory.getLogger(CoursesEventsListener.class);
    /** Alta de matricula: abre o reactiva la cuenta. */
    private static final String ENROLLED = "STUDENT_ENROLLED";
    /** Baja de matricula: desactiva una cuenta. */
    private static final String UNENROLLED = "STUDENT_UNENROLLED";
    /** Cohorte archivada: baja definitiva de todas sus cuentas. */
    private static final String ARCHIVED = "COURSE_COHORT_ARCHIVED";
    /** Campo del sobre con el id del evento. */
    private static final String EVENT_ID = "event_id";
    /** Campo del sobre con el productor. */
    private static final String PRODUCER = "producer";
    /** Campo del payload con la matricula. */
    private static final String ENROLLMENT_ID = "enrollment_id";
    /** Campo del payload con la cohorte. */
    private static final String COHORT_ID = "course_cohort_id";
    /** Rechazo: la cohorte se archivo y ya no admite altas ni reactivaciones. */
    static final String COHORT_ARCHIVED = "COHORT_ARCHIVED";
    /** Rechazo: la baja es de una cuenta que Accounting nunca abrio. */
    static final String ACCOUNT_NOT_FOUND = "ACCOUNT_NOT_FOUND";

    /** Caso de uso de alta, baja y reactivacion de cuentas. */
    private final AccountLifecycleService lifecycle;
    /** Aceptacion durable del archivado de una cohorte. */
    private final CohortArchiveControl archive;
    /** Lectura del sobre crudo. */
    private final ObjectMapper objectMapper;
    /** Cuenta el resultado de cada mensaje. */
    private final MessagingMetrics metrics;
    // Lote chico: cada alta espera a Cursos por PAR-12
    // (MessagingProperties.coursesMaxPollRecords).
    /**
     * Despacha alta, baja o archivado; ignora el resto del topico.
     * @param record mensaje como llego, con su header organization_id si lo trae
     */
    @KafkaListener(topics = "${accounting.messaging.courses-topic:courses.events}",
            concurrency = "${accounting.messaging.courses-concurrency:1}",
            properties = "max.poll.records=${accounting.messaging.courses-max-poll-records:10}")
    public void onCourseRecord(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(OrganizationContext.KAFKA_HEADER);
        // OBS-03: el mismo contador de entrada que los demas topicos, asi una caida
        // o un atasco de courses.events (las altas de cuenta) se ve en el dashboard.
        // Un fallo tecnico se cuenta en cada intento, como en InboundEventsListener.
        InboundResult result = InboundResult.FAILED;
        try {
            boolean handled = route(record.value(), header == null || header.value() == null ? null
                    : new String(header.value(), StandardCharsets.UTF_8));
            result = handled ? InboundResult.HANDLED : InboundResult.IGNORED;
        } catch (RuntimeException e) {
            if (MalformedInboundFailures.isMalformed(e)) {
                result = InboundResult.MALFORMED;
            }
            throw e;
        } finally {
            metrics.inbound(record.topic(), result);
        }
    }

    /**
     * Despacha alta, baja o archivado de un sobre sin header de organizacion.
     * @param rawPayload sobre JSON tal como lo publica Cursos
     */
    public void onCourseEvent(String rawPayload) {
        onCourseEvent(rawPayload, null);
    }

    /**
     * Despacha alta, baja o archivado dentro de la organizacion del mensaje.
     * @param rawPayload sobre JSON tal como lo publica Cursos
     * @param organizationHeader header organization_id del mensaje, o null
     */
    public void onCourseEvent(String rawPayload, String organizationHeader) {
        route(rawPayload, organizationHeader);
    }

    // true si lo atendio, false si es de un tipo que Accounting no atiende.
    private boolean route(String rawPayload, String organizationHeader) {
        JsonNode envelope = readTree(rawPayload);
        String eventType = envelope.path("event_type").asText(null);
        if (eventType == null || eventType.isBlank()) {
            throw new InvalidAccountLifecycleEventException("Missing event_type in courses.events envelope");
        }
        if (!ENROLLED.equals(eventType) && !UNENROLLED.equals(eventType) && !ARCHIVED.equals(eventType)) {
            LOGGER.debug("Skipping courses event eventType={}: not for Accounting", eventType);
            return false;
        }
        requireValidEnvelope(envelope, eventType);
        JsonNode payload = envelope.path("payload");
        // Courses anchors a cohort to its organization: an account is born in it.
        try (OrganizationContext.Scope ignored =
                     OrganizationContext.open(organizationOf(envelope, organizationHeader, eventType))) {
            if (ENROLLED.equals(eventType)) {
                enroll(envelope, payload, eventType);
            } else if (UNENROLLED.equals(eventType)) {
                unenroll(envelope, payload, eventType);
            } else {
                archiveCohort(envelope, payload, eventType);
            }
        }
        return true;
    }

    // Without a valid organization there is no account to touch: a malformed
    // message, straight to the DLT, never one read as another organization's.
    private String organizationOf(JsonNode envelope, String header, String eventType) {
        JsonNode field = envelope.path(OrganizationContext.KAFKA_HEADER);
        String envelopeOrganization = null;
        if (!field.isMissingNode() && !field.isNull()) {
            if (!field.isTextual() || !OrganizationContext.isValid(field.asText())) {
                throw invalidOrganization(eventType);
            }
            envelopeOrganization = field.asText();
        }
        if (header != null && !OrganizationContext.isValid(header)) {
            throw invalidOrganization(eventType);
        }
        if (header != null && envelopeOrganization != null && !header.equalsIgnoreCase(envelopeOrganization)) {
            throw invalidOrganization(eventType);
        }
        String organization = header == null ? envelopeOrganization : header;
        if (organization == null) {
            throw invalidOrganization(eventType);
        }
        return organization;
    }

    private static InvalidAccountLifecycleEventException invalidOrganization(String eventType) {
        return new InvalidAccountLifecycleEventException(eventType + " organization_id is missing, not a UUID "
                + "or contradictory");
    }

    // Una version desconocida puede cambiar la forma del payload: leerla como
    // la 1 abriria o daria de baja cuentas con datos mal interpretados. Va al
    // DLT (no se descarta), igual que un eventId que no es UUID (contrato v3).
    private static void requireValidEnvelope(JsonNode envelope, String eventType) {
        if (!EnvelopeContract.hasUuidEventId(envelope)) {
            throw new InvalidAccountLifecycleEventException(eventType + " event_id must be a UUID");
        }
        if (!EnvelopeContract.hasSupportedVersion(envelope)) {
            throw new InvalidAccountLifecycleEventException("Unsupported " + eventType + " event_version "
                    + EnvelopeContract.describeVersion(envelope) + "; supported: "
                    + EnvelopeContract.SUPPORTED_VERSION);
        }
    }

    private void enroll(JsonNode envelope, JsonNode payload, String eventType) {
        StudentEnrolledEvent event = new StudentEnrolledEvent(text(envelope, EVENT_ID), eventType,
                key(payload), text(payload, ENROLLMENT_ID), text(envelope, PRODUCER),
                text(payload, "validation_type"), instant(payload, "enrolled_at"));
        AccountLifecycleResult result;
        try {
            result = lifecycle.enroll(event);
        } catch (AccountArchivedException archived) {
            // El archivado no se deshace (OPEN, PENDING, COMPLETED):
            // reintentar no cambia nada.
            throw new RejectedInboundEventException(COHORT_ARCHIVED, eventType + " " + event.eventId()
                    + " rechazado: la cohorte " + event.key().courseCohortId() + " esta archivada y ya no admite "
                    + "matriculas ni reactivaciones. Reintentar no cambia el resultado.", archived);
        }
        LOGGER.info("{} {} for enrollment {} processed: {}", eventType, event.eventId(),
                event.enrollmentId(), result);
    }

    private void unenroll(JsonNode envelope, JsonNode payload, String eventType) {
        StudentUnenrolledEvent event = new StudentUnenrolledEvent(text(envelope, EVENT_ID), eventType,
                key(payload), text(payload, ENROLLMENT_ID), text(envelope, PRODUCER),
                instant(payload, "unenrolled_at"));
        AccountLifecycleResult result;
        try {
            result = lifecycle.unenroll(event);
        } catch (AccountNotFoundException missing) {
            // Solo aca es definitivo: en otros topicos la misma excepcion
            // puede ser una carrera con el alta.
            throw new RejectedInboundEventException(ACCOUNT_NOT_FOUND, eventType + " " + event.eventId()
                    + " rechazado: no hay cuenta en Accounting para ese alumno en la cohorte "
                    + event.key().courseCohortId() + " dentro de la organizacion del mensaje, asi que no hay "
                    + "nada que dar de baja. Suele pasar si el STUDENT_ENROLLED de esa matricula nunca llego, "
                    + "quedo en el DLT o llego con otra organizacion. Reintentar no cambia el resultado.", missing);
        }
        LOGGER.info("{} {} for enrollment {} processed: {}", eventType, event.eventId(),
                event.enrollmentId(), result);
    }

    private void archiveCohort(JsonNode envelope, JsonNode payload, String eventType) {
        CourseCohortArchivedEvent event = new CourseCohortArchivedEvent(text(envelope, EVENT_ID), eventType,
                text(payload, COHORT_ID), text(envelope, PRODUCER), instant(payload, "archived_at"));
        CohortArchiveAcceptance result = archive.accept(event);
        LOGGER.info("{} {} for cohort {} processed: {}", eventType, event.eventId(),
                event.courseCohortId(), result);
    }

    private JsonNode readTree(String rawPayload) {
        try {
            return objectMapper.readTree(rawPayload == null ? "" : rawPayload);
        } catch (JsonProcessingException exception) {
            throw new InvalidAccountLifecycleEventException("courses.events payload is not valid JSON",
                    exception);
        }
    }

    private static AccountKey key(JsonNode payload) {
        String studentId = text(payload, "student_id");
        String courseCohortId = text(payload, COHORT_ID);
        if (studentId == null || studentId.isBlank() || courseCohortId == null || courseCohortId.isBlank()) {
            throw new InvalidAccountLifecycleEventException("student_id and course_cohort_id are required");
        }
        return new AccountKey(studentId, courseCohortId);
    }

    // Los ids de Cursos son UUID en texto: un numero u otro tipo queda null y
    // lo rechaza la validacion del caso de uso.
    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isTextual() ? value.asText() : null;
    }

    private static Instant instant(JsonNode node, String field) {
        String value = text(node, field);
        if (value == null) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException exception) {
            throw new InvalidAccountLifecycleEventException("Invalid " + field, exception);
        }
    }
}
