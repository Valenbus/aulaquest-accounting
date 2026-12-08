package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortArchivedEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountEnrollmentConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountResourceUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.accounts.CoursesEventsListener;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAcceptance;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Translation of Courses enrollment, unenrollment and archive envelopes; filtering of the shared topic. */
class CoursesEventsListenerTest {
    private static final String EVENT_ID = "3c27427f-e190-4d15-bc76-a110de54b14f";
    private static final String ENROLLMENT = "9b1d6f0e-2c3a-4d5e-8f7a-6b5c4d3e2f1a";
    private static final String COHORT = "5e6f7a8b-9c0d-4e1f-a2b3-c4d5e6f7a8b9";
    private static final String STUDENT = "1a2b3c4d-5e6f-4a7b-8c9d-0e1f2a3b4c5d";
    private static final String PRODUCER = "tema-02-cursos-matricula";

    private AccountLifecycleService lifecycle;
    private CohortArchiveControl archive;
    private static final String COURSES_TOPIC = "courses.events";
    private CoursesEventsListener listener;

    @BeforeEach
    void setUp() {
        lifecycle = mock(AccountLifecycleService.class);
        archive = mock(CohortArchiveControl.class);
        listener = new CoursesEventsListener(lifecycle, archive, new MappersConfig().objectMapper(),
                new MessagingMetrics(new SimpleMeterRegistry()));
        when(lifecycle.enroll(any())).thenReturn(AccountLifecycleResult.CREATED);
    }

    @Test
    @DisplayName("STUDENT_ENROLLED se traduce campo por campo al alta de la cuenta")
    void mapsEnrollmentToAccountCreation() {
        listener.onCourseEvent(enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\""));

        ArgumentCaptor<StudentEnrolledEvent> captor = ArgumentCaptor.forClass(StudentEnrolledEvent.class);
        verify(lifecycle).enroll(captor.capture());
        assertEquals(new StudentEnrolledEvent(EVENT_ID, "STUDENT_ENROLLED", new AccountKey(STUDENT, COHORT),
                ENROLLMENT, PRODUCER, "ROSTER_MATCH", Instant.parse("2026-09-13T23:35:00Z")), captor.getValue());
    }

    @Test
    @DisplayName("STUDENT_UNENROLLED se traduce a la baja de la cuenta, no se descarta")
    void mapsUnenrollmentToDeactivation() {
        when(lifecycle.unenroll(any())).thenReturn(AccountLifecycleResult.DEACTIVATED);

        listener.onCourseEvent(unenrolled());

        ArgumentCaptor<StudentUnenrolledEvent> captor = ArgumentCaptor.forClass(StudentUnenrolledEvent.class);
        verify(lifecycle).unenroll(captor.capture());
        assertEquals(new StudentUnenrolledEvent(EVENT_ID, "STUDENT_UNENROLLED", new AccountKey(STUDENT, COHORT),
                ENROLLMENT, PRODUCER, Instant.parse("2026-09-13T23:40:00Z")), captor.getValue());
    }

    @Test
    @DisplayName("Si la baja todavia no se puede aplicar, el error sube (reintento y DLT) en vez de confirmarse")
    void unenrollmentFailurePropagates() {
        when(lifecycle.unenroll(any()))
                .thenThrow(new AccountResourceUnavailableException(AccountCoinReservationsPort.class));

        assertThrows(AccountResourceUnavailableException.class, () -> listener.onCourseEvent(unenrolled()));
    }

    @Test
    @DisplayName("Una matricula a una cohorte archivada es un rechazo definitivo, con un mensaje que lo explica")
    void anEnrollmentToAnArchivedCohortIsADefinitiveRejection() {
        AccountArchivedException archived = new AccountArchivedException();
        when(lifecycle.enroll(any())).thenThrow(archived);

        RejectedInboundEventException rejected = assertThrows(RejectedInboundEventException.class,
                () -> listener.onCourseEvent(enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\"")));

        assertEquals("COHORT_ARCHIVED", rejected.getRejection());
        assertSame(archived, rejected.getCause());
        assertTrue(rejected.getMessage().contains(EVENT_ID) && rejected.getMessage().contains(COHORT)
                && rejected.getMessage().contains("archivada"), rejected.getMessage());
    }

    @Test
    @DisplayName("La baja de una cuenta que no existe es un rechazo definitivo, con un mensaje que lo explica")
    void anUnenrollmentOfAMissingAccountIsADefinitiveRejection() {
        when(lifecycle.unenroll(any())).thenThrow(new AccountNotFoundException(STUDENT, COHORT));

        RejectedInboundEventException rejected = assertThrows(RejectedInboundEventException.class,
                () -> listener.onCourseEvent(unenrolled()));

        assertEquals("ACCOUNT_NOT_FOUND", rejected.getRejection());
        assertTrue(rejected.getMessage().contains("no hay cuenta"), rejected.getMessage());
    }

    @Test
    @DisplayName("Un conflicto de matricula no es un rechazo definitivo: sube igual y se reintenta")
    void anEnrollmentConflictIsStillRetried() {
        when(lifecycle.unenroll(any())).thenThrow(new AccountEnrollmentConflictException());

        assertThrows(AccountEnrollmentConflictException.class, () -> listener.onCourseEvent(unenrolled()));
    }

    @Test
    @DisplayName("COURSE_COHORT_ARCHIVED se acepta como archivado durable de la cohorte")
    void mapsArchiveToCohortAcceptance() {
        when(archive.accept(any())).thenReturn(CohortArchiveAcceptance.ACCEPTED);

        listener.onCourseEvent("{\"organization_id\":\"" + TestOrganizations.TEST_ORGANIZATION_ID + "\","
                + "\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"COURSE_COHORT_ARCHIVED\","
                + "\"event_version\":1,\"producer\":\"" + PRODUCER + "\",\"payload\":{\"course_cohort_id\":\"" + COHORT
                + "\",\"course_base_id\":\"" + ENROLLMENT + "\",\"archived_at\":\"2026-12-20T20:00:00Z\"}}");

        ArgumentCaptor<CourseCohortArchivedEvent> captor = ArgumentCaptor.forClass(CourseCohortArchivedEvent.class);
        verify(archive).accept(captor.capture());
        assertEquals(new CourseCohortArchivedEvent(EVENT_ID, "COURSE_COHORT_ARCHIVED", COHORT, PRODUCER,
                Instant.parse("2026-12-20T20:00:00Z")), captor.getValue());
        verifyNoInteractions(lifecycle);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"event_version\":2,", "\"event_version\":\"1\",", "\"event_version\":1.5,", ""})
    @DisplayName("Una version del contrato desconocida o ausente es invalida (DLT) y no toca cuentas")
    void rejectsUnsupportedEventVersion(String versionField) {
        String json = enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\"")
                .replace("\"event_version\":1,", versionField);

        assertThrows(InvalidAccountLifecycleEventException.class, () -> listener.onCourseEvent(json));
        verifyNoInteractions(lifecycle, archive);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"event-1\"", "\"3c27427f-e190-4d15-bc76-a110de54b14\"", "123", "null"})
    @DisplayName("Un eventId que no es UUID es invalido (DLT) y no toca cuentas")
    void rejectsNonUuidEventId(String eventIdJson) {
        String json = enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\"")
                .replace("\"event_id\":\"" + EVENT_ID + "\"", "\"event_id\":" + eventIdJson);

        assertThrows(InvalidAccountLifecycleEventException.class, () -> listener.onCourseEvent(json));
        verifyNoInteractions(lifecycle, archive);
    }

    @Test
    @DisplayName("La version tambien se exige en bajas y archivados")
    void rejectsUnsupportedVersionOnUnenrollment() {
        String json = unenrolled().replace("\"event_version\":1,", "\"event_version\":2,");

        assertThrows(InvalidAccountLifecycleEventException.class, () -> listener.onCourseEvent(json));
        verifyNoInteractions(lifecycle, archive);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PROFESSOR_ASSIGNED", "COURSE_COHORT_ACTIVATED", "PROFESSOR_UNASSIGNED"})
    @DisplayName("El resto de los eventos de courses.events se ignora sin tocar cuentas")
    void ignoresOtherEvents(String eventType) {
        listener.onCourseEvent("{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"" + eventType
                + "\",\"payload\":{}}");

        verifyNoInteractions(lifecycle, archive);
    }

    @Test
    @DisplayName("Sin studentId el alta es invalida y no llega al caso de uso")
    void rejectsMissingStudent() {
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> listener.onCourseEvent(enrolled("null", "\"2026-09-13T23:35:00Z\"")));
        verifyNoInteractions(lifecycle);
    }

    @Test
    @DisplayName("Un id numerico no es texto: llega null y lo rechaza la validacion de enroll()")
    void numericIdentifiersAreNotAccepted() {
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> listener.onCourseEvent(enrolled("452", "\"2026-09-13T23:35:00Z\"")));
    }

    @Test
    @DisplayName("Un enrolledAt que no es un instante ISO es invalido")
    void rejectsInvalidInstant() {
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> listener.onCourseEvent(enrolled("\"" + STUDENT + "\"", "\"13/09/2026\"")));
        verifyNoInteractions(lifecycle);
    }

    @Test
    @DisplayName("Sin enrolledAt se delega igual y enroll() es quien lo rechaza")
    void missingInstantIsLeftToTheUseCase() {
        listener.onCourseEvent(enrolled("\"" + STUDENT + "\"", "null"));

        ArgumentCaptor<StudentEnrolledEvent> captor = ArgumentCaptor.forClass(StudentEnrolledEvent.class);
        verify(lifecycle).enroll(captor.capture());
        assertNull(captor.getValue().enrolledAt());
    }

    @Test
    @DisplayName("Un sobre sin event_type (por ejemplo en camelCase) es invalido (DLT), no se ignora")
    void rejectsEnvelopeWithoutEventType() {
        String camelCase = "{\"eventId\":\"" + EVENT_ID + "\",\"eventType\":\"STUDENT_ENROLLED\","
                + "\"eventVersion\":1,\"producer\":\"courses\",\"payload\":{}}";

        assertThrows(InvalidAccountLifecycleEventException.class, () -> listener.onCourseEvent(camelCase));
        verifyNoInteractions(lifecycle, archive);
    }

    @Test
    @DisplayName("OBS-03: cada mensaje de courses.events cuenta en accounting.messaging.inbound por resultado")
    void eachRecordIsCountedByResult() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CoursesEventsListener counted = new CoursesEventsListener(lifecycle, archive,
                new MappersConfig().objectMapper(), new MessagingMetrics(registry));
        String ignored = "{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"PROFESSOR_ASSIGNED\",\"payload\":{}}";

        counted.onCourseRecord(new ConsumerRecord<>(COURSES_TOPIC, 0, 0L, null,
                enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\"")));
        counted.onCourseRecord(new ConsumerRecord<>(COURSES_TOPIC, 0, 1L, null, ignored));
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> counted.onCourseRecord(new ConsumerRecord<>(COURSES_TOPIC, 0, 2L, null, "{not json")));

        for (String result : List.of("handled", "ignored", "malformed")) {
            assertEquals(1.0, registry.get(MessagingMetrics.INBOUND_MESSAGES).tag("topic", COURSES_TOPIC)
                    .tag("result", result).counter().count(), result);
        }
    }

    @Test
    @DisplayName("Un payload que no es JSON es invalido")
    void rejectsMalformedJson() {
        assertThrows(InvalidAccountLifecycleEventException.class, () -> listener.onCourseEvent("{not json"));
        verifyNoInteractions(lifecycle);
    }

    private static String unenrolled() {
        return "{\"organization_id\":\"" + TestOrganizations.TEST_ORGANIZATION_ID + "\","
                + "\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"STUDENT_UNENROLLED\",\"event_version\":1,"
                + "\"producer\":\"" + PRODUCER + "\",\"payload\":{\"enrollment_id\":\"" + ENROLLMENT + "\","
                + "\"course_cohort_id\":\"" + COHORT + "\",\"student_id\":\"" + STUDENT + "\","
                + "\"reason\":\"Baja solicitada por el alumno\",\"performed_by_user_id\":\"" + STUDENT + "\","
                + "\"unenrolled_at\":\"2026-09-13T23:40:00Z\"}}";
    }

    @Test
    @DisplayName("La cuenta se abre en la organizacion que nombra el sobre de Cursos")
    void enrollmentRunsInsideTheOrganizationOfTheEnvelope() {
        AtomicReference<Optional<String>> seen = new AtomicReference<>();
        when(lifecycle.enroll(any())).thenAnswer(invocation -> {
            seen.set(OrganizationContext.current());
            return AccountLifecycleResult.CREATED;
        });
        String withOrganization = enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\"")
                .replace(TestOrganizations.TEST_ORGANIZATION_ID, TestOrganizations.OTHER);

        listener.onCourseEvent(withOrganization);

        assertEquals(Optional.of(TestOrganizations.OTHER), seen.get());
        assertEquals(Optional.empty(), OrganizationContext.current());
    }

    @Test
    @DisplayName("Un sobre con organización válida llega al contexto del handler")
    void enrollmentRunsInsideTheOrganizationFromTheEnvelope() {
        AtomicReference<Optional<String>> seen = new AtomicReference<>();
        when(lifecycle.enroll(any())).thenAnswer(invocation -> {
            seen.set(OrganizationContext.current());
            return AccountLifecycleResult.CREATED;
        });

        listener.onCourseEvent(enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\""));

        assertEquals(Optional.of(TestOrganizations.TEST_ORGANIZATION_ID), seen.get());
    }

    @Test
    @DisplayName("Una organizacion invalida o ausente va al DLT sin tocar cuentas")
    void anInvalidOrMissingOrganizationIsMalformed() {
        String invalid = enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\"")
                .replace(TestOrganizations.TEST_ORGANIZATION_ID, "invalid");
        String missing = enrolled("\"" + STUDENT + "\"", "\"2026-09-13T23:35:00Z\"")
                .replace("\"organization_id\":\"" + TestOrganizations.TEST_ORGANIZATION_ID + "\",", "");

        assertThrows(InvalidAccountLifecycleEventException.class, () -> listener.onCourseEvent(invalid));
        assertThrows(InvalidAccountLifecycleEventException.class, () -> listener.onCourseEvent(missing));
        verify(lifecycle, never()).enroll(any());
    }

    private static String enrolled(String studentJson, String enrolledAtJson) {
        return "{\"organization_id\":\"" + TestOrganizations.TEST_ORGANIZATION_ID + "\","
                + "\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"STUDENT_ENROLLED\",\"event_version\":1,"
                + "\"timestamp\":\"2026-09-13T23:35:00Z\",\"producer\":\"" + PRODUCER + "\","
                + "\"payload\":{\"enrollment_id\":\"" + ENROLLMENT + "\",\"course_cohort_id\":\"" + COHORT + "\","
                + "\"student_id\":" + studentJson + ",\"validation_type\":\"ROSTER_MATCH\","
                + "\"enrolled_at\":" + enrolledAtJson + "}}";
    }
}
