package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConcept;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantWriter;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsGrantMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** What happens before the transaction: authorization, the shape of the request and the configuration. */
class CoinGrantServiceImplTest {

    private static final String COHORT = "cohort-1";
    private static final String ACTOR_ID = "00000000-0000-4000-8000-0000000000a1";
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000b2";
    private static final Set<ActorRole> BOTH = EnumSet.of(ActorRole.PROFESSOR, ActorRole.ADMIN);
    private static final Set<CoinGrantTarget> ALL_TARGETS = EnumSet.allOf(CoinGrantTarget.class);
    private static final BigDecimal LIMIT = BigDecimal.TEN;
    private static final AuthenticatedActor ACTOR = new AuthenticatedActor(ACTOR_ID, Set.of("PROFESSOR"));

    private final AccountIdentityProvider identity = mock(AccountIdentityProvider.class);
    private final AccountAuthorizationService authorization = mock(AccountAuthorizationService.class);
    private final CoinGrantWriter writer = mock(CoinGrantWriter.class);
    private final AuditLogger audit = mock(AuditLogger.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private CoinGrantServiceImpl service(CoinGrantProperties properties) {
        when(identity.currentActor()).thenReturn(ACTOR);
        when(authorization.authorizeCoinGrant(eq(ACTOR), eq(COHORT), any())).thenReturn(ActorRole.PROFESSOR);
        return new CoinGrantServiceImpl(identity, authorization, properties, () -> LIMIT, writer, audit,
                new CoinsGrantMetrics(registry));
    }

    private static CoinGrantProperties open() {
        return new CoinGrantProperties(BOTH, ALL_TARGETS, true, null);
    }

    private static CoinGrantRequest request(CoinGrantOperation operation, String amount, CoinGrantTarget target,
                                            String... students) {
        return new CoinGrantRequest(UUID.randomUUID(), operation, new BigDecimal(amount), CoinGrantConcept.OTHER, "Clase 12",
                target, Arrays.asList(students));
    }

    private double count(String result, String action, String reason) {
        return registry.get(CoinsGrantMetrics.GRANT).tag("result", result).tag("action", action)
                .tag("reason", reason).counter().count();
    }

    private void assertInvalid(CoinGrantServiceImpl service, CoinGrantRequest request) {
        BusinessException invalid = assertThrows(BusinessException.class, () -> service.grant(COHORT, request));
        assertEquals(ApiErrorCode.VALIDATION_ERROR, invalid.getErrorCode());
        assertEquals("student_ids", invalid.getFieldErrors().get(0).field());
        verifyNoInteractions(writer);
    }

    @Test
    void aValidRequestReachesTheWriterWithTheVerifiedActor() {
        CoinGrantOutcome outcome = new CoinGrantOutcome(null, false);
        when(writer.apply(any())).thenReturn(outcome);

        assertSame(outcome, service(open()).grant(COHORT,
                request(CoinGrantOperation.CREDIT, "50.5", CoinGrantTarget.SINGLE, STUDENT.toUpperCase())));

        ArgumentCaptor<CoinGrantCommand> command = ArgumentCaptor.forClass(CoinGrantCommand.class);
        verify(writer).apply(command.capture());
        assertEquals(UUID.fromString(ACTOR_ID), command.getValue().actorId());
        assertEquals(ActorRole.PROFESSOR, command.getValue().actorRole());
        assertEquals(new BigDecimal("50.50"), command.getValue().amount());
        assertEquals(List.of(STUDENT), command.getValue().studentIds());
        assertEquals(1, count("applied", "credit", "none"));
    }

    @Test
    void theCommandFingerprintIgnoresTheOrderOfTheStudentsButNotTheAmount() {
        UUID grant = UUID.randomUUID();
        UUID actor = UUID.fromString(ACTOR_ID);
        CoinGrantCommand one = new CoinGrantCommand(grant, COHORT, CoinGrantOperation.CREDIT, BigDecimal.TEN, "r",
                CoinGrantTarget.SELECTED, List.of("a", "b"), actor, ActorRole.ADMIN);
        CoinGrantCommand sameStudents = new CoinGrantCommand(grant, COHORT, CoinGrantOperation.CREDIT, BigDecimal.TEN,
                "r", CoinGrantTarget.SELECTED, List.of("b", "a"), actor, ActorRole.PROFESSOR);
        CoinGrantCommand otherAmount = new CoinGrantCommand(grant, COHORT, CoinGrantOperation.CREDIT, BigDecimal.ONE,
                "r", CoinGrantTarget.SELECTED, List.of("a", "b"), actor, ActorRole.ADMIN);

        assertEquals(one.fingerprint(), sameStudents.fingerprint());
        assertNotEquals(one.fingerprint(), otherAmount.fingerprint());
    }

    @Test
    void aRetryCountsApart() {
        when(writer.apply(any())).thenReturn(new CoinGrantOutcome(null, true));

        service(open()).grant(COHORT, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SINGLE, STUDENT));

        assertEquals(1, count("replayed", "credit", "none"));
        assertEquals(0, count("applied", "credit", "none"));
    }

    @Test
    void anUnauthorizedActorNeverLearnsTheConfiguration() {
        CoinGrantServiceImpl service = service(new CoinGrantProperties(BOTH, ALL_TARGETS, false, null));
        when(authorization.authorizeCoinGrant(eq(ACTOR), eq(COHORT), any())).thenThrow(
                new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN));

        assertThrows(AccountAccessDeniedException.class, () -> service.grant(COHORT,
                request(CoinGrantOperation.DEBIT, "1", CoinGrantTarget.SINGLE, STUDENT)));
        verifyNoInteractions(writer);
    }

    @Test
    void theConfiguredRolesReachTheAuthorization() {
        Set<ActorRole> onlyProfessor = EnumSet.of(ActorRole.PROFESSOR);
        when(writer.apply(any())).thenReturn(new CoinGrantOutcome(null, false));

        service(new CoinGrantProperties(onlyProfessor, ALL_TARGETS, false, null)).grant(COHORT,
                request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SINGLE, STUDENT));

        verify(authorization).authorizeCoinGrant(ACTOR, COHORT, onlyProfessor);
    }

    @Test
    void aRejectionLeavesAnAuditLineAndCounts() {
        CoinGrantServiceImpl service = service(open());
        when(writer.apply(any())).thenThrow(new CoinGrantRejectedException(CoinGrantRejection.DEBIT_DISABLED));

        assertThrows(CoinGrantRejectedException.class, () -> service.grant(COHORT,
                request(CoinGrantOperation.DEBIT, "1", CoinGrantTarget.SINGLE, STUDENT)));

        verify(audit).recordNow(any(AuditEvent.class));
        assertEquals(1, count("rejected", "debit", "debit_disabled"));
    }

    @Test
    void theListOfStudentsMustFitTheTarget() {
        CoinGrantServiceImpl service = service(open());

        assertInvalid(service, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SINGLE));
        assertInvalid(service, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SINGLE, STUDENT, ACTOR_ID));
        assertInvalid(service, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SELECTED));
        assertInvalid(service, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.ALL_ACTIVE, STUDENT));
    }

    @Test
    void aRepeatedOrMalformedStudentIsABadRequestNotASkippedOne() {
        CoinGrantServiceImpl service = service(open());

        assertInvalid(service, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SELECTED, STUDENT,
                STUDENT.toUpperCase()));
        assertInvalid(service, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SELECTED, "stu-1"));
        assertInvalid(service, request(CoinGrantOperation.CREDIT, "1", CoinGrantTarget.SELECTED, (String) null));
    }

    @Test
    void thePolicyAnswersWhatIsEnabledAfterAuthorizing() {
        CoinGrantProperties properties = new CoinGrantProperties(BOTH, EnumSet.of(CoinGrantTarget.SINGLE), true, 5);

        CoinGrantPolicyResponse policy = service(properties).policy(COHORT);

        verify(authorization).authorizeCoinGrant(ACTOR, COHORT, BOTH);
        assertEquals(Set.of(CoinGrantTarget.SINGLE), policy.allowedTargets());
        assertEquals(true, policy.debitEnabled());
        assertEquals(LIMIT, policy.maxAmount());
        assertEquals(5, policy.maxStudents());
        assertEquals(CoinGrantConcept.values().length, policy.concepts().size());
    }

    @Test
    void aConceptOfTheListLeavesItsLabelAsTheReason() {
        when(writer.apply(any())).thenReturn(new CoinGrantOutcome(null, false));

        service(open()).grant(COHORT, withConcept(CoinGrantOperation.CREDIT, CoinGrantConcept.CLASS_WORK, null));

        ArgumentCaptor<CoinGrantCommand> command = ArgumentCaptor.forClass(CoinGrantCommand.class);
        verify(writer).apply(command.capture());
        assertEquals("Trabajo en clase", command.getValue().reason());
    }

    @Test
    void otherLeavesWhatThePersonWrote() {
        when(writer.apply(any())).thenReturn(new CoinGrantOutcome(null, false));

        service(open()).grant(COHORT, withConcept(CoinGrantOperation.DEBIT, CoinGrantConcept.OTHER, "A mano"));

        ArgumentCaptor<CoinGrantCommand> command = ArgumentCaptor.forClass(CoinGrantCommand.class);
        verify(writer).apply(command.capture());
        assertEquals("A mano", command.getValue().reason());
    }

    @Test
    void aConceptOfTheOtherOperationIsRefused() {
        assertInvalidField("concept",
                withConcept(CoinGrantOperation.DEBIT, CoinGrantConcept.CLASS_WORK, null));
        assertInvalidField("concept",
                withConcept(CoinGrantOperation.CREDIT, CoinGrantConcept.CREDIT_CORRECTION, null));
    }

    @Test
    void otherNeedsAReasonAndTheRestRefuseOne() {
        assertInvalidField("reason", withConcept(CoinGrantOperation.CREDIT, CoinGrantConcept.OTHER, null));
        assertInvalidField("reason", withConcept(CoinGrantOperation.CREDIT, CoinGrantConcept.OTHER, "  "));
        assertInvalidField("reason", withConcept(CoinGrantOperation.CREDIT, CoinGrantConcept.CLASS_WORK, "Extra"));
    }

    @Test
    void everyLabelFitsInTheColumnOfTheLedger() {
        for (CoinGrantConcept concept : CoinGrantConcept.values()) {
            assertTrue(concept.label().length() <= CoinGrantRequest.REASON_MAX_LENGTH, concept.name());
        }
    }

    private static CoinGrantRequest withConcept(CoinGrantOperation operation, CoinGrantConcept concept,
                                                String reason) {
        return new CoinGrantRequest(UUID.randomUUID(), operation, BigDecimal.ONE, concept, reason,
                CoinGrantTarget.SINGLE, List.of(STUDENT));
    }

    private void assertInvalidField(String field, CoinGrantRequest request) {
        BusinessException invalid = assertThrows(BusinessException.class,
                () -> service(open()).grant(COHORT, request));
        assertEquals(field, invalid.getFieldErrors().get(0).field());
        verifyNoInteractions(writer);
    }
}
