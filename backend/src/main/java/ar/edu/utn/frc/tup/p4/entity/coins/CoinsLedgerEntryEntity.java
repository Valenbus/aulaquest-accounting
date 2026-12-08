package ar.edu.utn.frc.tup.p4.entity.coins;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidReversalReasonException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Persistent coins ledger entry, representing coins_ledgers row.
 * Append-only by design: the module never exposes update or delete, and
 * the {@code @Immutable} annotation keeps Hibernate from ever emitting an UPDATE.
 */
@Entity(name = "CoinsLedgerEntryEntity")
@Immutable
@Table(name = "coins_ledgers",
        uniqueConstraints = @UniqueConstraint(name = "uq_coins_ledgers_reversion_of",
                columnNames = "reversion_of_id"),
        indexes = {@Index(name = "idx_coins_ledgers_account_created",
                columnList = "account_id, created_datetime, id"),
                @Index(name = "idx_coins_ledgers_movement_created",
                        columnList = "movement_type, created_datetime, id")})
@Check(name = "chk_coins_ledgers_performed_by_actor", constraints = "((movement_type = 'COINS_REVERSAL' "
        + "or movement_type = 'MANUAL_GRANT_CREDIT' or movement_type = 'MANUAL_GRANT_DEBIT') "
        + "and performed_by_actor_id is not null and performed_by_actor_role is not null) "
        + "or (movement_type <> 'COINS_REVERSAL' and movement_type <> 'MANUAL_GRANT_CREDIT' "
        + "and movement_type <> 'MANUAL_GRANT_DEBIT' and performed_by_actor_id is null "
        + "and performed_by_actor_role is null)")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: record() has 11 @param tags
public class CoinsLedgerEntryEntity {

    /** Maximum length of the audit description; the column is VARCHAR(100). */
    public static final int DESCRIPTION_MAX_LENGTH = 100;
    /** Decimal currency scale for amounts and resulting balances. */
    private static final int MONEY_SCALE = 2;
    /** Maximum decimal precision supported by storage. */
    private static final int MONEY_PRECISION = 12;
    /** Length of opaque identifiers stored as CHAR(36). */
    private static final int IDENTIFIER_LENGTH = 36;
    /** Storage length of the movement type column. */
    private static final int MOVEMENT_TYPE_LENGTH = 32;
    /** Storage length of the reversing actor role column. */
    private static final int ROLE_LENGTH = 16;
    /** First revision of a rectification. */
    private static final int FIRST_RESULT_REVISION = 1;

    /** Stable internal identifier of the entry, never mutated. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID id;
    /** Account that owns the movement, never mutated. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID accountId;
    /** Signed amount; positive credit, negative debit, reversal flips the sign. */
    @Column(name = "amount", nullable = false, updatable = false, precision = MONEY_PRECISION, scale = MONEY_SCALE)
    private BigDecimal amount;
    /** Total balance right after this entry; negative after valid reversals. */
    @Column(name = "balance_after", nullable = false, updatable = false, precision = MONEY_PRECISION, scale = MONEY_SCALE)
    private BigDecimal balanceAfter;
    /** Movement type that fixes the sign and the emitted event. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "movement_type", nullable = false, updatable = false, length = MOVEMENT_TYPE_LENGTH)
    private CoinMovementType movementType;
    /** Business reference (challengeId, orderId); reversals preserve the original. */
    @Column(name = "source_reference_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String sourceReferenceId;
    /** Original entry when this is a reversal, null otherwise. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "reversion_of_id", updatable = false, length = IDENTIFIER_LENGTH)
    private UUID reversionOfId;
    /** Reversing administrator, populated if and only if this is a reversal. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "performed_by_actor_id", updatable = false, length = IDENTIFIER_LENGTH)
    private UUID performedByActorId;
    /** Role of the reversing actor, populated if and only if this is a reversal. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "performed_by_actor_role", updatable = false, length = ROLE_LENGTH)
    private ActorRole performedByActorRole;
    /** Optional note for ordinary movements, mandatory reason for reversals. */
    @Column(name = "description", length = DESCRIPTION_MAX_LENGTH)
    private String description;
    /**
     * Revision of the rectification an adjustment belongs to (tpi-accounting#456): it tells the
     * rectifications of one attempt apart. Null on every other movement, and on the adjustments
     * written before the column existed.
     */
    @Column(name = "result_revision", updatable = false)
    private Integer resultRevision;
    /** Instant when the entry was persisted; immutable by design. */
    @Column(name = "created_datetime", nullable = false, updatable = false)
    private Instant createdDatetime;
    /** Actor or technical process that created the entry. */
    @Column(name = "created_user", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String createdUser;
    /** Last persistence update instant; only fed on creation. */
    @Column(name = "last_updated_datetime", nullable = false)
    private Instant lastUpdatedDatetime;
    /** Same actor as the creator; kept by the audit convention of the schema. */
    @Column(name = "last_updated_user", nullable = false, length = IDENTIFIER_LENGTH)
    private String lastUpdatedUser;
    /** Always true: logical deletion is never used to hide ledger history. */
    @Column(name = "is_active", nullable = false)
    private boolean active;

    /**
     * Builds a validated, transient ledger entry. The entry is immutable once created.
     * @param entryId entry identifier, generated and kept forever
     * @param account owner account identifier
     * @param signedAmount signed amount; sign must match the movement type
     * @param resultingBalance balance after this entry; may be negative
     * @param movement movement type that fixes the sign
     * @param reference business reference (challengeId or orderId)
     * @param reversalOf original entry identifier for a reversal, null otherwise
     * @param actor reversing administrator identifier, required for a reversal only
     * @param role reversing actor role, required for a reversal only
     * @param note audit description; mandatory for a reversal, optional otherwise
     * @param user creator technical process or actor for audit fields
     * @return immutable transient entry ready to be persisted by the caller
     */
    public static CoinsLedgerEntryEntity record(UUID entryId, UUID account, BigDecimal signedAmount,
                                                BigDecimal resultingBalance, CoinMovementType movement,
                                                String reference, UUID reversalOf, UUID actor, ActorRole role,
                                                String note, String user) {
        return record(entryId, account, signedAmount, resultingBalance, movement, reference, reversalOf, actor, role,
                note, user, null);
    }

    /**
     * Same as {@link #record(UUID, UUID, BigDecimal, BigDecimal, CoinMovementType, String, UUID, UUID,
     * ActorRole, String, String)}, with the revision of the rectification an adjustment belongs to.
     * @param entryId entry identifier, generated and kept forever
     * @param account owner account identifier
     * @param signedAmount signed amount; sign must match the movement type
     * @param resultingBalance balance after this entry; may be negative
     * @param movement movement type that fixes the sign
     * @param reference business reference (challengeId or orderId)
     * @param reversalOf original entry identifier for a reversal, null otherwise
     * @param actor reversing administrator identifier, required for a reversal only
     * @param role reversing actor role, required for a reversal only
     * @param note audit description; mandatory for a reversal, optional otherwise
     * @param user creator technical process or actor for audit fields
     * @param revision revision of the rectification, positive, only on an adjustment; null otherwise
     * @return immutable transient entry ready to be persisted by the caller
     */
    public static CoinsLedgerEntryEntity record(UUID entryId, UUID account, BigDecimal signedAmount,
                                                BigDecimal resultingBalance, CoinMovementType movement,
                                                String reference, UUID reversalOf, UUID actor, ActorRole role,
                                                String note, String user, Integer revision) {
        requireParameter(entryId, "entryId");
        requireParameter(account, "account");
        requireParameter(movement, "movement");
        requireParameter(user, "user");
        String businessReference = identifier(reference);
        BigDecimal exactAmount = normalizeAmount(signedAmount);
        BigDecimal exactBalance = balance(resultingBalance);
        validateSign(exactAmount, movement);
        if (movement == CoinMovementType.COINS_REVERSAL) {
            requireParameter(reversalOf, "reversalOf");
            requireParameter(actor, "actor");
            requireParameter(role, "role");
            if (isBlank(note)) {
                throw new InvalidReversalReasonException("A reversal requires an audit reason");
            }
        } else if (movement.isManualGrant()) {
            requireManualGrantFields(reversalOf, actor, role, note);
        } else if (reversalOf != null || actor != null || role != null) {
            throw new IllegalArgumentException("Ordinary movements cannot carry reversal fields");
        }
        if (note != null && note.length() > DESCRIPTION_MAX_LENGTH) {
            throw new IllegalArgumentException("Description exceeds storage length");
        }
        requireRevisionOnlyOnAdjustment(movement, revision);
        CoinsLedgerEntryEntity entry = new CoinsLedgerEntryEntity();
        entry.id = entryId;
        entry.accountId = account;
        entry.amount = exactAmount;
        entry.balanceAfter = exactBalance;
        entry.movementType = movement;
        entry.sourceReferenceId = businessReference;
        entry.performedByActorId = actor;
        entry.performedByActorRole = role;
        entry.description = note;
        entry.resultRevision = revision;
        entry.createdUser = identifier(user);
        entry.lastUpdatedUser = identifier(user);
        if (reversalOf != null) {
            entry.reversionOfId = reversalOf;
        }
        entry.active = true;
        return entry;
    }

    // Only a rectification knows its revision. An adjustment without one is allowed, as the
    // adjustments written before the column existed, but the writer always sends it.
    private static void requireRevisionOnlyOnAdjustment(CoinMovementType movement, Integer revision) {
        if (revision == null) {
            return;
        }
        if (movement.transactionPhase() != TransactionPhase.FIX) {
            throw new IllegalArgumentException("Only an adjustment carries a result revision");
        }
        if (revision < FIRST_RESULT_REVISION) {
            throw new IllegalArgumentException("A result revision starts at 1");
        }
    }

    /** Initializes audit timestamps when persistence actually occurs. */
    @PrePersist
    void onCreate() {
        createdDatetime = Instant.now();
        lastUpdatedDatetime = createdDatetime;
    }

    /**
     * A manual grant is a decision of a person: it names who took it and why, and it is
     * never a correction of another entry.
     * @param reversalOf must be null
     * @param actor person who decided it
     * @param role role of that person
     * @param note reason of the decision
     */
    private static void requireManualGrantFields(UUID reversalOf, UUID actor, ActorRole role, String note) {
        requireParameter(actor, "actor");
        requireParameter(role, "role");
        if (reversalOf != null) {
            throw new IllegalArgumentException("A manual grant cannot reverse another entry");
        }
        if (isBlank(note)) {
            throw new IllegalArgumentException("A manual grant requires a reason");
        }
    }

    /**
     * Normalizes an amount to the exact currency scale without losing value.
     * @param value raw amount
     * @return amount with exactly two decimal places
     */
    private static BigDecimal normalizeAmount(BigDecimal value) {
        Objects.requireNonNull(value, "amount");
        BigDecimal exact;
        try {
            exact = value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException error) {
            throw new InvalidLedgerAmountException("Amount would lose value at scale 2", error);
        }
        if (exact.precision() > MONEY_PRECISION) {
            throw new InvalidLedgerAmountException("Amount exceeds the supported DECIMAL(12,2) range");
        }
        return exact;
    }

    /**
     * Normalizes a resulting balance, allowing any sign and zero.
     * @param value raw resulting balance
     * @return resulting balance with exactly two decimal places
     */
    private static BigDecimal balance(BigDecimal value) {
        Objects.requireNonNull(value, "balanceAfter");
        BigDecimal exact;
        try {
            exact = value.setScale(MONEY_SCALE, RoundingMode.UNNECESSARY);
        } catch (ArithmeticException error) {
            throw new InvalidLedgerAmountException("Balance would lose value at scale 2", error);
        }
        if (exact.precision() > MONEY_PRECISION) {
            throw new InvalidLedgerAmountException("Balance exceeds the supported DECIMAL(12,2) range");
        }
        return exact;
    }

    /**
     * Enforces the fixed sign of each movement type.
     * @param exactAmount normalized amount
     * @param movement movement type to check
     */
    private static void validateSign(BigDecimal exactAmount, CoinMovementType movement) {
        // The two CASINO_* types below are legacy (casino feature removed); kept to read historical rows.
        int sign = exactAmount.signum();
        if (sign == 0) {
            throw new InvalidLedgerAmountException("Amount cannot be zero");
        }
        boolean positiveOnly = movement == CoinMovementType.CHALLENGE_CREDIT
                || movement == CoinMovementType.CHALLENGE_BONUS_CREDIT
                || movement == CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT
                || movement == CoinMovementType.CHEST_REWARD_CREDIT
                || movement == CoinMovementType.CHEST_COIN_PRIZE_CREDIT
                || movement == CoinMovementType.CASINO_PAYOUT_CREDIT
                || movement == CoinMovementType.MANUAL_GRANT_CREDIT;
        boolean negativeOnly = movement == CoinMovementType.DIRECT_PURCHASE_DEBIT
                || movement == CoinMovementType.AUCTION_WIN_DEBIT
                || movement == CoinMovementType.AUCTION_LOSING_BID_DEBIT
                || movement == CoinMovementType.COLLECTIVE_PURCHASE_DEBIT
                || movement == CoinMovementType.COLLECTIVE_FORFEIT_DEBIT
                || movement == CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT
                || movement == CoinMovementType.MANUAL_GRANT_DEBIT
                || movement == CoinMovementType.CASINO_BUY_IN_DEBIT;
        boolean allowed = positiveOnly && sign > 0 || negativeOnly && sign < 0
                || movement == CoinMovementType.COINS_REVERSAL;
        if (!allowed) {
            throw new InvalidLedgerAmountException("Sign does not match the expected movement sign");
        }
    }

    /**
     * Validates an identifier value against the storage length.
     * @param value identifier value
     * @return the same non-blank value
     */
    private static String identifier(String value) {
        if (isBlank(value) || value.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid identifier");
        }
        return value;
    }

    /**
     * Rejects a null mandatory parameter of the public factory.
     * @param value parameter value
     * @param name parameter name for the error message
     */
    private static void requireParameter(Object value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
