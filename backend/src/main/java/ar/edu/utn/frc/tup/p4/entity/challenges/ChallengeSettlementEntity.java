package ar.edu.utn.frc.tup.p4.entity.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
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

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * One closure of Motor that Accounting processed without rejection, per
 * account and attempt (challenge_settlements). Append-only: only the native
 * statement of its repository inserts it, and it is never updated.
 */
@Entity
@Table(name = "challenge_settlements",
        uniqueConstraints = @UniqueConstraint(name = "uq_challenge_settlements_account_challenge",
                columnNames = {"account_id", "challenge_id"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
// Checkstyle requires one @param per factory argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public class ChallengeSettlementEntity {

    /** Length of identifiers stored as CHAR(36). */
    private static final int IDENTIFIER_LENGTH = 36;

    /** Identifier of the row, never reused. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID id;
    /** Account that was locked for the closure. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID accountId;
    /** Attempt that was closed: the id_attempt of Motor. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "challenge_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String challengeId;
    /** How the first closure of the attempt ended. Native ENUM. */
    @Enumerated(EnumType.STRING)
    @Column(name = "closure_type", nullable = false, updatable = false)
    private ChallengeClosureType closureType;
    /** Challenge type of a completed closure; null for an abort. */
    @Enumerated(EnumType.STRING)
    @Column(name = "challenge_type", updatable = false)
    private ChallengeType challengeType;
    /** Verdict of a completed closure; null for an abort. */
    @Enumerated(EnumType.STRING)
    @Column(name = "verdict", updatable = false)
    private AttemptStatus verdict;
    /** eventId of the closure that created the row. */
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
     * Builds the row of a settled attempt (CHALLENGE_COMPLETED).
     * @param rowId identifier of the new row
     * @param account account locked for the closure
     * @param challenge attempt identifier
     * @param type challenge type informed by Motor
     * @param result verdict of the attempt
     * @param event eventId of the closure
     * @return transient row for the native insert
     */
    public static ChallengeSettlementEntity completed(UUID rowId, UUID account, String challenge,
                                                      ChallengeType type, AttemptStatus result, String event) {
        requireParameter(type, "type");
        requireParameter(result, "result");
        ChallengeSettlementEntity row = open(rowId, account, challenge, ChallengeClosureType.COMPLETED, event);
        row.challengeType = type;
        row.verdict = result;
        return row;
    }

    /**
     * Builds the row of an aborted attempt (CHALLENGE_ABORTED), without
     * challenge type nor verdict.
     * @param rowId identifier of the new row
     * @param account account locked for the closure
     * @param challenge attempt identifier
     * @param event eventId of the closure
     * @return transient row for the native insert
     */
    public static ChallengeSettlementEntity aborted(UUID rowId, UUID account, String challenge, String event) {
        return open(rowId, account, challenge, ChallengeClosureType.ABORTED, event);
    }

    private static ChallengeSettlementEntity open(UUID rowId, UUID account, String challenge,
                                                  ChallengeClosureType type, String event) {
        requireParameter(rowId, "rowId");
        requireParameter(account, "account");
        ChallengeSettlementEntity row = new ChallengeSettlementEntity();
        row.id = rowId;
        row.accountId = account;
        row.challengeId = identifier(challenge, "challenge");
        row.closureType = type;
        row.eventId = identifier(event, "event");
        row.active = true;
        return row;
    }

    private static String identifier(String value, String name) {
        if (value == null || value.isBlank() || value.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        return value;
    }

    private static void requireParameter(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
    }
}
