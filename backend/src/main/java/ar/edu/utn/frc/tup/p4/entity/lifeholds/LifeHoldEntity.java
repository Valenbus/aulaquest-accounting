package ar.edu.utn.frc.tup.p4.entity.lifeholds;

import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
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
import java.util.UUID;

/**
 * Persistent life reservation, mapping the life_holds table created by V6.
 * One hold per account and challenge. Each row is
 * terminal once released or committed and is never deleted. It has no expiration:
 * only a Motor event or the account deactivation ends it (issue #97).
 */
@Entity(name = "LifeHoldEntity")
@Table(name = "life_holds",
        uniqueConstraints = @UniqueConstraint(name = "uq_life_holds_account_challenge",
                columnNames = {"account_id", "challenge_id"}),
        indexes = {
            @Index(name = "idx_life_holds_account", columnList = "account_id"),
            @Index(name = "idx_life_holds_challenge", columnList = "challenge_id")
        })
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
// Checkstyle requires one @param per factory argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public class LifeHoldEntity {

    /** A life hold always reserves exactly one life (CHECK quantity = 1). */
    public static final int SINGLE_LIFE = 1;
    /** Length of identifiers stored as CHAR(36). */
    private static final int IDENTIFIER_LENGTH = 36;
    /** Name of the actor parameter in validation messages. */
    private static final String USER_PARAMETER = "user";

    /** Stable identifier of the hold, never reused. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID id;
    /** Account whose life is reserved. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID accountId;
    /** Student, kept for outbound events and the partition key. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "student_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String studentId;
    /** Course, kept for outbound events and the partition key. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "course_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String courseId;
    /** Challenge the life is reserved for. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "challenge_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String challengeId;
    /** Reserved lives; always one. */
    @Column(name = "quantity", nullable = false, updatable = false)
    private int quantity;
    /** Current lifecycle state. Native ENUM, matching the MySQL column of V6. */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private LifeHoldStatus status;
    /** Populated if and only if the hold is RELEASED. Native ENUM, as in V6. */
    @Enumerated(EnumType.STRING)
    @Column(name = "release_reason")
    private LifeHoldReleaseReason releaseReason;
    /** Creation instant (UTC). */
    @Column(name = "created_datetime", nullable = false, updatable = false)
    private LocalDateTime createdDatetime;
    /** Actor or technical process that created the hold. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "created_user", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String createdUser;
    /** Last update instant (UTC). */
    @Column(name = "last_updated_datetime", nullable = false)
    private LocalDateTime lastUpdatedDatetime;
    /** Actor or technical process of the last transition. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "last_updated_user", nullable = false, length = IDENTIFIER_LENGTH)
    private String lastUpdatedUser;
    /** Audit convention flag; never used to hide resolved holds. */
    @Column(name = "is_active", nullable = false)
    private boolean active;

    /**
     * Builds a new PENDING hold for one life.
     * @param holdId identifier of the new hold
     * @param account account whose life is reserved
     * @param student student identifier
     * @param course course identifier
     * @param challenge challenge identifier
     * @param user actor or technical process creating the hold
     * @return transient hold ready to be inserted
     */
    public static LifeHoldEntity open(UUID holdId, UUID account, String student, String course,
                                      String challenge, String user) {
        requireParameter(holdId, "holdId");
        requireParameter(account, "account");
        LifeHoldEntity hold = new LifeHoldEntity();
        hold.id = holdId;
        hold.accountId = account;
        hold.studentId = identifier(student, "student");
        hold.courseId = identifier(course, "course");
        hold.challengeId = identifier(challenge, "challenge");
        hold.quantity = SINGLE_LIFE;
        hold.status = LifeHoldStatus.PENDING;
        hold.createdUser = identifier(user, USER_PARAMETER);
        hold.lastUpdatedUser = hold.createdUser;
        hold.active = true;
        return hold;
    }

    /**
     * Releases the reserved life without cost.
     * @param reason why the hold is released
     * @param user actor or technical process performing the transition
     * @throws LifeHoldInvalidStateException when the hold is not PENDING
     */
    public void release(LifeHoldReleaseReason reason, String user) {
        requireParameter(reason, "reason");
        String actor = identifier(user, USER_PARAMETER);
        requirePending();
        status = LifeHoldStatus.RELEASED;
        releaseReason = reason;
        lastUpdatedUser = actor;
    }

    /**
     * Marks the reserved life as really lost. The release reason stays null.
     * @param user actor or technical process performing the transition
     * @throws LifeHoldInvalidStateException when the hold is not PENDING
     */
    public void commit(String user) {
        String actor = identifier(user, USER_PARAMETER);
        requirePending();
        status = LifeHoldStatus.COMMITTED;
        lastUpdatedUser = actor;
    }

    /**
     * Tells whether the hold still accepts transitions.
     * @return true while the hold is PENDING
     */
    public boolean isPending() {
        return status == LifeHoldStatus.PENDING;
    }

    /**
     * Tells whether the stale reservation job released the hold: RELEASED with
     * STALE_RESERVATION. That release is not a closure, so a closure of Motor can
     * still arrive after it (#588).
     * @return true if the hold was released as a stale reservation
     */
    public boolean isReleasedAsStale() {
        return status == LifeHoldStatus.RELEASED && releaseReason == LifeHoldReleaseReason.STALE_RESERVATION;
    }

    /** Initializes audit timestamps when persistence actually occurs. */
    @PrePersist
    void onCreate() {
        createdDatetime = LocalDateTime.now(ZoneOffset.UTC);
        lastUpdatedDatetime = createdDatetime;
    }

    /** Advances the update audit timestamp. */
    @PreUpdate
    void onUpdate() {
        lastUpdatedDatetime = LocalDateTime.now(ZoneOffset.UTC);
    }

    /** Rejects any transition that does not start from PENDING. */
    private void requirePending() {
        if (!isPending()) {
            throw new LifeHoldInvalidStateException(id, status);
        }
    }

    /**
     * Validates an identifier against the CHAR(36) storage.
     * @param value identifier value
     * @param name parameter name for the error message
     * @return the same non-blank value
     */
    private static String identifier(String value, String name) {
        if (value == null || value.isBlank() || value.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        return value;
    }

    /**
     * Rejects a null mandatory parameter.
     * @param value parameter value
     * @param name parameter name for the error message
     */
    private static void requireParameter(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
    }
}
