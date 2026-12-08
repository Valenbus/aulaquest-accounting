package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeInvalidPayloadCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeResolutionService;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEnvelopeReader;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/**
 * Adaptador de challenges.events: qué tipos reclama, cómo lee el payload de Motor
 * y qué comando arma. La decisión de negocio es del orquestador, no de acá.
 */
class ChallengeEventsInboundHandlerTest {

    private static final String TOPIC = "challenges.events";
    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String PRODUCER = "tema-03-challenges-service";
    private static final String ITEM_ID = "3fa85f64-5717-4562-b3fc-2c963f66afa6";

    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final ChallengeResolutionService service = mock(ChallengeResolutionService.class);
    private final LifeParametersProvider lifeParameters = mock(LifeParametersProvider.class);
    private final ChallengeEventsInboundHandler handler = new ChallengeEventsInboundHandler(service, lifeParameters,
            true);

    private InboundEvent event(String eventType, String payloadJson) throws Exception {
        return new InboundEvent(TOPIC, "stu-1", EVENT_ID, eventType, PRODUCER, "2026-09-27T20:00:00Z",
                mapper.readTree(payloadJson));
    }

    private static String payload(String status, String activeItem) {
        String result = status == null ? "null" : "{\"status\":\"" + status + "\",\"score\":90}";
        return "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"challenge_id\":\"chl-1\","
                + "\"id_attempt\":\"att-1\",\"challenge_type\":\"NORMAL\",\"resources\":{\"coins\":100.00,"
                + "\"xp\":10,\"add_live\":false,"
                + "\"subtract_live\":false,\"active_item\":[" + activeItem + "]},\"result\":" + result + "}";
    }

    @Test
    @DisplayName("add_live, subtract_live y active_item se leen de resources en snake_case")
    void theNestedResourcesFieldsAreReadInSnakeCase() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"id_attempt\":\"att-1\",\"challenge_type\":\"NORMAL\",\"resources\":{\"coins\":0,"
                + "\"add_live\":true,\"subtract_live\":true,\"active_item\":[\"" + ITEM_ID + "\"]},"
                + "\"result\":{\"status\":\"DISAPPROVE\"}}"));

        ArgumentCaptor<ChallengeAttemptCommand> sent = ArgumentCaptor.forClass(ChallengeAttemptCommand.class);
        verify(service).resolveAttempt(sent.capture());
        assertTrue(sent.getValue().substractLife());
        assertTrue(sent.getValue().addLife());
        assertEquals(List.of(UUID.fromString(ITEM_ID)), sent.getValue().consumedItemIds());
    }

    @Test
    @DisplayName("Un cierre en camelCase ya no se lee: sus ids llegan nulos y va al DLT")
    void aClosureInCamelCaseIsMalformed() {
        String camel = "{\"userId\":\"stu-1\",\"courseId\":\"crs-1\",\"challengeId\":\"chl-1\","
                + "\"attemptId\":\"att-1\",\"challengeType\":\"NORMAL\","
                + "\"resources\":{\"coins\":10},\"result\":{\"status\":\"APPROVED\"}}";

        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event("CHALLENGE_COMPLETED", camel)));
        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event("CHALLENGE_ABORTED", camel)));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("Un solo nombre por campo: user_id, course_id y attempt_id no son los del contrato y va al DLT")
    void aClosureWithTheMechanicalNamesIsMalformed() {
        String mechanical = "{\"user_id\":\"stu-1\",\"course_id\":\"crs-1\",\"challenge_id\":\"chl-1\","
                + "\"attempt_id\":\"att-1\",\"challenge_type\":\"NORMAL\","
                + "\"resources\":{\"coins\":10},\"result\":{\"status\":\"APPROVED\"}}";

        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event("CHALLENGE_COMPLETED", mechanical)));
        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event("CHALLENGE_ABORTED", mechanical)));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("Reclama los cierres, la reversión y (con el flag) la rectificación en challenges.events")
    void claimsTheClosureEventsOnChallengesEvents() {
        assertEquals(TOPIC, handler.topic());
        assertEquals(Set.of("CHALLENGE_COMPLETED", "CHALLENGE_ABORTED", "CHALLENGE_REVERSED",
                "CHALLENGE_RESULT_RECTIFIED"), handler.eventTypes());
    }

    @Test
    @DisplayName("CHALLENGE_COMPLETED arma el comando con el producer del sobre y los ítems como UUID")
    void completedBuildsTheAttemptCommand() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", payload("APPROVED", "\"" + ITEM_ID + "\"")));

        ArgumentCaptor<ChallengeAttemptCommand> sent = ArgumentCaptor.forClass(ChallengeAttemptCommand.class);
        verify(service).resolveAttempt(sent.capture());
        ChallengeAttemptCommand command = sent.getValue();
        assertEquals(EVENT_ID, command.eventId());
        assertEquals(PRODUCER, command.producer());
        assertEquals("stu-1", command.studentId());
        assertEquals("crs-1", command.courseId());
        assertEquals("att-1", command.challengeId(), "challengeId is Motor's id_attempt, not its challenge_id");
        assertEquals(ChallengeType.NORMAL, command.challengeType());
        assertEquals(AttemptStatus.APPROVED, command.verdict());
        assertEquals(0, new BigDecimal("100.00").compareTo(command.coinsAwarded()));
        assertEquals(List.of(UUID.fromString(ITEM_ID)), command.consumedItemIds());
    }

    @ParameterizedTest(name = "LIVES {0} sin resources")
    @ValueSource(strings = {"APPROVED", "DISAPPROVE"})
    @DisplayName("CHALLENGE_COMPLETED de una recuperación (LIVES) sin resources acredita cero y no consume ítems")
    void recoveryCompletedWithoutResourcesDefaultsToZeroAndNoItems(String status) throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"challenge_id\":\"chl-1\",\"id_attempt\":\"att-1\",\"challenge_type\":\"LIVES\","
                + "\"result\":{\"status\":\"" + status + "\"}}"));

        ArgumentCaptor<ChallengeAttemptCommand> sent = ArgumentCaptor.forClass(ChallengeAttemptCommand.class);
        verify(service).resolveAttempt(sent.capture());
        assertEquals(0, BigDecimal.ZERO.compareTo(sent.getValue().coinsAwarded()));
        assertTrue(sent.getValue().consumedItemIds().isEmpty());
    }

    @Test
    @DisplayName("Una recuperación aprobada pide el PAR-12 de la cohorte antes de la liquidación")
    void approvedRecoveryPrefetchesTheCohortLivesBeforeTheSettlement() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"challenge_id\":\"chl-1\",\"id_attempt\":\"att-1\",\"challenge_type\":\"LIVES\","
                + "\"result\":{\"status\":\"APPROVED\"}}"));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(lifeParameters, service);
        order.verify(lifeParameters).prefetch("crs-1");
        order.verify(service).resolveAttempt(any());
    }

    @Test
    @DisplayName("Un cierre que no acredita vidas no le pregunta nada a Cursos")
    void closuresThatCreditNoLifeDoNotAskCourses() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"challenge_id\":\"chl-1\",\"id_attempt\":\"att-1\",\"challenge_type\":\"LIVES\","
                + "\"result\":{\"status\":\"DISAPPROVE\"}}"));
        handler.handle(event("CHALLENGE_COMPLETED", payload("APPROVED", "\"" + ITEM_ID + "\"")));
        handler.handle(event("CHALLENGE_COMPLETED", payload(null, "")));
        handler.handle(event("CHALLENGE_ABORTED", payload(null, "")));

        verifyNoInteractions(lifeParameters);
    }

    @Test
    @DisplayName("CHALLENGE_ABORTED arma el comando de liberación, aunque no traiga result")
    void abortedBuildsTheAbortCommand() throws Exception {
        handler.handle(event("CHALLENGE_ABORTED", payload(null, "")));

        verify(service).resolveAbortedAttempt(new ChallengeAbortCommand(EVENT_ID, PRODUCER, "stu-1", "crs-1",
                "att-1"));
        verify(service, never()).resolveAttempt(any());
    }

    /** Sin resources no se puede liquidar nada: se le rechaza a Motor, no se manda al DLT. */
    @ParameterizedTest(name = "{0} {1} sin resources")
    @CsvSource({"NORMAL, APPROVED", "NORMAL, DISAPPROVE", "LLM, APPROVED", "LLM, DISAPPROVE"})
    @DisplayName("CHALLENGE_COMPLETED de NORMAL o LLM sin resources se rechaza como INVALID_PAYLOAD")
    void completedOfNormalOrLlmWithoutResourcesIsRejectedAsInvalidPayload(String challengeType, String status)
            throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"challenge_id\":\"chl-1\",\"id_attempt\":\"att-1\",\"challenge_type\":\""
                + challengeType + "\",\"result\":{\"status\":\"" + status + "\"}}"));

        verify(service).rejectInvalidPayload(new ChallengeInvalidPayloadCommand(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "att-1", List.of("resources")));
        verifyNoMoreInteractions(service);
    }

    @Test
    @DisplayName("Un resources null explícito se lee igual que ausente: NORMAL se rechaza como INVALID_PAYLOAD")
    void completedWithAnExplicitNullResourcesIsRejectedAsInvalidPayload() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"challenge_id\":\"chl-1\",\"id_attempt\":\"att-1\",\"challenge_type\":\"NORMAL\","
                + "\"resources\":null,\"result\":{\"status\":\"DISAPPROVE\"}}"));

        verify(service).rejectInvalidPayload(new ChallengeInvalidPayloadCommand(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "att-1", List.of("resources")));
        verifyNoMoreInteractions(service);
    }

    @Test
    @DisplayName("Sin challengeType no se sabe si hace falta resources: se rechaza solo challengeType")
    void completedWithoutChallengeTypeIsRejectedWithoutDemandingResources() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"id_attempt\":\"att-1\",\"result\":{\"status\":\"APPROVED\"}}"));

        verifyRejected("challenge_type");
    }

    @Test
    @DisplayName("Con resources presente pero sin coins, NORMAL no es mal formado: lo rechaza el orquestador")
    void completedWithResourcesButWithoutCoinsIsNotMalformed() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\","
                + "\"challenge_id\":\"chl-1\",\"id_attempt\":\"att-1\",\"challenge_type\":\"NORMAL\","
                + "\"resources\":{\"active_item\":[]},\"result\":{\"status\":\"APPROVED\"}}"));

        ArgumentCaptor<ChallengeAttemptCommand> sent = ArgumentCaptor.forClass(ChallengeAttemptCommand.class);
        verify(service).resolveAttempt(sent.capture());
        // Null, not zero: the settlement credit rejects it, a zero would not be rejected.
        assertNull(sent.getValue().coinsAwarded());
    }

    @Test
    @DisplayName("CHALLENGE_COMPLETED sin result.status se rechaza como INVALID_PAYLOAD")
    void completedWithoutStatusIsRejected() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", payload(null, "")));

        verifyRejected("result.status");
    }

    @Test
    @DisplayName("Un status desconocido se rechaza como INVALID_PAYLOAD")
    void unknownStatusIsRejected() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", payload("DISAPPROVED", "")));

        verifyRejected("result.status");
    }

    @Test
    @DisplayName("Un activeItem que no es UUID se rechaza como INVALID_PAYLOAD")
    void nonUuidActiveItemIsRejected() throws Exception {
        handler.handle(event("CHALLENGE_COMPLETED", payload("APPROVED", "\"item-905\"")));

        verifyRejected("resources.active_item");
    }

    @Test
    @DisplayName("Un result mal tipado (no objeto) se rechaza como INVALID_PAYLOAD, junto con resources ausente")
    void aResultThatIsNotAnObjectIsRejected() throws Exception {
        String badPayload = "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"challenge_id\":\"chl-1\","
                + "\"id_attempt\":\"att-1\",\"challenge_type\":\"NORMAL\",\"result\":\"texto\"}";

        handler.handle(event("CHALLENGE_COMPLETED", badPayload));

        verifyRejected("result.status", "resources");
    }

    private void verifyRejected(String... fields) {
        verify(service).rejectInvalidPayload(new ChallengeInvalidPayloadCommand(EVENT_ID, PRODUCER, "stu-1",
                "crs-1", "att-1", List.of(fields)));
        verifyNoMoreInteractions(service);
    }

    @Test
    @DisplayName("Sin userId, courseId o attemptId va al DLT")
    void missingIdsAreMalformed() {
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("CHALLENGE_ABORTED",
                "{\"id_course\":\"crs-1\",\"challenge_id\":\"chl-1\",\"id_attempt\":\"att-1\"}")));
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("CHALLENGE_ABORTED",
                "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"challenge_id\":\"chl-1\"}")));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("Un CHALLENGE_COMPLETED cuyo payload no es un objeto va al DLT: no hay identidad a quién responder")
    void completedWithAPayloadThatIsNotAnObjectIsMalformed() throws Exception {
        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event("CHALLENGE_COMPLETED", "[]")));
        assertThrows(MalformedInboundEventException.class,
                () -> handler.handle(event("CHALLENGE_COMPLETED", "\"texto\"")));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("Por el despacho común: otro eventType del tópico se ignora y el nuestro llega al handler")
    void dispatcherIgnoresForeignTypesAndDeliversOurs() {
        InboundEventDispatcher dispatcher = new InboundEventDispatcher(new InboundEnvelopeReader(mapper), List.of(handler));

        dispatcher.dispatch(TOPIC, "stu-1", envelope("CHALLENGE_CORRECTED", payload("APPROVED", "")));
        verifyNoInteractions(service);

        dispatcher.dispatch(TOPIC, "stu-1", envelope("CHALLENGE_COMPLETED", payload("APPROVED", "")),
                TestOrganizations.TEST_ORGANIZATION_ID);
        verify(service).resolveAttempt(any());
    }

    // Mensajes que publica el develop de Motor (ver challenges/motor/README.md).
    private static final String MOTOR_ATTEMPT = "22222222-2222-2222-2222-222222222222";
    private static final String MOTOR_STUDENT = "44444444-4444-4444-4444-444444444444";
    private static final String MOTOR_COURSE = "55555555-5555-5555-5555-555555555555";

    private static String motorFixture(String name) throws Exception {
        try (InputStream in = ChallengeEventsInboundHandlerTest.class
                .getResourceAsStream("/challenges/motor/" + name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private ChallengeAttemptCommand dispatchMotorCompleted(String raw) {
        new InboundEventDispatcher(new InboundEnvelopeReader(mapper), List.of(handler))
                .dispatch(TOPIC, MOTOR_STUDENT + ":" + MOTOR_COURSE, raw, TestOrganizations.TEST_ORGANIZATION_ID);
        ArgumentCaptor<ChallengeAttemptCommand> sent = ArgumentCaptor.forClass(ChallengeAttemptCommand.class);
        verify(service).resolveAttempt(sent.capture());
        verifyNoMoreInteractions(service);
        ChallengeAttemptCommand command = sent.getValue();
        clearInvocations(service);
        return command;
    }

    @Test
    @DisplayName("Contrato v8: el mensaje que Motor publicó en la PR 222 se lee con sus claves exactas")
    void motorV8PublishedMessageBuildsTheCommand() throws Exception {
        ChallengeAttemptCommand command = dispatchMotorCompleted(motorFixture("completed-v8-published.json"));

        assertEquals("6f1c2b0e-8d4a-4a53-9f55-0b6f0c1d2e3f", command.eventId());
        assertEquals(PRODUCER, command.producer());
        assertEquals(MOTOR_STUDENT, command.studentId(), "id_user");
        assertEquals("22222222-2222-2222-2222-222222222222", command.courseId(), "id_course");
        assertEquals("55555555-5555-5555-5555-555555555555", command.challengeId(), "id_attempt");
        assertEquals(ChallengeType.NORMAL, command.challengeType());
        assertEquals(AttemptStatus.APPROVED, command.verdict());
        assertEquals(0, new BigDecimal("10.0").compareTo(command.coinsAwarded()));
        assertFalse(command.substractLife());
        assertFalse(command.addLife());
        assertEquals(List.of(), command.consumedItemIds());
    }

    @Test
    @DisplayName("Motor real: NORMAL aprobado arma el comando y los campos que no usamos no molestan")
    void motorNormalApprovedBuildsTheCommand() throws Exception {
        ChallengeAttemptCommand command = dispatchMotorCompleted(motorFixture("completed-normal-approved.json"));

        assertEquals("11111111-1111-1111-1111-111111111111", command.eventId());
        assertEquals(PRODUCER, command.producer());
        assertEquals(MOTOR_STUDENT, command.studentId());
        assertEquals(MOTOR_COURSE, command.courseId());
        assertEquals(MOTOR_ATTEMPT, command.challengeId(), "attemptId es nuestro challengeId");
        assertEquals(ChallengeType.NORMAL, command.challengeType());
        assertEquals(AttemptStatus.APPROVED, command.verdict());
        assertEquals(0, new BigDecimal("100.00").compareTo(command.coinsAwarded()));
        assertFalse(command.substractLife());
        assertFalse(command.addLife());
        assertEquals(List.of(UUID.fromString("11111111-1111-1111-1111-111111111111")),
                command.consumedItemIds());
    }

    @Test
    @DisplayName("Motor real: un NORMAL aprobado con resources.bonuses lleva el total y la parte de bonos al comando")
    void motorNormalApprovedWithBonusesCarriesTheTotalAndTheBonuses() throws Exception {
        ChallengeAttemptCommand command = dispatchMotorCompleted(
                motorFixture("completed-normal-approved-with-bonuses.json"));

        assertEquals(0, new BigDecimal("214.00").compareTo(command.coinsAwarded()), "el total sigue siendo coins");
        assertEquals(0, new BigDecimal("114.00").compareTo(command.bonusCoins()));
        assertFalse(command.bonusesUnreadable());
        assertEquals(AttemptStatus.APPROVED, command.verdict());
    }

    @Test
    @DisplayName("Motor real: NORMAL desaprobado (DISAPPROVE) resta vida y no acredita monedas")
    void motorNormalDisapprovedBuildsTheCommand() throws Exception {
        ChallengeAttemptCommand command = dispatchMotorCompleted(
                motorFixture("completed-normal-disapproved.json"));

        assertEquals(PRODUCER, command.producer());
        assertEquals(MOTOR_STUDENT, command.studentId());
        assertEquals(MOTOR_COURSE, command.courseId());
        assertEquals("22222222-2222-2222-2222-222222222223", command.challengeId());
        assertEquals(ChallengeType.NORMAL, command.challengeType());
        assertEquals(AttemptStatus.DISAPPROVE, command.verdict());
        assertEquals(0, BigDecimal.ZERO.compareTo(command.coinsAwarded()));
        assertTrue(command.substractLife());
        assertFalse(command.addLife());
        assertTrue(command.consumedItemIds().isEmpty());
    }

    @Test
    @DisplayName("Motor real: LIVES aprobado (challengeId, contentType y difficulty en null) arma el comando")
    void motorLivesApprovedBuildsTheCommand() throws Exception {
        ChallengeAttemptCommand command = dispatchMotorCompleted(motorFixture("completed-lives-approved.json"));

        assertEquals(PRODUCER, command.producer());
        assertEquals(MOTOR_STUDENT, command.studentId());
        assertEquals(MOTOR_COURSE, command.courseId());
        assertEquals("22222222-2222-2222-2222-222222222224", command.challengeId());
        assertEquals(ChallengeType.LIVES, command.challengeType());
        assertEquals(AttemptStatus.APPROVED, command.verdict());
        assertEquals(0, BigDecimal.ZERO.compareTo(command.coinsAwarded()));
        assertFalse(command.substractLife());
        assertTrue(command.addLife(), "addLive reaches the command");
        assertTrue(command.consumedItemIds().isEmpty());
    }

    @Test
    @DisplayName("Fixture armado a mano: campos mal tipados se rechazan juntos y las banderas no cuentan")
    void malformedFieldsOfAClosureAreRejectedTogether() throws Exception {
        new InboundEventDispatcher(new InboundEnvelopeReader(mapper), List.of(handler))
                .dispatch(TOPIC, MOTOR_STUDENT + ":" + MOTOR_COURSE,
                        motorFixture("completed-normal-malformed-fields.json"), TestOrganizations.TEST_ORGANIZATION_ID);

        verify(service).rejectInvalidPayload(new ChallengeInvalidPayloadCommand(
                "11111111-1111-1111-1111-111111111115", PRODUCER, MOTOR_STUDENT, MOTOR_COURSE,
                "22222222-2222-2222-2222-222222222225", List.of("resources.coins", "resources.active_item")));
        verifyNoMoreInteractions(service);
    }

    @Test
    @DisplayName("Motor real: CHALLENGE_ABORTED (status y score null) arma el comando de liberación")
    void motorAbortedBuildsTheAbortCommand() throws Exception {
        new InboundEventDispatcher(new InboundEnvelopeReader(mapper), List.of(handler))
                .dispatch(TOPIC, MOTOR_STUDENT + ":" + MOTOR_COURSE, motorFixture("aborted.json"),
                        TestOrganizations.TEST_ORGANIZATION_ID);

        verify(service).resolveAbortedAttempt(new ChallengeAbortCommand(
                "11111111-1111-1111-1111-111111111111", PRODUCER, MOTOR_STUDENT, MOTOR_COURSE, MOTOR_ATTEMPT));
        verifyNoMoreInteractions(service);
    }

    private static String envelope(String eventType, String payloadJson) {
        return "{\"event_id\":\"" + EVENT_ID + "\",\"event_type\":\"" + eventType + "\",\"event_version\":1,"
                + "\"timestamp\":\"2026-09-27T20:00:00Z\",\"producer\":\"" + PRODUCER + "\",\"payload\":"
                + payloadJson + "}";
    }

    // ---------------------------------------------------------------- CHALLENGE_REVERSED

    private static final String PROFESSOR_ID = "5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11";

    /** The closure of Motor repeated, with the three fields of a reversal; a null leaves the field out. */
    private static String reversal(String closure, String reason, String requestedBy, String role) {
        StringBuilder extra = new StringBuilder();
        if (reason != null) {
            extra.append(",\"reason\":\"").append(reason).append('"');
        }
        if (requestedBy != null) {
            extra.append(",\"requested_by\":\"").append(requestedBy).append('"');
        }
        if (role != null) {
            extra.append(",\"requested_by_role\":\"").append(role).append('"');
        }
        return closure.substring(0, closure.lastIndexOf('}')) + extra + "}";
    }

    private static String validReversal(String status) {
        return reversal(payload(status, ""), "Intento invalidado", PROFESSOR_ID, "PROFESSOR");
    }

    @Test
    @DisplayName("CHALLENGE_REVERSED arma el comando con el cierre repetido, el motivo y quien lo pidio")
    void reversedBuildsTheReversalCommand() throws Exception {
        handler.handle(event("CHALLENGE_REVERSED", validReversal("APPROVED")));

        ArgumentCaptor<ChallengeReversalCommand> sent = ArgumentCaptor.forClass(ChallengeReversalCommand.class);
        verify(service).reverseSettledAttempt(sent.capture());
        ChallengeReversalCommand command = sent.getValue();
        assertEquals(EVENT_ID, command.closure().eventId());
        assertEquals(PRODUCER, command.closure().producer());
        assertEquals("att-1", command.closure().challengeId(), "the id_attempt of Motor");
        assertEquals(ChallengeType.NORMAL, command.closure().challengeType());
        assertEquals(AttemptStatus.APPROVED, command.closure().verdict());
        assertEquals(0, new BigDecimal("100.00").compareTo(command.closure().coinsAwarded()));
        assertEquals("Intento invalidado", command.reason());
        assertEquals(UUID.fromString(PROFESSOR_ID), command.requestedBy());
        assertEquals(ActorRole.PROFESSOR, command.requestedByRole());
        verify(service, never()).rejectReversal(any());
    }

    @Test
    @DisplayName("Un administrador tambien puede pedir la reversion")
    void anAdministratorMayAskToo() throws Exception {
        handler.handle(event("CHALLENGE_REVERSED", reversal(payload("APPROVED", ""), "Motivo", PROFESSOR_ID,
                "ADMIN")));

        ArgumentCaptor<ChallengeReversalCommand> sent = ArgumentCaptor.forClass(ChallengeReversalCommand.class);
        verify(service).reverseSettledAttempt(sent.capture());
        assertEquals(ActorRole.ADMIN, sent.getValue().requestedByRole());
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', nullValues = "NULL", value = {
            "el rol no es PROFESSOR ni ADMIN|Motivo|STUDENT|UNAUTHORIZED_ACTOR",
            "SERVICE es solo de la devolucion de Mercado|Motivo|SERVICE|UNAUTHORIZED_ACTOR",
            "sin rol|Motivo|NULL|UNAUTHORIZED_ACTOR",
            "sin motivo|NULL|PROFESSOR|REASON_REQUIRED",
            "motivo en blanco|   |PROFESSOR|REASON_REQUIRED"})
    @DisplayName("Un actor o un motivo que no sirve se rechaza con su motivo, sin tocar el orquestador de la reversion")
    void aBadActorOrReasonIsRefusedBeforeTouchingTheDatabase(String name, String reason, String role,
                                                             String expected) throws Exception {
        handler.handle(event("CHALLENGE_REVERSED", reversal(payload("APPROVED", ""), reason, PROFESSOR_ID, role)));

        ArgumentCaptor<ChallengeReversalRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeReversalRejectionCommand.class);
        verify(service).rejectReversal(sent.capture());
        assertEquals(expected, sent.getValue().reason());
        assertEquals("att-1", sent.getValue().challengeId());
        assertEquals(EVENT_ID, sent.getValue().eventId());
        verify(service, never()).reverseSettledAttempt(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"no-es-un-uuid", "", "5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11-de-mas-de-36-caracteres"})
    @DisplayName("requested_by que no es un UUID de hasta 36 caracteres es UNAUTHORIZED_ACTOR")
    void aRequestedByThatIsNotAUuidIsUnauthorized(String requestedBy) throws Exception {
        handler.handle(event("CHALLENGE_REVERSED", reversal(payload("APPROVED", ""), "Motivo", requestedBy,
                "PROFESSOR")));

        ArgumentCaptor<ChallengeReversalRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeReversalRejectionCommand.class);
        verify(service).rejectReversal(sent.capture());
        assertEquals("UNAUTHORIZED_ACTOR", sent.getValue().reason());
    }

    @Test
    @DisplayName("Un motivo de 100 caracteres pasa y uno de 101 es REASON_TOO_LONG: nunca se trunca")
    void theReasonFitsTheColumnOfTheLedgersOrIsRefused() throws Exception {
        handler.handle(event("CHALLENGE_REVERSED", reversal(payload("APPROVED", ""), "x".repeat(100), PROFESSOR_ID,
                "PROFESSOR")));
        ArgumentCaptor<ChallengeReversalCommand> accepted = ArgumentCaptor.forClass(ChallengeReversalCommand.class);
        verify(service).reverseSettledAttempt(accepted.capture());
        assertEquals("x".repeat(100), accepted.getValue().reason(), "stored whole");

        handler.handle(event("CHALLENGE_REVERSED", reversal(payload("APPROVED", ""), "x".repeat(101), PROFESSOR_ID,
                "PROFESSOR")));
        ArgumentCaptor<ChallengeReversalRejectionCommand> refused =
                ArgumentCaptor.forClass(ChallengeReversalRejectionCommand.class);
        verify(service).rejectReversal(refused.capture());
        assertEquals("REASON_TOO_LONG", refused.getValue().reason());
    }

    @Test
    @DisplayName("Un campo inválido del cierre es REVERSAL_DATA_MISMATCH, con los nombres de campo; nunca INVALID_PAYLOAD")
    void anInvalidClosureFieldIsADataMismatchWithItsFieldNames() throws Exception {
        String broken = payload("APPROVED", "").replace("\"challenge_type\":\"NORMAL\"",
                "\"challenge_type\":\"BOGUS\"");

        handler.handle(event("CHALLENGE_REVERSED", reversal(broken, "Motivo", PROFESSOR_ID, "PROFESSOR")));

        ArgumentCaptor<ChallengeReversalRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeReversalRejectionCommand.class);
        verify(service).rejectReversal(sent.capture());
        assertEquals("REVERSAL_DATA_MISMATCH", sent.getValue().reason());
        assertEquals(List.of("challenge_type"), sent.getValue().invalidFields());
        verify(service, never()).rejectInvalidPayload(any());
    }

    @Test
    @DisplayName("El primer fallo manda: un actor inválido gana al motivo faltante y este al campo inválido")
    void theFirstFailureWins() throws Exception {
        String broken = payload("APPROVED", "").replace("\"challenge_type\":\"NORMAL\"",
                "\"challenge_type\":\"BOGUS\"");

        handler.handle(event("CHALLENGE_REVERSED", reversal(broken, null, "no-es-un-uuid", "PROFESSOR")));
        handler.handle(event("CHALLENGE_REVERSED", reversal(broken, null, PROFESSOR_ID, "PROFESSOR")));

        ArgumentCaptor<ChallengeReversalRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeReversalRejectionCommand.class);
        verify(service, times(2)).rejectReversal(sent.capture());
        assertEquals(List.of("UNAUTHORIZED_ACTOR", "REASON_REQUIRED"),
                sent.getAllValues().stream().map(ChallengeReversalRejectionCommand::reason).toList());
    }

    @Test
    @DisplayName("Una identidad rota en un CHALLENGE_REVERSED va al DLT, como en el cierre")
    void aBrokenIdentityOfAReversalIsMalformed() {
        String noAttempt = "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"challenge_type\":\"NORMAL\","
                + "\"reason\":\"Motivo\",\"requested_by\":\"" + PROFESSOR_ID + "\","
                + "\"requested_by_role\":\"PROFESSOR\"}";

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("CHALLENGE_REVERSED", noAttempt)));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("Pide PAR-12 a Cursos solo si puede haber una vida que devolver: un NORMAL, aunque cerrara aprobado")
    void courseIsAskedOnlyWhenALostLifeMayComeBack() throws Exception {
        handler.handle(event("CHALLENGE_REVERSED", validReversal("DISAPPROVE")));
        verify(lifeParameters).prefetch("crs-1");

        // Approved at the closure, but a rectification may have made it lost since.
        clearInvocations(lifeParameters);
        handler.handle(event("CHALLENGE_REVERSED", validReversal("APPROVED")));
        verify(lifeParameters).prefetch("crs-1");

        clearInvocations(lifeParameters);
        String recovery = payload("APPROVED", "").replace("\"challenge_type\":\"NORMAL\"",
                "\"challenge_type\":\"LIVES\"");
        handler.handle(event("CHALLENGE_REVERSED", reversal(recovery, "Motivo", PROFESSOR_ID, "PROFESSOR")));
        handler.handle(event("CHALLENGE_REVERSED", reversal(recovery.replace("APPROVED", "DISAPPROVE"), "Motivo",
                PROFESSOR_ID, "PROFESSOR")));
        verify(lifeParameters, never()).prefetch(any());
    }

    @Test
    @DisplayName("Los campos inválidos solo viajan con REVERSAL_DATA_MISMATCH: con otro motivo confundirían")
    void invalidFieldsOnlyTravelWithADataMismatch() throws Exception {
        String broken = payload("APPROVED", "").replace("\"challenge_type\":\"NORMAL\"",
                "\"challenge_type\":\"BOGUS\"");

        handler.handle(event("CHALLENGE_REVERSED", reversal(broken, "Motivo", "no-es-un-uuid", "PROFESSOR")));
        handler.handle(event("CHALLENGE_REVERSED", reversal(broken, null, PROFESSOR_ID, "PROFESSOR")));
        handler.handle(event("CHALLENGE_REVERSED", reversal(broken, "Motivo", PROFESSOR_ID, "PROFESSOR")));

        ArgumentCaptor<ChallengeReversalRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeReversalRejectionCommand.class);
        verify(service, times(3)).rejectReversal(sent.capture());
        assertEquals(List.of("UNAUTHORIZED_ACTOR", "REASON_REQUIRED", "REVERSAL_DATA_MISMATCH"),
                sent.getAllValues().stream().map(ChallengeReversalRejectionCommand::reason).toList());
        assertEquals(List.of(), sent.getAllValues().get(0).invalidFields());
        assertEquals(List.of(), sent.getAllValues().get(1).invalidFields());
        assertEquals(List.of("challenge_type"), sent.getAllValues().get(2).invalidFields());
    }
    private static String rectified(String fields) {
        return "{\"id_user\":\"stu-1\",\"id_course\":\"crs-1\",\"id_attempt\":\"att-1\""
                + (fields.isEmpty() ? "" : "," + fields) + "}";
    }

    @Test
    @DisplayName("Una rectificación válida llega al orquestador con revisión, veredicto y total")
    void rectifiedBuildsTheRectificationCommand() throws Exception {
        handler.handle(event("CHALLENGE_RESULT_RECTIFIED", rectified(
                "\"result_revision\":4,\"status\":\"APPROVED\",\"target_coins\":25.5,\"target_experience\":10")));

        ArgumentCaptor<ChallengeRectificationCommand> sent =
                ArgumentCaptor.forClass(ChallengeRectificationCommand.class);
        verify(service).rectifyResult(sent.capture());
        ChallengeRectificationCommand command = sent.getValue();
        assertEquals(EVENT_ID, command.eventId());
        assertEquals(PRODUCER, command.producer());
        assertEquals("stu-1", command.studentId());
        assertEquals("crs-1", command.courseId());
        assertEquals("att-1", command.challengeId());
        assertEquals(4, command.resultRevision());
        assertEquals(AttemptStatus.APPROVED, command.status());
        assertEquals(0, new BigDecimal("25.50").compareTo(command.targetCoins()));
        verify(service, never()).rejectRectification(any());
    }

    @Test
    @DisplayName("Una rectificación a aprobado pide PAR-12 antes de la transacción: puede devolver una vida")
    void aRectificationToApprovedAsksForTheMaximumBeforeTheTransaction() throws Exception {
        handler.handle(event("CHALLENGE_RESULT_RECTIFIED", rectified(
                "\"result_revision\":2,\"status\":\"APPROVED\",\"target_coins\":10")));

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(lifeParameters, service);
        order.verify(lifeParameters).prefetch("crs-1");
        order.verify(service).rectifyResult(any());
    }

    @Test
    @DisplayName("Una rectificación a desaprobado no pide PAR-12: nunca devuelve una vida")
    void aRectificationToDisapprovedDoesNotAskForTheMaximum() throws Exception {
        handler.handle(event("CHALLENGE_RESULT_RECTIFIED", rectified(
                "\"result_revision\":2,\"status\":\"DISAPPROVE\",\"target_coins\":0")));

        verify(service).rectifyResult(any());
        verifyNoInteractions(lifeParameters);
    }

    @Test
    @DisplayName("Una rectificación inválida se rechaza sin pedir PAR-12")
    void anInvalidRectificationDoesNotAskForTheMaximum() throws Exception {
        handler.handle(event("CHALLENGE_RESULT_RECTIFIED", rectified("\"target_coins\":-5")));

        verify(service).rejectRectification(any());
        verifyNoInteractions(lifeParameters);
    }

    @Test
    @DisplayName("Una revisión, un veredicto o un total inválidos se rechazan con los nombres de campo")
    void aBadRevisionVerdictOrTotalIsRejectedWithItsFields() throws Exception {
        handler.handle(event("CHALLENGE_RESULT_RECTIFIED", rectified("\"target_coins\":-5")));

        ArgumentCaptor<ChallengeRectificationRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeRectificationRejectionCommand.class);
        verify(service).rejectRectification(sent.capture());
        assertEquals(List.of("result_revision", "status", "target_coins"), sent.getValue().invalidFields());
        assertNull(sent.getValue().resultRevision());
        assertEquals("att-1", sent.getValue().challengeId());
        verify(service, never()).rectifyResult(any());
    }

    @Test
    @DisplayName("Un desaprobado con monedas se rechaza y la revisión legible viaja en el rechazo")
    void aDisapprovedAttemptWithCoinsIsRejected() throws Exception {
        handler.handle(event("CHALLENGE_RESULT_RECTIFIED", rectified(
                "\"result_revision\":2,\"status\":\"DISAPPROVE\",\"target_coins\":10")));

        ArgumentCaptor<ChallengeRectificationRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeRectificationRejectionCommand.class);
        verify(service).rejectRectification(sent.capture());
        assertEquals(2, sent.getValue().resultRevision());
        assertEquals(List.of("target_coins"), sent.getValue().invalidFields());
        verify(service, never()).rectifyResult(any());
    }

    @Test
    @DisplayName("Con la identidad rota la rectificación va al DLT y no toca al orquestador")
    void aRectificationWithoutIdentityIsMalformed() throws Exception {
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(event("CHALLENGE_RESULT_RECTIFIED",
                "{\"id_user\":\"stu-1\",\"result_revision\":1,\"status\":\"APPROVED\",\"target_coins\":1}")));
        verifyNoInteractions(service);
    }

    @Test
    @DisplayName("La rectificación se atiende solo con el flag prendido: apagado el tipo no se reclama")
    void theRectificationIsClaimedOnlyWithItsFlag() {
        ChallengeEventsInboundHandler off = new ChallengeEventsInboundHandler(service, lifeParameters, false);

        assertTrue(handler.eventTypes().contains("CHALLENGE_RESULT_RECTIFIED"));
        assertFalse(off.eventTypes().contains("CHALLENGE_RESULT_RECTIFIED"));
        assertEquals(Set.of("CHALLENGE_COMPLETED", "CHALLENGE_ABORTED", "CHALLENGE_REVERSED"), off.eventTypes());
    }

    @Test
    @DisplayName("Sin la propiedad definida el handler atiende la rectificación (default true)")
    void theRectificationIsClaimedWhenThePropertyIsMissing() {
        new ApplicationContextRunner()
                .withBean(ChallengeResolutionService.class, () -> service)
                .withBean(LifeParametersProvider.class, () -> lifeParameters)
                .withPropertyValues("app.challenges.resolver.enabled=true")
                .withUserConfiguration(ChallengeEventsInboundHandler.class)
                .run(context -> assertTrue(context.getBean(ChallengeEventsInboundHandler.class).eventTypes()
                        .contains("CHALLENGE_RESULT_RECTIFIED")));
    }

    @Test
    @DisplayName("Un CHALLENGE_REVERSED que agoto los reintentos se rechaza con TECHNICAL_FAILURE")
    void anExhaustedReversalIsRefusedAsATechnicalFailure() throws Exception {
        handler.onRetriesExhausted(event("CHALLENGE_REVERSED", reversal(payload("APPROVED", ""), "Motivo",
                PROFESSOR_ID, "PROFESSOR")), new IllegalStateException("database down"));

        ArgumentCaptor<ChallengeReversalRejectionCommand> sent =
                ArgumentCaptor.forClass(ChallengeReversalRejectionCommand.class);
        verify(service).rejectReversal(sent.capture());
        assertEquals("TECHNICAL_FAILURE", sent.getValue().reason());
        assertEquals(EVENT_ID, sent.getValue().eventId());
        assertEquals("att-1", sent.getValue().challengeId());
        assertTrue(sent.getValue().invalidFields().isEmpty());
        verifyNoMoreInteractions(service);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CHALLENGE_COMPLETED", "CHALLENGE_ABORTED"})
    @DisplayName("Un cierre que agota los reintentos se responde con TECHNICAL_FAILURE")
    void anExhaustedClosureIsAnsweredAsATechnicalFailure(String eventType) throws Exception {
        handler.onRetriesExhausted(event(eventType, payload("APPROVED", "")), new IllegalStateException("down"));

        ArgumentCaptor<ChallengeTechnicalFailureCommand> sent =
                ArgumentCaptor.forClass(ChallengeTechnicalFailureCommand.class);
        verify(service).rejectClosureTechnicalFailure(sent.capture());
        assertEquals(EVENT_ID, sent.getValue().eventId());
        assertEquals(PRODUCER, sent.getValue().producer());
        assertEquals("att-1", sent.getValue().challengeId());
        assertNull(sent.getValue().resultRevision());
        verifyNoMoreInteractions(service);
    }

    @Test
    @DisplayName("Una rectificación que agota los reintentos se responde con TECHNICAL_FAILURE y su revisión")
    void anExhaustedRectificationIsAnsweredAsATechnicalFailureWithItsRevision() throws Exception {
        handler.onRetriesExhausted(event("CHALLENGE_RESULT_RECTIFIED", rectified(
                "\"result_revision\":4,\"status\":\"APPROVED\",\"target_coins\":25.5")),
                new IllegalStateException("down"));

        ArgumentCaptor<ChallengeTechnicalFailureCommand> sent =
                ArgumentCaptor.forClass(ChallengeTechnicalFailureCommand.class);
        verify(service).rejectRectificationTechnicalFailure(sent.capture());
        assertEquals(EVENT_ID, sent.getValue().eventId());
        assertEquals(4, sent.getValue().resultRevision());
        verifyNoMoreInteractions(service);
    }

    @Test
    @DisplayName("Una rectificación sin revisión legible se responde igual, con la revisión en null")
    void anExhaustedRectificationWithoutAReadableRevisionIsStillAnswered() throws Exception {
        handler.onRetriesExhausted(event("CHALLENGE_RESULT_RECTIFIED", rectified("\"result_revision\":0")),
                new IllegalStateException("down"));

        ArgumentCaptor<ChallengeTechnicalFailureCommand> sent =
                ArgumentCaptor.forClass(ChallengeTechnicalFailureCommand.class);
        verify(service).rejectRectificationTechnicalFailure(sent.capture());
        assertNull(sent.getValue().resultRevision());
    }
}
