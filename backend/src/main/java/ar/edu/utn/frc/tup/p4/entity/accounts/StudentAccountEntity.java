package ar.edu.utn.frc.tup.p4.entity.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.audit.UpdateAttributed;
import ar.edu.utn.frc.tup.p4.repositories.audit.LastUpdatedUserListener;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Only persistent account model. Lifecycle methods change local state, never collaborator data.
 * Services must coordinate holds, ledgers and inventory before committing these changes.
 */
@Entity(name = "StudentAccountEntity")
@EntityListeners(LastUpdatedUserListener.class)
@Table(name = "student_accounts",
        uniqueConstraints = @UniqueConstraint(name = "uq_account_student_cohort", columnNames = {"student_id", "course_cohort_id"}),
        indexes = @Index(name = "ix_account_cohort_id", columnList = "course_cohort_id,id"))
@Check(name = "ck_account_values", constraints = "reserved_balance >= 0 and current_lives >= 0 "
        + "and reserved_lives >= 0 and total_lives_lost >= 0")
@Slf4j
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class StudentAccountEntity implements UpdateAttributed {

    /** Decimal currency scale. */
    private static final int MONEY_SCALE = 2;
    /** Maximum decimal precision supported by storage. */
    private static final int MONEY_PRECISION = 12;
    /** Identifier width established by the MySQL account schema. */
    private static final int IDENTIFIER_LENGTH = 36;
    /** Maximum length of a deletion reason name. */
    private static final int DELETION_REASON_LENGTH = 32;
    /** An organization identifier is a canonical UUID. */
    private static final Pattern ORGANIZATION_FORMAT = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** Stable internal primary key. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;
    /** Organization that owns the account, from the enrollment that opened it; never changes. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "organization_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String organizationId;
    /** External student identity. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "student_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String studentId;
    /** External academic cohort identity. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "course_cohort_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String courseCohortId;
    /** Current enrollment reference, globally unique in the MySQL schema. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "enrollment_id", nullable = false, length = IDENTIFIER_LENGTH)
    private String enrollmentId;
    /** Total coins; negative balances after reversals are valid. */
    @Column(name = "total_balance", nullable = false, precision = MONEY_PRECISION, scale = MONEY_SCALE)
    private BigDecimal totalBalance;
    /** Coins currently held by person 4. */
    @Column(name = "reserved_balance", nullable = false, precision = MONEY_PRECISION, scale = MONEY_SCALE)
    private BigDecimal reservedBalance;
    /** Current lives, without imposing the changing PAR-12 maximum on stored history. */
    @Column(name = "current_lives", nullable = false)
    private int currentLives;
    /** Lives currently held by person 6. */
    @Column(name = "reserved_lives", nullable = false)
    private int reservedLives;
    /** Historical lost lives. */
    @Column(name = "total_lives_lost", nullable = false)
    private int totalLivesLost;
    /** Current activity state. */
    @Column(name = "is_active", nullable = false)
    private boolean active;
    /** Logical deletion reason, if inactive. */
    @Enumerated(EnumType.STRING)
    @Column(name = "deletion_reason", length = DELETION_REASON_LENGTH)
    private AccountDeletionReason deletionReason;
    /** Logical deletion timestamp. */
    @Column(name = "deleted_datetime")
    private Instant deletedDatetime;
    /** Creation audit timestamp. */
    @Column(name = "created_datetime", nullable = false, updatable = false)
    private Instant createdDatetime;
    /** Last persistence update timestamp. */
    @Column(name = "last_updated_datetime", nullable = false)
    private Instant lastUpdatedDatetime;
    /** External creator/process identity; never a fabricated privileged identity. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "created_user", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String createdUser;
    /** Last known actor, initialized from the creator as required by the MySQL schema. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "last_updated_user", nullable = false, length = IDENTIFIER_LENGTH)
    private String lastUpdatedUser;

    /**
     * Constructs transient initial state; this does not execute or confirm enrollment.
     * @param organizationId organization that owns the account, a canonical UUID
     * @param key student/cohort identity
     * @param enrollment external enrollment reference
     * @param creator authenticated actor/process reference
     * @return new transient entity with zero counters
     */
    public static StudentAccountEntity create(String organizationId, AccountKey key, String enrollment,
                                              String creator) {
        Objects.requireNonNull(key, "key");
        if (organizationId == null || !ORGANIZATION_FORMAT.matcher(organizationId).matches()) {
            throw new IllegalArgumentException("Organization identifier is not a UUID");
        }
        StudentAccountEntity account = new StudentAccountEntity();
        account.id = UUID.randomUUID();
        account.organizationId = organizationId.toLowerCase(Locale.ROOT);
        account.studentId = identifier(key.studentId());
        account.courseCohortId = identifier(key.courseCohortId());
        account.enrollmentId = identifier(enrollment);
        account.createdUser = identifier(creator);
        account.lastUpdatedUser = account.createdUser;
        account.totalBalance = BigDecimal.ZERO.setScale(MONEY_SCALE);
        account.reservedBalance = BigDecimal.ZERO.setScale(MONEY_SCALE);
        account.active = true;
        return account;
    }

    /**
     * Updates exact total coins, permitting negative values.
     * @param amount resulting balance
     */
    public void setTotalBalance(BigDecimal amount) {
        totalBalance = money(amount);
    }

    /**
     * Updates reserved coins without comparing them to a possibly negative total.
     * @param amount resulting nonnegative reserved coins
     */
    public void setReservedBalance(BigDecimal amount) {
        BigDecimal exact = money(amount);
        if (exact.signum() < 0 || (!active && exact.signum() != 0)) {
            throw new IllegalArgumentException("Invalid reserved balance");
        }
        reservedBalance = exact;
    }

    /**
     * Updates lives without enforcing the current global maximum on historical state.
     * @param count resulting nonnegative lives
     */
    public void setCurrentLives(int count) {
        currentLives = nonnegative(count);
    }

    /**
     * Updates reserved lives.
     * @param count resulting nonnegative reservations
     */
    public void setReservedLives(int count) {
        if (!active && count != 0) {
            throw new IllegalArgumentException("Inactive accounts cannot retain reservations");
        }
        reservedLives = nonnegative(count);
    }

    /**
     * Updates loss history, allowing another module to apply a valid reversal.
     * @param count resulting nonnegative losses
     */
    public void setTotalLivesLost(int count) {
        totalLivesLost = nonnegative(count);
    }

    /**
     * Moves totalBalance by a signed amount, the only coin change outside a hold. The result may
     * be negative (a reversal), but while coins are reserved a debit never leaves it below
     * reservedBalance: that is a broken invariant, logged as critical and stopped, never adjusted.
     * Callers reject the business case first (wouldUncoverReservedBalance). A credit always
     * passes, also on an account already below its reservations: adding coins never makes that
     * worse (the same rule as the adjustment and the reversal).
     * @param delta signed amount, positive for a credit
     * @return resulting totalBalance
     */
    public BigDecimal moveBalance(BigDecimal delta) {
        BigDecimal exact = money(delta);
        BigDecimal resulting = money(totalBalance.add(exact));
        if (exact.signum() < 0) {
            requireReservedCovered(resulting, reservedBalance);
        }
        totalBalance = resulting;
        return resulting;
    }

    /**
     * Whether a resulting balance would leave the reserved coins uncovered: the rule that blocks a
     * reversal or an adjustment with PENDING holds. Without reserved coins it is always false.
     * @param resultingBalance totalBalance the operation would leave
     * @return true if coins are reserved and the balance would not cover them
     */
    public boolean wouldUncoverReservedBalance(BigDecimal resultingBalance) {
        Objects.requireNonNull(resultingBalance, "resultingBalance");
        return reservedBalance.signum() > 0 && resultingBalance.compareTo(reservedBalance) < 0;
    }

    /**
     * Moves coins from available to reserved when a hold is created or increased.
     * @param amount positive amount, already checked against the available balance
     */
    public void reserveBalance(BigDecimal amount) {
        BigDecimal exact = positive(amount);
        if (!active) {
            throw new IllegalStateException("Inactive accounts cannot retain reservations");
        }
        BigDecimal resulting = money(reservedBalance.add(exact));
        requireReservedCovered(totalBalance, resulting);
        reservedBalance = resulting;
    }

    /**
     * Returns the coins of a hold that stops being PENDING without a charge.
     * @param amount positive amount of the hold
     */
    public void releaseReservedBalance(BigDecimal amount) {
        reservedBalance = reservedWithout(positive(amount));
    }

    /**
     * Charges the coins of a confirmed hold: reserved and total go down together, in one change.
     * @param amount positive amount of the hold
     * @return resulting totalBalance, the balance the debit entry records
     */
    public BigDecimal chargeReservedBalance(BigDecimal amount) {
        BigDecimal exact = positive(amount);
        BigDecimal reserved = reservedWithout(exact);
        BigDecimal resulting = money(totalBalance.subtract(exact));
        requireReservedCovered(resulting, reserved);
        reservedBalance = reserved;
        totalBalance = resulting;
        return resulting;
    }

    /**
     * Credits lives truncated at the maximum: an account at or above it gets none, and one above
     * it keeps its stocked lives.
     * @param requested nonnegative lives asked for
     * @param maxLives current PAR-12 maximum of the cohort
     * @return lives actually credited, the quantity the ledger entry records; may be 0
     */
    public int creditLives(int requested, int maxLives) {
        int applied = Math.min(nonnegative(requested), Math.max(0, maxLives - currentLives));
        currentLives += applied;
        return applied;
    }

    /**
     * Takes lives that are not reserved. Callers reject the business case first
     * (wouldUncoverReservedLives); reaching it here is a broken invariant.
     * @param quantity nonnegative lives to take
     */
    public void debitLives(int quantity) {
        if (wouldUncoverReservedLives(quantity)) {
            log.error("CRITICAL: taking {} lives from account {} leaves {} below its {} reserved lives",
                    quantity, id, currentLives - quantity, reservedLives);
            throw new IllegalStateException("currentLives would not cover the reserved lives");
        }
        currentLives -= quantity;
    }

    /**
     * Whether taking lives would leave the reserved ones uncovered, or currentLives negative.
     * @param quantity nonnegative lives to take
     * @return true if the debit is not possible
     */
    public boolean wouldUncoverReservedLives(int quantity) {
        return currentLives - nonnegative(quantity) < reservedLives;
    }

    /** Reserves one available life for a challenge attempt. */
    public void reserveLife() {
        if (!active) {
            throw new IllegalStateException("Inactive accounts cannot retain reservations");
        }
        if (currentLives <= reservedLives) {
            log.error("CRITICAL: account {} has no available life to reserve ({} lives, {} reserved)",
                    id, currentLives, reservedLives);
            throw new IllegalStateException("No available life to reserve");
        }
        reservedLives++;
    }

    /** Returns the life of a hold that stops being PENDING without losing it. */
    public void releaseReservedLife() {
        reservedLives = reservedLivesWithoutOne();
    }

    /** Takes the reserved life of a failed attempt: one life and one reservation less, one loss more. */
    public void chargeReservedLife() {
        int reserved = reservedLivesWithoutOne();
        if (currentLives - 1 < reserved) {
            log.error("CRITICAL: currentLives {} of account {} does not cover the charged life and the {} lives"
                    + " still reserved", currentLives, id, reserved);
            throw new IllegalStateException("currentLives does not cover the reserved lives");
        }
        reservedLives = reserved;
        currentLives--;
        totalLivesLost++;
    }

    /** Counts a lost life whose entry was written by a rectification, not by a hold. */
    public void countLifeLost() {
        totalLivesLost++;
    }

    /**
     * Gives back one counted loss: only the reversal of a lost life and its rectification to
     * approved do it. A loss that was never counted is a broken invariant.
     */
    public void restoreLifeLost() {
        if (totalLivesLost == 0) {
            log.error("CRITICAL: account {} gives back a lost life it never counted", id);
            throw new IllegalStateException("totalLivesLost cannot go below zero");
        }
        totalLivesLost--;
    }

    /**
     * Marks local logical deletion only after collaborator releases have completed.
     * Preserves coins, current lives, losses and the primary key.
     * @param reason deletion reason
     * @param deletedAt actual deletion time
     */
    public void deactivate(AccountDeletionReason reason, Instant deletedAt) {
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(deletedAt, "deletedAt");
        if (reservedBalance.signum() != 0 || reservedLives != 0) {
            throw new IllegalStateException("Reservations must be released before deactivation");
        }
        if (deletionReason == AccountDeletionReason.COURSE_ARCHIVED) {
            return;
        }
        if (!active && deletionReason == reason) {
            return;
        }
        active = false;
        deletionReason = reason;
        deletedDatetime = deletedAt;
    }

    /**
     * Restores local state after a separately validated re-enrollment; does not coordinate inventory.
     * @param enrollment new legitimate enrollment reference
     */
    @SuppressWarnings("PMD.NullAssignment")
    public void reactivate(String enrollment) {
        if (deletionReason != AccountDeletionReason.STUDENT_UNENROLLED) {
            throw new IllegalStateException("Only an unenrolled account can be reactivated");
        }
        enrollmentId = identifier(enrollment);
        active = true;
        deletionReason = null;
        deletedDatetime = null;
    }

    /**
     * {@inheritDoc}
     * Only the flush listener calls it: the creator stays in created_user.
     */
    @Override
    public void markUpdatedBy(String userId) {
        lastUpdatedUser = identifier(userId);
    }

    /** Initializes audit fields when persistence actually occurs. */
    @PrePersist
    void onCreate() {
        createdDatetime = Instant.now();
        lastUpdatedDatetime = createdDatetime;
    }

    /** Advances update audit metadata without altering creation history. */
    @PreUpdate
    void onUpdate() {
        lastUpdatedDatetime = Instant.now();
    }

    private static String identifier(String value) {
        if (value == null || value.isBlank() || value.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid external identifier");
        }
        return value;
    }

    private void requireReservedCovered(BigDecimal total, BigDecimal reserved) {
        if (reserved.signum() > 0 && reserved.compareTo(total) > 0) {
            log.error("CRITICAL: reservedBalance {} of account {} would exceed its totalBalance {}",
                    reserved, id, total);
            throw new IllegalStateException("reservedBalance exceeds totalBalance");
        }
    }

    private BigDecimal reservedWithout(BigDecimal amount) {
        BigDecimal resulting = reservedBalance.subtract(amount);
        if (resulting.signum() < 0) {
            log.error("CRITICAL: reservedBalance {} of account {} does not cover a reservation of {}",
                    reservedBalance, id, amount);
            throw new IllegalStateException("reservedBalance does not cover the reservation");
        }
        return resulting;
    }

    private int reservedLivesWithoutOne() {
        if (reservedLives == 0) {
            log.error("CRITICAL: account {} has no reserved life to release or charge", id);
            throw new IllegalStateException("reservedLives does not cover the reservation");
        }
        return reservedLives - 1;
    }

    private static BigDecimal positive(BigDecimal value) {
        BigDecimal exact = money(value);
        if (exact.signum() <= 0) {
            throw new IllegalArgumentException("Amount must be positive");
        }
        return exact;
    }

    private static int nonnegative(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("Account counters must be nonnegative");
        }
        return value;
    }

    private static BigDecimal money(BigDecimal value) {
        Objects.requireNonNull(value, "amount");
        BigDecimal exact = value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        if (exact.precision() > MONEY_PRECISION) {
            throw new IllegalArgumentException("Amount exceeds account precision");
        }
        return exact;
    }
}
