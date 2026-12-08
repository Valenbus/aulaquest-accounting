package ar.edu.utn.frc.tup.p4.entity.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.audit.UpdateAttributed;
import ar.edu.utn.frc.tup.p4.repositories.audit.LastUpdatedUserListener;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Check;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Single inventory item instance, one row per purchased physical unit.
 * The state machine (AVAILABLE, EQUIPPED, RESERVED, CONSUMED, REVOKED) is enforced here.
 * Services coordinate account locks, idempotency and outbox around transitions.
 */
@Entity(name = "InventoryItemEntity")
@EntityListeners(LastUpdatedUserListener.class)
@Table(name = "inventory_items",
        indexes = @Index(name = "idx_inventory_items_account", columnList = "account_id"))
@Check(name = "chk_inventory_items_charges_or_duration",
        constraints = "(max_charges is not null and remaining_uses is not null "
                + "and duration_minutes is null and expires_datetime is null) "
                + "or (max_charges is null and remaining_uses is null "
                + "and duration_minutes is not null and duration_minutes > 0)")
@Check(name = "chk_inventory_items_max_charges_positive", constraints = "max_charges > 0")
@Check(name = "chk_inventory_items_remaining_uses_range",
        constraints = "remaining_uses >= 0 and remaining_uses <= max_charges")
@Check(name = "chk_inventory_items_reserved",
        constraints = "(status = 'RESERVED' and reserved_challenge_id is not null) "
                + "or (status <> 'RESERVED' and reserved_challenge_id is null)")
@Check(name = "chk_inventory_items_consumed",
        constraints = "(status = 'CONSUMED' and ((remaining_uses is not null and remaining_uses = 0 "
                + "and consumed_challenge_id is not null) or (remaining_uses is null "
                + "and duration_minutes is not null))) "
                + "or (status <> 'CONSUMED' and consumed_challenge_id is null)")
@Check(name = "chk_inventory_items_equipped_row",
        constraints = "(status = 'EQUIPPED' and equipped_row is not null) or status = 'RESERVED' "
                + "or (status <> 'EQUIPPED' and status <> 'RESERVED' and equipped_row is null)")
@Check(name = "chk_inventory_items_all_challenges_row",
        constraints = "equipped_row <> 'ALL_CHALLENGES' or applicable_challenge_scope = 'ALL'")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
// NullAssignment: each transition clears the fields that only belong to the state it leaves
// (reservedChallengeId, consumed*, equippedRow), which the CHECKs of the table require.
@SuppressWarnings({"PMD.CommentSize", "PMD.NullAssignment"})
public class InventoryItemEntity implements UpdateAttributed {

    /** Storage length of opaque external identifiers such as order or challenge ids. */
    private static final int IDENTIFIER_LENGTH = 36;
    /** Storage length of the item name. */
    private static final int NAME_LENGTH = 50;
    /** Storage length of the item type and effect columns. */
    private static final int ATTRIBUTE_LENGTH = 50;
    /** Storage length of the status and scope enum columns. */
    private static final int ENUM_LENGTH = 32;
    /** Longest icon color the UI kit names (tpi-accounting#390). */
    private static final int VARIANT_LENGTH = 16;
    /** Digits of the factor column, DECIMAL(6,2). */
    private static final int MULTIPLIER_PRECISION = 6;
    /** Decimals of the factor column, DECIMAL(6,2). */
    private static final int MULTIPLIER_SCALE = 2;

    /**
     * Stable internal primary key, generated when the instance is created.
     * Mapped as CHAR: the column is CHAR(36) and Hibernate would otherwise
     * expect binary(16) on MySQL, so schema validation fails at startup.
     */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;
    /** Account that owns the instance; never mutated. Mapped as CHAR, like id. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;
    /** External identifier of the item in Market's catalog. */
    @Column(name = "catalog_item_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String catalogItemId;
    /** Denormalized name captured at purchase time. */
    @Column(name = "item_name", nullable = false, length = NAME_LENGTH)
    private String itemName;
    /** Denormalized item type captured at purchase time. */
    @Column(name = "item_type", nullable = false, length = ATTRIBUTE_LENGTH)
    private String itemType;
    /** Denormalized item effect captured at purchase time. */
    @Column(name = "item_effect", nullable = false, length = ATTRIBUTE_LENGTH)
    private String itemEffect;
    /** Which challenges this item applies to: ALL, PRACTICAL_ONLY or THEORETICAL_ONLY, never null. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "applicable_challenge_scope", nullable = false, updatable = false, length = ENUM_LENGTH)
    private ApplicableChallengeScope applicableChallengeScope;
    /**
     * Whether the item also enters an exam (tpi-market#352): {@code true} means "also in
     * exams", never "only in exams". It is chosen by the professor in Mercado.
     */
    @Column(name = "usable_in_exams", nullable = false, updatable = false)
    private boolean usableInExams;
    /** Icon shape the professor chose in Mercado (tpi-accounting#390); null for items credited before it. */
    @Column(name = "icon_shape", updatable = false)
    private Integer iconShape;
    /** Icon color the professor chose in Mercado; null like {@code iconShape}. */
    @Column(name = "icon_variant", updatable = false, length = VARIANT_LENGTH)
    private String iconVariant;
    /**
     * When a boost spends a charge (tpi-accounting#148); null for items credited before it
     * and for shields, read through {@link ConsumptionRule#orDefault}.
     */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "consumption_rule", updatable = false, length = ENUM_LENGTH)
    private ConsumptionRule consumptionRule;
    /**
     * Factor a boost multiplies by (tpi-accounting#439); null for any other effect
     * and for boosts credited before it, which no longer enter a challenge.
     */
    @Column(name = "multiplier", updatable = false, precision = MULTIPLIER_PRECISION, scale = MULTIPLIER_SCALE)
    private BigDecimal multiplier;
    /** Market order or auction reference that originated the purchase; never mutated. */
    @Column(name = "order_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String orderId;
    /** Current lifecycle state; always one of the five machine states. */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "status", nullable = false, length = ENUM_LENGTH)
    private ItemStatus status;
    /**
     * Usage ceiling the instance was born with; never mutated. Null in a time based item
     * (tpi-accounting#447), which has a duration instead of charges.
     */
    @Column(name = "max_charges")
    private Integer maxCharges;
    /** Remaining uses, decremented on each consumption, never negative; null like maxCharges. */
    @Column(name = "remaining_uses")
    private Integer remainingUses;
    /** Minutes a time based item lasts from its credit; null in an item with charges. */
    @Column(name = "duration_minutes", updatable = false)
    private Integer durationMinutes;
    /** Instant a time based item ends: null until activated on first equip, then now plus its duration; null with charges. */
    @Column(name = "expires_datetime")
    private Instant expiresAt;
    /**
     * Row of the backpack where the student equipped the item; it decides which
     * challenges reserve it. Always populated while EQUIPPED, kept while RESERVED
     * (null only in an item reserved before the column existed) and null otherwise.
     */
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "equipped_row", length = ENUM_LENGTH)
    private EquipmentRow equippedRow;
    /** Challenge for which the item is reserved; populated only while RESERVED. */
    @Column(name = "reserved_challenge_id", length = IDENTIFIER_LENGTH)
    private String reservedChallengeId;
    /** Challenge in which the item was consumed; populated only while CONSUMED. */
    @Column(name = "consumed_challenge_id", length = IDENTIFIER_LENGTH)
    private String consumedChallengeId;
    /** Instant when the item reached CONSUMED; null until then. */
    @Column(name = "consumed_datetime")
    private Instant consumedDatetime;
    /** Creation audit timestamp. */
    @Column(name = "created_datetime", nullable = false, updatable = false)
    private Instant createdDatetime;
    /** External creator/process identity; never a fabricated privileged identity. */
    @Column(name = "created_user", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String createdUser;
    /** Last persistence update timestamp. */
    @Column(name = "last_updated_datetime", nullable = false)
    private Instant lastUpdatedDatetime;
    /** Same actor as the creator, kept by the audit convention of the schema. */
    @Column(name = "last_updated_user", nullable = false, length = IDENTIFIER_LENGTH)
    private String lastUpdatedUser;
    /** Activity flag; never used to hide consumed history. */
    @Column(name = "is_active", nullable = false)
    private boolean active;

    /**
     * Builds a validated, transient AVAILABLE instance with a fresh identifier.
     * @param accountId owner account identifier
     * @param creator technical process or actor for the audit fields
     * @param snapshot purchased item data captured from the confirmation event
     * @return transient AVAILABLE instance ready to be persisted by the caller
     */
    public static InventoryItemEntity create(UUID accountId, String creator, ItemSnapshot snapshot) {
        requireCreationArguments(accountId, creator, snapshot);
        if (snapshot.maxCharges() == null || snapshot.maxCharges() <= 0) {
            throw new IllegalArgumentException("Max charges must be positive");
        }
        InventoryItemEntity item = base(accountId, creator, snapshot);
        item.maxCharges = snapshot.maxCharges();
        item.remainingUses = snapshot.maxCharges();
        return item;
    }

    /**
     * Builds a validated, transient AVAILABLE time based instance (tpi-accounting#447): it
     * has no charges, only a duration, and its expiresAt is set when it is first equipped.
     * Only the credit of an ITEM_CONFIRMED with a duration uses it.
     * @param accountId owner account identifier
     * @param creator technical process or actor for the audit fields
     * @param snapshot purchased item data, without charges
     * @param durationMinutes minutes the item lasts from its activation, above zero
     * @return transient AVAILABLE instance ready to be persisted by the caller
     */
    public static InventoryItemEntity createTimeBased(UUID accountId, String creator, ItemSnapshot snapshot,
                                                      int durationMinutes) {
        requireCreationArguments(accountId, creator, snapshot);
        if (snapshot.maxCharges() != null) {
            throw new IllegalArgumentException("A time based item has no charges");
        }
        if (durationMinutes <= 0) {
            throw new IllegalArgumentException("Duration must be positive");
        }
        InventoryItemEntity item = base(accountId, creator, snapshot);
        item.durationMinutes = durationMinutes;
        return item;
    }

    private static void requireCreationArguments(UUID accountId, String creator, ItemSnapshot snapshot) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId is required");
        }
        if (creator == null) {
            throw new IllegalArgumentException("creator is required");
        }
        if (snapshot == null) {
            throw new IllegalArgumentException("snapshot is required");
        }
    }

    private static InventoryItemEntity base(UUID accountId, String creator, ItemSnapshot snapshot) {
        InventoryItemEntity item = new InventoryItemEntity();
        item.id = UUID.randomUUID();
        item.accountId = accountId;
        item.catalogItemId = identifier(snapshot.catalogItemId(), "catalogItemId");
        item.itemName = text(snapshot.itemName(), NAME_LENGTH, "itemName");
        item.itemType = text(snapshot.itemType(), ATTRIBUTE_LENGTH, "itemType");
        item.itemEffect = text(snapshot.itemEffect(), ATTRIBUTE_LENGTH, "itemEffect");
        if (snapshot.applicableChallengeScope() == null) {
            throw new IllegalArgumentException("applicableChallengeScope is required");
        }
        item.applicableChallengeScope = snapshot.applicableChallengeScope();
        item.usableInExams = snapshot.usableInExams();
        item.iconShape = snapshot.iconShape();
        item.iconVariant = snapshot.iconVariant();
        item.consumptionRule = snapshot.consumptionRule();
        item.multiplier = snapshot.multiplier();
        item.orderId = identifier(snapshot.orderId(), "orderId");
        item.status = ItemStatus.AVAILABLE;
        item.createdUser = identifier(creator, "creator");
        item.lastUpdatedUser = identifier(creator, "creator");
        item.active = true;
        return item;
    }

    /**
     * Whether the item lasts for a time instead of having charges (tpi-accounting#447).
     * @return true when it has a duration and no charges
     */
    public boolean isTimeBased() {
        return durationMinutes != null;
    }

    /**
     * Whether a time based item has ended at an instant; one with charges or not yet activated never does.
     * The instant itself counts as expired.
     * @param now the instant to compare with, from the caller's clock
     * @return true when it is time based and activated, and its end is not after now
     */
    public boolean isExpiredAt(Instant now) {
        return isTimeBased() && expiresAt != null && !expiresAt.isAfter(now);
    }

    /** Marks the record inactive; status and charges stay as they are. */
    public void markInactive() {
        active = false;
    }

    /** Reverts {@link #markInactive()}; never restores charges or consumed items. */
    public void markActive() {
        active = true;
    }

    /**
     * Transitions AVAILABLE or EQUIPPED to REVOKED, terminal: the purchase that credited the
     * item was not completed. A RESERVED or CONSUMED item is in use and is never revoked.
     */
    public void revoke() {
        if (status != ItemStatus.AVAILABLE && status != ItemStatus.EQUIPPED) {
            throw new IllegalStateException("Expected AVAILABLE or EQUIPPED but was " + status);
        }
        status = ItemStatus.REVOKED;
        equippedRow = null;
    }

    /**
     * Transitions AVAILABLE to EQUIPPED in one row of the backpack. Activates a time based item
     * on its first equip by setting expiresAt = now + durationMinutes.
     * @param row where the student equips it; it must admit the item's scope
     * @param now instant of the equip command from the caller's clock; required to activate a time based item
     */
    public void equip(EquipmentRow row, Instant now) {
        requireStatus(ItemStatus.AVAILABLE);
        requireAdmitted(row);
        status = ItemStatus.EQUIPPED;
        equippedRow = row;
        if (isTimeBased() && expiresAt == null) {
            if (now == null) {
                throw new IllegalArgumentException("now is required to activate a time based item");
            }
            expiresAt = now.plus(Duration.ofMinutes(durationMinutes));
        }
    }

    /**
     * Transitions AVAILABLE to EQUIPPED in one row of the backpack.
     * Delegates to {@link #equip(EquipmentRow, Instant)} without clock activation.
     * @param row where the student equips it; it must admit the item's scope
     */
    public void equip(EquipmentRow row) {
        equip(row, null);
    }

    /**
     * Moves an EQUIPPED item to another row without unequipping it.
     * @param row the new row; it must admit the item's scope
     */
    public void moveTo(EquipmentRow row) {
        requireStatus(ItemStatus.EQUIPPED);
        requireAdmitted(row);
        equippedRow = row;
    }

    /** Transitions EQUIPPED back to AVAILABLE, out of any row. */
    public void unequip() {
        requireStatus(ItemStatus.EQUIPPED);
        status = ItemStatus.AVAILABLE;
        equippedRow = null;
    }

    /**
     * Transitions EQUIPPED to RESERVED for one challenge.
     * @param challengeId challenge that reserves the item
     */
    public void reserve(String challengeId) {
        requireStatus(ItemStatus.EQUIPPED);
        reservedChallengeId = identifier(challengeId, "challengeId");
        status = ItemStatus.RESERVED;
    }

    /**
     * Returns a RESERVED item to AVAILABLE, out of its row, without consuming a
     * charge. Only the deactivation of an account does this: it empties the
     * equipment. An item that simply goes unused keeps its row, see
     * {@link #restoreEquipment()}.
     */
    public void release() {
        requireStatus(ItemStatus.RESERVED);
        status = ItemStatus.AVAILABLE;
        reservedChallengeId = null;
        equippedRow = null;
    }

    /**
     * Returns a RESERVED item to the equipment row it had before the reservation,
     * without consuming a charge. An item with no row to restore goes back to
     * AVAILABLE: reserved before rows existed, or omitted by a full selection.
     */
    public void restoreEquipment() {
        requireStatus(ItemStatus.RESERVED);
        returnToEquipment();
    }

    /**
     * Resolves a RESERVED item during challenge liquidation. A consumed item
     * spends one charge and reaches CONSUMED only at zero remaining uses;
     * otherwise it returns to its equipment row (decided on 2026-10-27).
     * A time based item never spends a charge: it is CONSUMED only if it
     * has ended at {@code now}, otherwise it returns to its row (D5, #447).
     * @param challengeId challenge being liquidated, recorded when consumed
     * @param consumed whether the item must spend one charge; ignored when time based
     * @param now instant of the closure, from the caller's clock
     * @return whether the item reached the terminal CONSUMED state
     */
    public boolean resolve(String challengeId, boolean consumed, Instant now) {
        requireStatus(ItemStatus.RESERVED);
        requireReservedFor(challengeId);
        if (isTimeBased()) {
            if (!isExpiredAt(now)) {
                returnToEquipment();
                return false;
            }
            markConsumed(challengeId, now);
            return true;
        }
        if (consumed) {
            requireCharges();
            if (remainingUses <= 0) {
                throw new IllegalStateException("A reserved item cannot have zero remaining uses");
            }
            remainingUses = remainingUses - 1;
        }
        if (consumed && remainingUses == 0) {
            markConsumed(challengeId, now);
            return true;
        }
        returnToEquipment();
        return false;
    }

    /**
     * Ends a time based item that nobody reserved: AVAILABLE or EQUIPPED to CONSUMED,
     * terminal, with no challenge and no charge spent (D4 and D5, #447). The consumption
     * instant is when Accounting records it; the real end stays in expires_datetime.
     * @param now instant of the job run, from the caller's clock
     * @throws IllegalStateException if it has charges, is not AVAILABLE or EQUIPPED, or has not ended
     */
    public void expire(Instant now) {
        if (!isTimeBased()) {
            throw new IllegalStateException("Only a time based item expires");
        }
        if (status != ItemStatus.AVAILABLE && status != ItemStatus.EQUIPPED) {
            throw new IllegalStateException("Expected AVAILABLE or EQUIPPED but was " + status);
        }
        if (!isExpiredAt(now)) {
            throw new IllegalStateException("The item has not ended at " + now);
        }
        status = ItemStatus.CONSUMED;
        consumedChallengeId = null;
        consumedDatetime = now;
        reservedChallengeId = null;
        equippedRow = null;
    }

    private void markConsumed(String challengeId, Instant now) {
        status = ItemStatus.CONSUMED;
        consumedChallengeId = identifier(challengeId, "challengeId");
        consumedDatetime = now;
        reservedChallengeId = null;
        equippedRow = null;
    }

    // Leaves the reservation. The row stays: the item goes back to it, and without
    // one to AVAILABLE, because the CHECK does not admit EQUIPPED without a row.
    private void returnToEquipment() {
        reservedChallengeId = null;
        status = equippedRow == null ? ItemStatus.AVAILABLE : ItemStatus.EQUIPPED;
    }

    /**
     * Gives back one charge that a reversed attempt had spent. A CONSUMED item has no charges
     * left, so it returns to AVAILABLE and forgets the attempt that consumed it; any other
     * state is kept (the item may be RESERVED by a later attempt). A REVOKED item never gets
     * a charge back: it is terminal and the caller must skip it.
     * @throws IllegalStateException if the item is REVOKED or already has all its charges
     */
    public void restoreCharge() {
        if (status == ItemStatus.REVOKED) {
            throw new IllegalStateException("A revoked item does not get a charge back");
        }
        requireCharges();
        if (remainingUses >= maxCharges) {
            throw new IllegalStateException("The item already has all its charges");
        }
        remainingUses = remainingUses + 1;
        if (status == ItemStatus.CONSUMED) {
            status = ItemStatus.AVAILABLE;
            consumedChallengeId = null;
            consumedDatetime = null;
        }
    }

    /**
     * Spends one charge of an item for a rectification (a shield). The last charge
     * consumes the item, which remembers the attempt. An item reserved by a later
     * attempt can be spent too: with charges left it stays reserved, and the last
     * charge takes it out of that reservation, so that attempt goes on without it.
     * @param challengeId attempt that is rectified
     * @return true if it was the last charge: the item is now CONSUMED
     * @throws IllegalStateException if not AVAILABLE, EQUIPPED or RESERVED by another
     *     attempt, or no charges
     */
    public boolean spendChargeForRectification(String challengeId) {
        return spendChargeOutsideReservation(challengeId);
    }

    /**
     * Spends one charge of an item for a closure that arrived after the stale
     * reservation job put it back in its row (#588). Same rule as the rectification:
     * AVAILABLE, EQUIPPED or RESERVED by another attempt, with charges; the last one
     * consumes the item for this attempt.
     * @param challengeId attempt that is settled late
     * @return true if it was the last charge: the item is now CONSUMED
     * @throws IllegalStateException if not AVAILABLE, EQUIPPED or RESERVED by another
     *     attempt, or no charges
     */
    public boolean spendChargeForLateClosure(String challengeId) {
        return spendChargeOutsideReservation(challengeId);
    }

    /**
     * Whether a closure that does not hold the item reserved can spend one of its
     * charges: AVAILABLE, EQUIPPED or RESERVED by another attempt, not time based,
     * with charges left. A REVOKED or CONSUMED item never can.
     * @param challengeId attempt that would spend it
     * @return true if {@link #spendChargeForLateClosure} would succeed
     */
    public boolean canSpendChargeOutsideReservation(String challengeId) {
        boolean free = status == ItemStatus.AVAILABLE || status == ItemStatus.EQUIPPED;
        return (free || isReservedByAnother(challengeId)) && !isTimeBased() && remainingUses > 0;
    }

    private boolean spendChargeOutsideReservation(String challengeId) {
        boolean free = status == ItemStatus.AVAILABLE || status == ItemStatus.EQUIPPED;
        if (!free && !isReservedByAnother(challengeId)) {
            throw new IllegalStateException("Expected AVAILABLE, EQUIPPED or RESERVED by another attempt but was "
                    + status);
        }
        requireCharges();
        if (remainingUses <= 0) {
            throw new IllegalStateException("The item has no charges left");
        }
        remainingUses = remainingUses - 1;
        if (remainingUses > 0) {
            return false;
        }
        status = ItemStatus.CONSUMED;
        consumedChallengeId = identifier(challengeId, "challengeId");
        consumedDatetime = Instant.now();
        reservedChallengeId = null;
        equippedRow = null;
        return true;
    }

    /**
     * Whether another attempt holds this item in a reservation.
     * @param challengeId attempt to compare with
     * @return true if the item is RESERVED for a different attempt
     */
    public boolean isReservedByAnother(String challengeId) {
        return status == ItemStatus.RESERVED && !reservedChallengeId.equals(challengeId);
    }

    /**
     * {@inheritDoc}
     * Only the flush listener calls it: the creator stays in created_user.
     */
    @Override
    public void markUpdatedBy(String userId) {
        lastUpdatedUser = identifier(userId, "userId");
    }

    /** Initializes audit timestamps when persistence actually occurs. */
    @PrePersist
    void onCreate() {
        createdDatetime = Instant.now();
        lastUpdatedDatetime = createdDatetime;
    }

    /** Advances the update audit timestamp without altering creation history. */
    @PreUpdate
    void onUpdate() {
        lastUpdatedDatetime = Instant.now();
    }

    // A time based item has no charges to spend or give back; its end is the job of the expiry job.
    private void requireCharges() {
        if (isTimeBased()) {
            throw new IllegalStateException("A time based item has no charges");
        }
    }

    private void requireStatus(ItemStatus expected) {
        if (status != expected) {
            throw new IllegalStateException("Expected " + expected + " but was " + status);
        }
    }

    private void requireAdmitted(EquipmentRow row) {
        if (row == null || !row.admits(applicableChallengeScope)) {
            throw new IllegalArgumentException("Row " + row + " does not admit scope " + applicableChallengeScope);
        }
    }

    private void requireReservedFor(String challengeId) {
        if (!reservedChallengeId.equals(challengeId)) {
            throw new IllegalStateException("Reserved for " + reservedChallengeId + " but resolved for " + challengeId);
        }
    }

    private static String identifier(String value, String name) {
        if (isBlank(value) || value.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        return value;
    }

    private static String text(String value, int maxLength, String name) {
        if (isBlank(value) || value.length() > maxLength) {
            throw new IllegalArgumentException("Invalid " + name);
        }
        return value;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
