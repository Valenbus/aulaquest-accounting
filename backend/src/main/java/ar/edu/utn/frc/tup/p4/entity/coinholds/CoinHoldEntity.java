package ar.edu.utn.frc.tup.p4.entity.coinholds;

import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldExpirationException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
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
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;

/**
 * Persistent coin hold, representing one coin_holds row.
 * An order owns a single hold forever: the row transitions in place from PENDING
 * to COMMITTED or RELEASED and is never deleted. Account balances, ledger and
 * outbox are coordinated by the service, never by this entity.
 */
@Entity(name = "CoinHoldEntity")
@Table(name = "coin_holds",
        uniqueConstraints = @UniqueConstraint(name = "uq_coin_holds_account_order",
                columnNames = {"account_id", "order_id"}),
        indexes = {
            @Index(name = "idx_coin_holds_account", columnList = "account_id"),
            @Index(name = "idx_coin_holds_order", columnList = "order_id"),
            @Index(name = "idx_coin_holds_status_expires", columnList = "status, expires_at")
        })
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CoinHoldEntity {

    /** Decimal currency scale of the held amount. */
    private static final int MONEY_SCALE = 2;
    /** Maximum decimal precision supported by storage. */
    private static final int MONEY_PRECISION = 12;
    /** Length of identifiers stored as CHAR(36). */
    private static final int IDENTIFIER_LENGTH = 36;

    /** Stable internal identifier of the hold, never regenerated. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID id;
    /** Account whose coins are held; plain column, no JPA relationship. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID accountId;
    /** Opaque external student identifier, kept for outgoing events. */
    @Column(name = "student_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String studentId;
    /** Opaque external course identifier, kept for outgoing events. */
    @Column(name = "course_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String courseId;
    /** Market order backed by this hold, resolved by Market. */
    @Column(name = "order_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String orderId;
    /** Kind of order; fixes the debit movement and whether the hold can grow. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "order_type", nullable = false, updatable = false)
    private HoldOrderType orderType;
    /** Amount currently held; only grows, through an auction bid increase. */
    @Column(name = "amount", nullable = false, precision = MONEY_PRECISION, scale = MONEY_SCALE)
    private BigDecimal amount;
    /** Lifecycle state; only PENDING accepts transitions. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false)
    private HoldStatus status;
    /** Instant after which the expiration job releases a PENDING hold. */
    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;
    /** Release reason, populated if and only if the hold is RELEASED. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "release_reason")
    private HoldReleaseReason releaseReason;
    /** Market offer sold with the hold, opaque; null when not sent (#434). */
    @Column(name = "offer_id", updatable = false, length = HoldPurchaseReference.MAX_OFFER_ID_LENGTH)
    private String offerId;
    /** Units sold with the hold (AI credits), opaque; null when not sent. */
    @Column(name = "credits_quantity", updatable = false)
    private Integer creditsQuantity;
    /**
     * Optimistic control on top of the pessimistic lock: a write over a stale copy
     * fails instead of overwriting. Not named version: the audit mirror has its own.
     */
    @Version
    @Column(name = "entity_version", nullable = false)
    private long entityVersion;
    /** Instant when the hold was persisted. */
    @Column(name = "created_datetime", nullable = false, updatable = false)
    private Instant createdDatetime;
    /** Actor or technical process that created the hold. */
    @Column(name = "created_user", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String createdUser;
    /** Last persistence update instant. */
    @Column(name = "last_updated_datetime", nullable = false)
    private Instant lastUpdatedDatetime;
    /** Actor or technical process of the last transition. */
    @Column(name = "last_updated_user", nullable = false, length = IDENTIFIER_LENGTH)
    private String lastUpdatedUser;
    /** Always true: resolved holds stay visible, logical deletion is not used. */
    @Column(name = "is_active", nullable = false)
    private boolean active;

    /**
     * Builds a validated, transient PENDING hold with a new identifier.
     * @param owner account that owns the hold
     * @param order Market order; its amount must be greater than zero
     * @param expiration instant after which the hold expires
     * @param user creator actor or technical process for audit fields
     * @return new transient hold ready to be inserted by the caller
     */
    public static CoinHoldEntity create(HoldOwner owner, HoldOrder order,
                                        Instant expiration, String user) {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(order, "order");
        Objects.requireNonNull(expiration, "expiration");
        CoinHoldEntity hold = new CoinHoldEntity();
        hold.id = UUID.randomUUID();
        hold.accountId = owner.accountId();
        hold.studentId = identifier(owner.studentId());
        hold.courseId = identifier(owner.courseId());
        hold.orderId = identifier(order.orderId());
        hold.orderType = order.orderType();
        hold.amount = positiveAmount(order.amount());
        hold.status = HoldStatus.PENDING;
        hold.expiresAt = expiration;
        hold.offerId = order.reference().offerId();
        hold.creditsQuantity = order.reference().creditsQuantity();
        hold.createdUser = identifier(user);
        hold.lastUpdatedUser = hold.createdUser;
        hold.active = true;
        return hold;
    }

    /**
     * Sets the new total of an auction bid; never adds to it,
     * so a retried command cannot duplicate coins.
     * @param newTotal new total, strictly greater than the current one
     * @param user actor or technical process of this transition
     * @throws InvalidHoldStateException when the hold is not PENDING
     * @throws InvalidAmountException when the total does not grow
     */
    public void increaseTo(BigDecimal newTotal, String user) {
        requirePending();
        if (!orderType.allowsIncrease()) {
            throw new IllegalStateException("Only auction bids and collective goal contributions can be increased");
        }
        BigDecimal exact = positiveAmount(newTotal);
        if (exact.compareTo(amount) <= 0) {
            throw new InvalidAmountException(newTotal);
        }
        amount = exact;
        lastUpdatedUser = identifier(user);
    }

    /**
     * Marks the hold as definitively debited; the caller writes the ledger entry.
     * @param user actor or technical process of this transition
     * @throws InvalidHoldStateException when the hold is not PENDING
     */
    public void commit(String user) {
        requirePending();
        status = HoldStatus.COMMITTED;
        lastUpdatedUser = identifier(user);
    }

    /**
     * Returns the hold to the available balance without any ledger entry.
     * @param reason why the hold is released
     * @param user actor or technical process of this transition
     * @throws InvalidHoldStateException when the hold is not PENDING
     */
    public void release(HoldReleaseReason reason, String user) {
        Objects.requireNonNull(reason, "reason");
        requirePending();
        status = HoldStatus.RELEASED;
        releaseReason = reason;
        lastUpdatedUser = identifier(user);
    }

    /**
     * Moves the expiration later, never earlier: a PENDING hold that follows a
     * longer auction or collective goal. No balance or ledger change.
     * @param newExpiresAt new expiration, not before the current one
     * @param user actor or technical process of this transition
     * @throws InvalidHoldStateException when the hold is not PENDING
     * @throws InvalidHoldExpirationException when it would shorten the hold
     */
    public void extendExpiration(Instant newExpiresAt, String user) {
        Objects.requireNonNull(newExpiresAt, "newExpiresAt");
        requirePending();
        if (newExpiresAt.isBefore(expiresAt)) {
            throw new InvalidHoldExpirationException(newExpiresAt, "An expiration extension cannot shorten a hold");
        }
        expiresAt = newExpiresAt;
        lastUpdatedUser = identifier(user);
    }

    /**
     * Tells whether the hold is PENDING and its expiration already passed,
     * with the same strict cut as CoinHoldRepository.findExpiredPendingIds.
     * @param now reference instant
     * @return true when the hold can be expired at that instant
     */
    public boolean isExpiredAt(Instant now) {
        Objects.requireNonNull(now, "now");
        return status == HoldStatus.PENDING && expiresAt.isBefore(now);
    }

    /**
     * Initializes audit timestamps when persistence actually occurs. Truncated
     * to the microsecond the DATETIME(6) column keeps, as HOLD_CREATED publishes it.
     */
    @PrePersist
    void onCreate() {
        createdDatetime = Instant.now().truncatedTo(ChronoUnit.MICROS);
        lastUpdatedDatetime = createdDatetime;
    }

    /** Advances the update audit timestamp without altering creation history. */
    @PreUpdate
    void onUpdate() {
        lastUpdatedDatetime = Instant.now().truncatedTo(ChronoUnit.MICROS);
    }

    /** Rejects any transition that does not start from PENDING. */
    private void requirePending() {
        if (status != HoldStatus.PENDING) {
            throw new InvalidHoldStateException(id, status);
        }
    }

    /**
     * Normalizes a held amount to the exact currency scale.
     * @param value raw amount
     * @return amount greater than zero with exactly two decimal places
     * @throws InvalidAmountException when missing, not positive,
     *         finer than cents or out of range
     */
    private static BigDecimal positiveAmount(BigDecimal value) {
        if (value == null || value.signum() <= 0
                || value.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new InvalidAmountException(value);
        }
        BigDecimal exact = value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        if (exact.precision() > MONEY_PRECISION) {
            throw new InvalidAmountException(value);
        }
        return exact;
    }

    /**
     * Validates an identifier value against the storage length.
     * @param value identifier value
     * @return the same non-blank value
     */
    private static String identifier(String value) {
        if (value == null || value.isBlank() || value.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid identifier");
        }
        return value;
    }
}
