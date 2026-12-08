package ar.edu.utn.frc.tup.p4.entity.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeSettlementStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.UUID;

/**
 * Authoritative per-attempt life outcome record in {@code challenge_life_outcomes}.
 * Preserves the immutable initial settlement outcome and holds the versioned current outcome
 * across rectifications and reversals.
 */
@Entity
@Table(
        name = "challenge_life_outcomes",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_challenge_life_outcomes_account_challenge",
                columnNames = {"account_id", "challenge_id"}
        )
)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SuppressWarnings({"PMD.CommentSize", "PMD.NullAssignment", "PMD.AvoidLiteralsInIfCondition"})
public class ChallengeLifeOutcomeEntity {

    /** Technical user when no person actor is involved. */
    public static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";

    /** uuid length. */
    private static final int UUID_LENGTH = 36;
    /** reason length. */
    private static final int REASON_LENGTH = 40;

    /** id. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = UUID_LENGTH)
    private UUID id;

    /** account id. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = UUID_LENGTH)
    private UUID accountId;

    /** challenge id. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "challenge_id", nullable = false, updatable = false, length = UUID_LENGTH)
    private String challengeId;

    /** closure type. */
    @Enumerated(EnumType.STRING)
    @Column(name = "closure_type", nullable = false, updatable = false)
    private ChallengeClosureType closureType;

    /** settlement status. */
    @Enumerated(EnumType.STRING)
    @Column(name = "settlement_status", nullable = false)
    private ChallengeLifeSettlementStatus settlementStatus;

    /** outcome version. */
    @Column(name = "outcome_version")
    private Integer outcomeVersion;

    /** result revision. */
    @Column(name = "result_revision", nullable = false)
    private int resultRevision;

    /** reversed. */
    @Column(name = "reversed", nullable = false)
    private boolean reversed;

    /** initial life delta. */
    @Column(name = "initial_life_delta", updatable = false)
    private Integer initialLifeDelta;

    /** initial life reason. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "initial_life_reason", updatable = false, length = REASON_LENGTH)
    private ChallengeLifeOutcomeReason initialLifeReason;

    /** initial event id. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "initial_event_id", nullable = false, updatable = false, length = UUID_LENGTH)
    private String initialEventId;

    /** last life delta. */
    @Column(name = "last_life_delta", nullable = false)
    private int lastLifeDelta;

    /** net life delta. */
    @Column(name = "net_life_delta")
    private Integer netLifeDelta;

    /** life reason. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "life_reason", length = REASON_LENGTH)
    private ChallengeLifeOutcomeReason lifeReason;

    /** correlation id. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "correlation_id", nullable = false, length = UUID_LENGTH)
    private String correlationId;

    /** created datetime. */
    @Column(name = "created_datetime", nullable = false, updatable = false)
    private LocalDateTime createdDatetime;

    /** created user. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "created_user", nullable = false, updatable = false, length = UUID_LENGTH)
    private String createdUser;

    /** last updated datetime. */
    @Column(name = "last_updated_datetime", nullable = false)
    private LocalDateTime lastUpdatedDatetime;

    /** last updated user. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "last_updated_user", nullable = false, length = UUID_LENGTH)
    private String lastUpdatedUser;

    /** active. */
    @Column(name = "is_active", nullable = false)
    private boolean active;

    /**
     * Builds the initial confirmed outcome row at settlement or abort time.
     * @param accountId locked account identifier
     * @param challengeId attempt identifier
     * @param closureType COMPLETED or ABORTED
     * @param lifeDelta signed initial life delta (-1, 0, 1)
     * @param lifeReason initial life outcome reason
     * @param eventId correlation event_id of the closure
     * @return transient entity at outcome_version = 1 and result_revision = 0
     */
    public static ChallengeLifeOutcomeEntity settled(
            UUID accountId,
            String challengeId,
            ChallengeClosureType closureType,
            int lifeDelta,
            ChallengeLifeOutcomeReason lifeReason,
            String eventId) {
        requireDeltaRange(lifeDelta);
        ChallengeLifeOutcomeEntity row = new ChallengeLifeOutcomeEntity();
        row.id = UUID.randomUUID();
        row.accountId = Objects.requireNonNull(accountId, "accountId is required");
        row.challengeId = requireIdentifier(challengeId, "challengeId");
        row.closureType = Objects.requireNonNull(closureType, "closureType is required");
        row.settlementStatus = closureType == ChallengeClosureType.ABORTED
                ? ChallengeLifeSettlementStatus.ABORTED
                : ChallengeLifeSettlementStatus.SETTLED;
        row.outcomeVersion = 1;
        row.resultRevision = 0;
        row.reversed = false;
        row.initialLifeDelta = lifeDelta;
        row.initialLifeReason = Objects.requireNonNull(lifeReason, "lifeReason is required");
        row.initialEventId = requireIdentifier(eventId, "eventId");
        row.lastLifeDelta = lifeDelta;
        row.netLifeDelta = lifeDelta;
        row.lifeReason = lifeReason;
        row.correlationId = row.initialEventId;
        row.createdUser = SYSTEM_USER;
        row.lastUpdatedUser = SYSTEM_USER;
        row.active = true;
        return row;
    }

    /**
     * Builds a baseline outcome row from a historical settlement (prior to this table)
     * when a rectification or reversal arrives for it.
     * @param accountId locked account identifier
     * @param challengeId attempt identifier
     * @param closureType original closure type
     * @param initialEventId original settlement event_id
     * @param initialLifeDelta verified historical initial delta, or null if ambiguous
     * @param initialLifeReason verified historical initial reason, or null if ambiguous
     * @param resultRevision last verified Motor revision, or zero when none exists
     * @return transient entity representing the historical baseline before applying the mutation
     */
    public static ChallengeLifeOutcomeEntity fromHistoricalBaseline(
            UUID accountId,
            String challengeId,
            ChallengeClosureType closureType,
            String initialEventId,
            Integer initialLifeDelta,
            ChallengeLifeOutcomeReason initialLifeReason,
            int resultRevision) {
        if (initialLifeDelta != null) {
            requireDeltaRange(initialLifeDelta);
        }
        if (resultRevision < 0) {
            throw new IllegalArgumentException("resultRevision must be non-negative");
        }
        ChallengeLifeOutcomeEntity row = new ChallengeLifeOutcomeEntity();
        row.id = UUID.randomUUID();
        row.accountId = Objects.requireNonNull(accountId, "accountId is required");
        row.challengeId = requireIdentifier(challengeId, "challengeId");
        row.closureType = Objects.requireNonNull(closureType, "closureType is required");
        row.settlementStatus = closureType == ChallengeClosureType.ABORTED
                ? ChallengeLifeSettlementStatus.ABORTED
                : ChallengeLifeSettlementStatus.SETTLED;
        row.outcomeVersion = initialLifeDelta != null ? 1 : null;
        row.resultRevision = resultRevision;
        row.reversed = false;
        row.initialLifeDelta = initialLifeDelta;
        row.initialLifeReason = initialLifeDelta != null ? initialLifeReason : null;
        row.initialEventId = requireIdentifier(initialEventId, "initialEventId");
        row.lastLifeDelta = initialLifeDelta != null ? initialLifeDelta : 0;
        row.netLifeDelta = initialLifeDelta;
        row.lifeReason = initialLifeDelta != null ? initialLifeReason : null;
        row.correlationId = row.initialEventId;
        row.createdUser = SYSTEM_USER;
        row.lastUpdatedUser = SYSTEM_USER;
        row.active = true;
        return row;
    }

    /**
     * Advances the outcome snapshot for a rectification revision.
     * @param revision applied result_revision (>= 1)
     * @param appliedLifeDelta incremental signed life delta of this revision (-1, 0, 1)
     * @param effectiveReason resulting life outcome reason after this revision
     * @param eventId correlation event_id of the rectification
     */
    public void applyRectification(
            int revision,
            int appliedLifeDelta,
            ChallengeLifeOutcomeReason effectiveReason,
            String eventId) {
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be >= 1");
        }
        requireDeltaRange(appliedLifeDelta);
        this.settlementStatus = ChallengeLifeSettlementStatus.RECTIFIED;
        this.resultRevision = revision;
        this.reversed = false;
        this.lastLifeDelta = appliedLifeDelta;
        if (this.outcomeVersion != null && this.netLifeDelta != null) {
            this.outcomeVersion = this.outcomeVersion + 1;
            this.netLifeDelta = this.netLifeDelta + appliedLifeDelta;
            if (effectiveReason != null) {
                this.lifeReason = effectiveReason;
            }
        } else {
            this.outcomeVersion = null;
            this.netLifeDelta = null;
            this.lifeReason = null;
        }
        this.correlationId = requireIdentifier(eventId, "eventId");
        this.lastUpdatedUser = SYSTEM_USER;
    }

    /**
     * Advances the outcome snapshot for a reversal of the attempt.
     * @param reversalLifeDelta incremental signed life delta applied by the reversal (-1, 0, 1)
     * @param reversalReason reason describing the reversal's life effect
     * @param eventId correlation event_id of the reversal
     */
    public void applyReversal(
            int reversalLifeDelta,
            ChallengeLifeOutcomeReason reversalReason,
            String eventId) {
        requireDeltaRange(reversalLifeDelta);
        this.settlementStatus = ChallengeLifeSettlementStatus.REVERSED;
        this.reversed = true;
        this.lastLifeDelta = reversalLifeDelta;
        if (this.outcomeVersion != null && this.netLifeDelta != null) {
            this.outcomeVersion = this.outcomeVersion + 1;
            this.netLifeDelta = this.netLifeDelta + reversalLifeDelta;
            this.lifeReason = reversalReason;
        } else {
            this.outcomeVersion = null;
            this.netLifeDelta = null;
            this.lifeReason = null;
        }
        this.correlationId = requireIdentifier(eventId, "eventId");
        this.lastUpdatedUser = SYSTEM_USER;
    }

    /**
     * Converts this entity into an immutable domain snapshot.
     * @return current snapshot
     */
    public ChallengeLifeOutcomeSnapshot toSnapshot() {
        if (outcomeVersion == null || netLifeDelta == null) {
            return new ChallengeLifeOutcomeSnapshot(
                    ChallengeLifeSettlementStatus.UNKNOWN,
                    closureType,
                    reversed,
                    null,
                    resultRevision,
                    correlationId,
                    initialEventId,
                    null,
                    null,
                    lastLifeDelta,
                    null,
                    null);
        }
        return new ChallengeLifeOutcomeSnapshot(
                settlementStatus,
                closureType,
                reversed,
                outcomeVersion,
                resultRevision,
                correlationId,
                initialEventId,
                initialLifeDelta,
                initialLifeReason,
                lastLifeDelta,
                netLifeDelta,
                lifeReason);
    }

    /** Fills the audit columns before the first insert. */
    @PrePersist
    void onCreate() {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (createdDatetime == null) {
            createdDatetime = now;
        }
        if (lastUpdatedDatetime == null) {
            lastUpdatedDatetime = createdDatetime;
        }
        if (createdUser == null) {
            createdUser = SYSTEM_USER;
        }
        if (lastUpdatedUser == null) {
            lastUpdatedUser = createdUser;
        }
        active = true;
    }

    /** Refreshes the audit columns before each update. */
    @PreUpdate
    void onUpdate() {
        lastUpdatedDatetime = LocalDateTime.now(ZoneOffset.UTC);
        if (lastUpdatedUser == null) {
            lastUpdatedUser = SYSTEM_USER;
        }
    }

    private static void requireDeltaRange(int delta) {
        if (delta < -1 || delta > 1) {
            throw new IllegalArgumentException("lifeDelta must be -1, 0, or 1");
        }
    }

    private static String requireIdentifier(String value, String name) {
        if (value == null || value.isBlank() || value.length() > UUID_LENGTH) {
            throw new IllegalArgumentException(name + " must be a non-blank identifier of at most 36 characters");
        }
        return value;
    }
}
