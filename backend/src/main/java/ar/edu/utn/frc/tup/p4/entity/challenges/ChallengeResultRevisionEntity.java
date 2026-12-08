package ar.edu.utn.frc.tup.p4.entity.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptState;
import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One rectification of the result of an attempt that Accounting applied, per account,
 * attempt and revision (challenge_result_revisions). Append-only: only the native
 * statement of its repository inserts it, and it is never updated.
 */
@Entity
@Table(name = "challenge_result_revisions",
        uniqueConstraints = @UniqueConstraint(name = "uq_challenge_result_revisions_attempt",
                columnNames = {"account_id", "challenge_id", "result_revision"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
// Checkstyle requires one @param per factory argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public class ChallengeResultRevisionEntity {

    /** Length of identifiers stored as CHAR(36). */
    private static final int IDENTIFIER_LENGTH = 36;

    /** Identifier of the row, never reused. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID id;
    /** Account that was locked for the rectification. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID accountId;
    /** Attempt that was rectified: the id_attempt of Motor. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "challenge_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String challengeId;
    /** Revision of the result, as Motor numbers it. */
    @Column(name = "result_revision", nullable = false, updatable = false)
    private int resultRevision;
    /** Coins the attempt is worth after this revision, as Motor reported. */
    @Column(name = "target_coins", nullable = false, updatable = false)
    private BigDecimal targetCoins;
    /** Delta written to the ledger, with sign; zero when nothing moved. */
    @Column(name = "applied_coins", nullable = false, updatable = false)
    private BigDecimal appliedCoins;
    /** Verdict that Accounting has applied after this revision. Native ENUM. */
    @Enumerated(EnumType.STRING)
    @Column(name = "verdict", nullable = false, updatable = false)
    private AttemptStatus verdict;
    /** The attempt cost a life after this revision. */
    @Column(name = "life_lost", nullable = false, updatable = false)
    private boolean lifeLost;
    /** A shield has a charge spent for the attempt after this revision. */
    @Column(name = "shield_spent", nullable = false, updatable = false)
    private boolean shieldSpent;
    /** A recovery attempt counts as a life won after this revision. */
    @Column(name = "life_recovered", nullable = false, updatable = false)
    private boolean lifeRecovered;
    /** eventId of the rectification that created the row. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "event_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String eventId;
    /** Creation instant, set by the database. */
    @Column(name = "created_datetime", nullable = false, insertable = false, updatable = false)
    private LocalDateTime createdDatetime;
    /** Technical actor that created the row. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "created_user", nullable = false, insertable = false, updatable = false,
            length = IDENTIFIER_LENGTH)
    private String createdUser;
    /** Last update instant, set by the database; equal to the creation. */
    @Column(name = "last_updated_datetime", nullable = false, insertable = false, updatable = false)
    private LocalDateTime lastUpdatedDatetime;
    /** Technical actor of the last update; equal to the creator. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "last_updated_user", nullable = false, insertable = false, updatable = false,
            length = IDENTIFIER_LENGTH)
    private String lastUpdatedUser;
    /** Audit convention flag; always true. */
    @Column(name = "is_active", nullable = false, insertable = false, updatable = false)
    private boolean active;

    /**
     * Builds the row of an applied rectification.
     * @param account account locked for the rectification
     * @param challenge attempt identifier
     * @param revision revision of the result, at least 1
     * @param target coins the attempt is worth now, not negative
     * @param applied delta written to the ledger, with sign
     * @param result verdict applied after this revision
     * @param event eventId of the rectification
     * @return transient row for the native insert
     */
    public static ChallengeResultRevisionEntity applied(UUID account, String challenge, int revision,
                                                        BigDecimal target, BigDecimal applied,
                                                        AttemptStatus result, String event) {
        if (account == null || target == null || applied == null || result == null || revision < 1
                || target.signum() < 0) {
            throw new IllegalArgumentException("Invalid result revision");
        }
        ChallengeResultRevisionEntity row = new ChallengeResultRevisionEntity();
        row.id = UUID.randomUUID();
        row.accountId = account;
        row.challengeId = identifier(challenge, "challenge");
        row.resultRevision = revision;
        row.targetCoins = target;
        row.appliedCoins = applied;
        row.verdict = result;
        row.eventId = identifier(event, "event");
        row.active = true;
        return row;
    }

    /**
     * Sets the state of the attempt after this revision. Call it before the insert: the row is
     * still transient and the state is part of it.
     * @param state life and shield state the revision leaves
     * @return this row
     */
    public ChallengeResultRevisionEntity withState(AttemptState state) {
        if (state == null) {
            throw new IllegalArgumentException("Invalid attempt state");
        }
        this.lifeLost = state.lifeLost();
        this.shieldSpent = state.shieldSpent();
        this.lifeRecovered = state.lifeRecovered();
        return this;
    }

    private static String identifier(String value, String name) {
        if (value == null || value.isBlank() || value.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        return value;
    }
}
