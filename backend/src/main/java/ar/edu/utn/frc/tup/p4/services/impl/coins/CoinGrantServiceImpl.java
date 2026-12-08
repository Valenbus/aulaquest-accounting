package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConcept;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConceptResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.exceptions.BusinessException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Everything that happens before the transaction: identity, authorization (which calls Courses
 * and never runs with a transaction open) and the shape of the request.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.grant.enabled", havingValue = "true")
public class CoinGrantServiceImpl implements CoinGrantService {

    /** Name of the field of the recipients in the errors of the request. */
    private static final String STUDENT_IDS = "student_ids";
    /** Name of the field of the concept in the errors of the request. */
    private static final String CONCEPT = "concept";
    /** Name of the field of the reason in the errors of the request. */
    private static final String REASON = "reason";

    /** Who is calling, from the identity the Gateway verified. */
    private final AccountIdentityProvider identity;
    /** Decides who may do it. */
    private final AccountAuthorizationService authorization;
    /** What is enabled. */
    private final CoinGrantProperties properties;
    /** Limit of the amount in force. */
    private final CoinGrantLimits limits;
    /** Writes the operation in its transaction. */
    private final CoinGrantWriter writer;
    /** Writes the line of a rejection. */
    private final AuditLogger auditLogger;
    /** Counts how each request ended. */
    private final CoinsGrantMetrics metrics;

    /** {@inheritDoc} */
    @Override
    public CoinGrantOutcome grant(String courseId, CoinGrantRequest request) {
        AuthenticatedActor actor = identity.currentActor();
        ActorRole role = authorization.authorizeCoinGrant(actor, courseId, properties.allowedRoles());
        List<String> students = canonicalStudents(request);
        String reason = reasonOf(request);
        CoinGrantCommand command = new CoinGrantCommand(request.grantId(), courseId, request.operation(),
                request.amount().setScale(2, RoundingMode.UNNECESSARY), reason, request.target(),
                students, UUID.fromString(actor.subjectId()), role);
        try {
            CoinGrantOutcome outcome = writer.apply(command);
            metrics.finished(command.operation(), outcome.replayed());
            return outcome;
        } catch (CoinGrantRejectedException rejected) {
            // recordNow: the transaction, if there was one, rolled back.
            auditLogger.recordNow(AuditEvent.of(CoinGrantWriter.AUDIT_ACTION,
                            AuditActor.user(actor.subjectId(), role.name()), AuditResult.REJECTED)
                    .reference(command.grantId()).reason(rejected.getRejection().name())
                    .detail("operation", command.operation()).detail("target", command.target())
                    .detail("amount", command.amount()).build());
            metrics.rejected(command.operation(), rejected.getRejection());
            throw rejected;
        }
    }

    /** {@inheritDoc} */
    @Override
    public CoinGrantPolicyResponse policy(String courseId) {
        authorization.authorizeCoinGrant(identity.currentActor(), courseId, properties.allowedRoles());
        return new CoinGrantPolicyResponse(properties.allowedTargets(), properties.debitEnabled(),
                limits.maxAmount(), properties.maxStudents(),
                Arrays.stream(CoinGrantConcept.values()).map(CoinGrantConceptResponse::of).toList());
    }

    // The ledger keeps one text: the label of the concept or what the person wrote for OTHER.
    private static String reasonOf(CoinGrantRequest request) {
        CoinGrantConcept concept = request.concept();
        if (!concept.admits(request.operation())) {
            throw invalid(CONCEPT, FieldErrorCode.VALIDATION_INVALID_VALUE, "concept does not apply to the operation");
        }
        String reason = request.reason();
        if (!concept.requiresReason()) {
            if (reason != null) {
                throw invalid(REASON, FieldErrorCode.VALIDATION_INVALID_VALUE, "reason goes only with concept other");
            }
            return concept.label();
        }
        if (reason == null || reason.isBlank()) {
            throw invalid(REASON, FieldErrorCode.VALIDATION_REQUIRED, "reason is required with concept other");
        }
        return reason;
    }

    // A malformed list is a badly built request, not an invalid student: it never gets to skipped.
    private static List<String> canonicalStudents(CoinGrantRequest request) {
        List<String> requested = request.studentIds();
        boolean rightSize = switch (request.target()) {
            case SINGLE -> requested.size() == 1;
            case SELECTED -> !requested.isEmpty();
            case ALL_ACTIVE -> requested.isEmpty();
        };
        if (!rightSize) {
            throw invalidStudents(FieldErrorCode.VALIDATION_INVALID_VALUE,
                    "student_ids does not match target " + request.target().name().toLowerCase(Locale.ROOT));
        }
        List<String> students = new ArrayList<>(requested.size());
        Set<String> seen = new HashSet<>();
        for (String student : requested) {
            String canonical = canonicalUuid(student).orElseThrow(() -> invalidStudents(
                    FieldErrorCode.VALIDATION_INVALID_FORMAT, "student_ids must be UUIDs"));
            if (!seen.add(canonical)) {
                throw invalidStudents(FieldErrorCode.VALIDATION_INVALID_VALUE, "student_ids has repeated students");
            }
            students.add(canonical);
        }
        return request.target() == CoinGrantTarget.ALL_ACTIVE ? List.of() : List.copyOf(students);
    }

    private static Optional<String> canonicalUuid(String student) {
        try {
            return Optional.of(UUID.fromString(student).toString());
        } catch (IllegalArgumentException | NullPointerException exception) {
            return Optional.empty();
        }
    }

    private static BusinessException invalidStudents(FieldErrorCode code, String message) {
        return invalid(STUDENT_IDS, code, message);
    }

    private static BusinessException invalid(String field, FieldErrorCode code, String message) {
        return new BusinessException(ApiErrorCode.VALIDATION_ERROR, message,
                List.of(FieldErrorDetail.of(field, code)));
    }
}
