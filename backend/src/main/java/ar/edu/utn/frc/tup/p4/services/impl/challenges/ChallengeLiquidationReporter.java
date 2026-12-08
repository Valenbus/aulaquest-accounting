package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationAdjustedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationAdjustmentRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationAppliedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationEventType;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationReversalRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.challenges.LiquidationReversedPayload;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Tells how a closure of Motor ended: an outbox row, an audit line and a
 * metric. The caller owns the transaction: the row commits or rolls back
 * with the closure, and the audit line and the metric wait for the commit.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeLiquidationReporter {

    /** Routing key of the challenges domain. */
    private static final String AGGREGATE_TYPE = "CHALLENGE";

    /** Audit action of an applied rectification. */
    private static final String AUDIT_ADJUSTED = "CHALLENGE_RESULT_ADJUSTED";

    /** Shared outbox. */
    private final OutboxEventPort outboxEventPort;

    /** Serializer of the payloads. */
    private final ObjectMapper objectMapper;

    /** The only writer of the audit log. */
    private final AuditLogger auditLogger;

    /** Counter of how each closure ended. */
    private final ChallengeLiquidationMetrics metrics;

    /**
     * Publishes LIQUIDATION_APPLIED with the confirmed per-attempt life outcome snapshot.
     * @param closure closure that was processed
     * @param accountId account that was locked for it
     * @param result how it ended, never REJECTED
     * @param lifeOutcome confirmed life outcome snapshot
     */
    void applied(
            LiquidationClosure closure,
            UUID accountId,
            ChallengeLiquidationMetrics.Result result,
            ChallengeLifeOutcomeSnapshot lifeOutcome) {
        Integer lifeDelta = lifeOutcome.lastLifeDelta();
        Integer netLifeDelta = lifeOutcome.netLifeDelta();
        ChallengeLifeOutcomeReason lifeReason = lifeOutcome.lifeReason();
        Integer resultRevision = lifeOutcome.resultRevision();
        Integer outcomeVersion = lifeOutcome.outcomeVersion();
        ChallengeLifeSettlementStatus settlementStatus = lifeOutcome.settlementStatus();
        append(LiquidationEventType.LIQUIDATION_APPLIED, closure,
                new LiquidationAppliedPayload(
                        closure.eventId(),
                        closure.studentId(),
                        closure.courseId(),
                        closure.challengeId(),
                        lifeDelta,
                        netLifeDelta,
                        lifeReason,
                        resultRevision,
                        outcomeVersion,
                        settlementStatus));
        auditLogger.record(audit(LiquidationEventType.LIQUIDATION_APPLIED, closure, AuditResult.SUCCESS)
                .accountId(accountId)
                .detail("outcome", result.name().toLowerCase(Locale.ROOT))
                .build());
        metrics.applied(result);
    }

    /**
     * Publishes LIQUIDATION_REJECTED: the closure was refused.
     * @param closure closure that was refused
     * @param reason reason of the rejection
     * @param invalidFields invalid fields, only for INVALID_PAYLOAD; empty otherwise
     */
    void rejected(LiquidationClosure closure, String reason, List<String> invalidFields) {
        append(LiquidationEventType.LIQUIDATION_REJECTED, closure,
                new LiquidationRejectedPayload(closure.eventId(), closure.studentId(), closure.courseId(),
                        closure.challengeId(), reason, invalidFields));
        AuditEvent.Builder line = audit(LiquidationEventType.LIQUIDATION_REJECTED, closure, AuditResult.REJECTED)
                .reason(reason);
        if (!invalidFields.isEmpty()) {
            // Only the names of the fields, never their values.
            line.detail("invalidFields", String.join(",", invalidFields));
        }
        auditLogger.record(line.build());
        metrics.rejected(reason);
    }

    /**
     * Publishes LIQUIDATION_REVERSED: the reversal of a settled attempt was applied.
     * @param closure CHALLENGE_REVERSED that was processed
     * @param accountId account that was locked for it
     * @param outcome what was given back
     */
    void reversed(LiquidationClosure closure, UUID accountId, ReversalOutcome outcome) {
        ChallengeLifeOutcomeSnapshot snapshot = outcome.lifeOutcome();
        int lifeDelta = snapshot.lastLifeDelta();
        Integer netLifeDelta = snapshot.netLifeDelta();
        ChallengeLifeOutcomeReason lifeReason = snapshot.lifeReason();
        int resultRevision = snapshot.resultRevision();
        Integer outcomeVersion = snapshot.outcomeVersion();
        append(LiquidationEventType.LIQUIDATION_REVERSED, closure,
                new LiquidationReversedPayload(
                        closure.eventId(),
                        closure.studentId(),
                        closure.courseId(),
                        closure.challengeId(),
                        lifeDelta,
                        netLifeDelta,
                        lifeReason,
                        resultRevision,
                        outcomeVersion,
                        snapshot.settlementStatus()));
        auditLogger.record(audit(LiquidationEventType.LIQUIDATION_REVERSED, closure, AuditResult.SUCCESS)
                .accountId(accountId)
                .detail("coinsReversed", outcome.coinsReversed())
                .detail("lifeReversed", outcome.lifeReversed())
                .detail("chargesRestored", outcome.chargesRestored())
                .build());
        metrics.applied(ChallengeLiquidationMetrics.Result.REVERSED);
    }

    /**
     * Publishes LIQUIDATION_REVERSAL_REJECTED: the reversal was refused and
     * nothing changed.
     * @param closure CHALLENGE_REVERSED that was refused
     * @param reason reason of the rejection
     * @param invalidFields field names for the audit line; empty otherwise
     */
    void reversalRejected(LiquidationClosure closure, String reason, List<String> invalidFields) {
        append(LiquidationEventType.LIQUIDATION_REVERSAL_REJECTED, closure,
                new LiquidationReversalRejectedPayload(closure.eventId(), closure.studentId(), closure.courseId(),
                        closure.challengeId(), reason));
        AuditEvent.Builder line = audit(LiquidationEventType.LIQUIDATION_REVERSAL_REJECTED, closure,
                AuditResult.REJECTED).reason(reason);
        if (!invalidFields.isEmpty()) {
            // Only the names of the fields, never their values.
            line.detail("invalidFields", String.join(",", invalidFields));
        }
        auditLogger.record(line.build());
        metrics.reversalRejected(reason);
    }

    /**
     * Publishes LIQUIDATION_ADJUSTED: the rectification was applied.
     * @param closure CHALLENGE_RESULT_RECTIFIED that was processed
     * @param accountId account that was locked for it
     * @param resultRevision revision that was applied
     * @param outcome what the rectification moved: coins, life and the charge of
     *     the shield; the charge never goes to Motor, only the audit line carries it
     */
    void adjusted(LiquidationClosure closure, UUID accountId, int resultRevision, AdjustmentOutcome outcome) {
        ChallengeLifeOutcomeSnapshot snapshot = outcome.lifeOutcome();
        Integer netLifeDelta = snapshot.netLifeDelta();
        ChallengeLifeOutcomeReason lifeReason = snapshot.lifeReason();
        Integer outcomeVersion = snapshot.outcomeVersion();
        append(LiquidationEventType.LIQUIDATION_ADJUSTED, closure,
                new LiquidationAdjustedPayload(
                        closure.eventId(),
                        closure.studentId(),
                        closure.courseId(),
                        closure.challengeId(),
                        resultRevision,
                        outcome.coinsDelta(),
                        outcome.coinsTotal(),
                        outcome.lifeDelta(),
                        netLifeDelta,
                        lifeReason,
                        outcomeVersion,
                        snapshot.settlementStatus()));
        auditLogger.record(AuditEvent.of(AUDIT_ADJUSTED, AuditActor.service(closure.producer()),
                        AuditResult.SUCCESS)
                .reference(closure.challengeId())
                .accountId(accountId)
                .detail("eventId", closure.eventId())
                .detail("resultRevision", resultRevision)
                .detail("coinsDelta", outcome.coinsDelta())
                .detail("coinsTotal", outcome.coinsTotal())
                .detail("lifeDelta", outcome.lifeDelta())
                .detail("chargesDelta", outcome.chargesDelta())
                .build());
        metrics.applied(ChallengeLiquidationMetrics.Result.ADJUSTED);
    }

    /**
     * Publishes LIQUIDATION_ADJUSTMENT_REJECTED: the rectification was refused and
     * nothing changed.
     * @param closure CHALLENGE_RESULT_RECTIFIED that was refused
     * @param resultRevision revision of the event, null if it could not be read
     * @param reason reason of the rejection
     * @param invalidFields field names, only for INVALID_PAYLOAD; empty otherwise
     */
    void adjustmentRejected(LiquidationClosure closure, Integer resultRevision, String reason,
                            List<String> invalidFields) {
        append(LiquidationEventType.LIQUIDATION_ADJUSTMENT_REJECTED, closure,
                new LiquidationAdjustmentRejectedPayload(closure.eventId(), closure.studentId(),
                        closure.courseId(), closure.challengeId(), resultRevision, reason, invalidFields));
        AuditEvent.Builder line = audit(LiquidationEventType.LIQUIDATION_ADJUSTMENT_REJECTED, closure,
                AuditResult.REJECTED).reason(reason);
        if (!invalidFields.isEmpty()) {
            // Only the names of the fields, never their values.
            line.detail("invalidFields", String.join(",", invalidFields));
        }
        auditLogger.record(line.build());
        metrics.adjustmentRejected(reason);
    }

    // The audit line is named like the event; only the rest changes.
    private AuditEvent.Builder audit(LiquidationEventType type, LiquidationClosure closure, AuditResult result) {
        return AuditEvent.of(type.name(), AuditActor.service(closure.producer()), result)
                .reference(closure.challengeId())
                .detail("eventId", closure.eventId());
    }

    // Its own eventId, never the one of the Motor closure (that one goes in
    // correlationId): the receiver deduplicates by eventId.
    private void append(LiquidationEventType type, LiquidationClosure closure, Object payload) {
        outboxEventPort.append(OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AGGREGATE_TYPE)
                .aggregateId(closure.challengeId())
                .partitionKey(closure.studentId() + ":" + closure.courseId())
                .eventType(type.name())
                .payload(serialize(type, payload))
                .build());
    }

    private String serialize(LiquidationEventType type, Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo serializar el payload de " + type, e);
        }
    }
}
