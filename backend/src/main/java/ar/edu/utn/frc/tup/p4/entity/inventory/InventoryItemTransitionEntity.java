package ar.edu.utn.frc.tup.p4.entity.inventory;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One transition of an inventory item (inventory_item_transitions): caused
 * by a challenge, or its purchase or revocation, which carry no challenge. Append-only: only the native statement of
 * its repository inserts it, and it is never updated.
 */
@Entity
@Table(name = "inventory_item_transitions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
// Checkstyle requires one @param per factory argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public class InventoryItemTransitionEntity {

    /** Length of identifiers stored as CHAR(36). */
    private static final int IDENTIFIER_LENGTH = 36;

    /** First revision a rectification can have. */
    private static final int FIRST_REVISION = 1;

    /** Name of the row id parameter in its validation message. */
    private static final String ROW_ID = "rowId";

    /** Name of the item parameter in its validation message. */
    private static final String ITEM = "item";

    /** Name of the parameter with the status before, for the error message. */
    private static final String BEFORE = "before";

    /** Name of the attempt parameter, for the validation messages. */
    private static final String CHALLENGE = "challenge";

    /** Identifier of the row, never reused. */
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID id;
    /** Account that was locked for the transition. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "account_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID accountId;
    /** Item that changed. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "item_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private UUID itemId;
    /** Attempt that caused it: the id_attempt of Motor. Null in ACQUIRED and REVOKED. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "challenge_id", updatable = false, length = IDENTIFIER_LENGTH)
    private String challengeId;
    /** What happened to the item. Native ENUM. */
    @Enumerated(EnumType.STRING)
    @Column(name = "transition_type", nullable = false, updatable = false)
    private ItemTransitionType transitionType;
    /** Status of the item before the transition; null in ACQUIRED. Native ENUM. */
    @Enumerated(EnumType.STRING)
    @Column(name = "from_status", updatable = false)
    private ItemStatus fromStatus;
    /** Status of the item after the transition. Native ENUM. */
    @Enumerated(EnumType.STRING)
    @Column(name = "to_status", nullable = false, updatable = false)
    private ItemStatus toStatus;
    /** True only when a resolution spent one charge of the item. */
    @Column(name = "charge_spent", nullable = false, updatable = false)
    private boolean chargeSpent;
    /** Charges the item had left after the transition; null for a time based item, which has none. */
    @Column(name = "remaining_uses_after", updatable = false)
    private Integer remainingUsesAfter;
    /**
     * Revision of the rectification that caused it; null in the other kinds. The unique key
     * (item, attempt, kind and revision) lives in the migration, as a functional index.
     */
    @Column(name = "result_revision", updatable = false)
    private Integer resultRevision;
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
     * Builds the row of a transition that already happened on the item. The
     * status before comes from the kind of transition; the status after and
     * the charges left are read from the item, so call it after the change.
     * @param rowId identifier of the new row
     * @param item item after the transition
     * @param challenge attempt that caused it
     * @param type kind of transition
     * @param spent whether a charge was spent
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity of(UUID rowId, InventoryItemEntity item, String challenge,
                                                   ItemTransitionType type, boolean spent) {
        requireParameter(rowId, ROW_ID);
        requireParameter(item, ITEM);
        requireParameter(type, "type");
        if (spent && type != ItemTransitionType.RESOLVED) {
            throw new IllegalArgumentException("Only a resolution spends a charge");
        }
        InventoryItemTransitionEntity row = new InventoryItemTransitionEntity();
        row.id = rowId;
        row.accountId = item.getAccountId();
        row.itemId = item.getId();
        row.challengeId = identifier(challenge, CHALLENGE);
        row.transitionType = type;
        row.fromStatus = type == ItemTransitionType.RESERVED ? ItemStatus.EQUIPPED : ItemStatus.RESERVED;
        row.toStatus = item.getStatus();
        row.chargeSpent = spent;
        row.remainingUsesAfter = item.getRemainingUses();
        row.active = true;
        return row;
    }

    /**
     * Builds the row of a charge that a reversal gave back. The status before is the one the
     * item had when the reversal arrived (CONSUMED goes back to AVAILABLE; any other stays), the
     * rest is read from the item, so call it after the change. It spends no charge.
     * @param rowId identifier of the new row
     * @param item item after getting its charge back
     * @param challenge attempt that is reversed
     * @param before status of the item before the charge came back
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity restored(UUID rowId, InventoryItemEntity item, String challenge,
                                                         ItemStatus before) {
        requireParameter(rowId, ROW_ID);
        requireParameter(item, ITEM);
        requireParameter(before, BEFORE);
        InventoryItemTransitionEntity row = new InventoryItemTransitionEntity();
        row.id = rowId;
        row.accountId = item.getAccountId();
        row.itemId = item.getId();
        row.challengeId = identifier(challenge, CHALLENGE);
        row.transitionType = ItemTransitionType.CHARGE_RESTORED;
        row.fromStatus = before;
        row.toStatus = item.getStatus();
        row.chargeSpent = false;
        row.remainingUsesAfter = item.getRemainingUses();
        row.active = true;
        return row;
    }

    /**
     * Builds the row of an item that just entered the inventory. It has no
     * challenge and no status before; call it after the item was created.
     * @param rowId identifier of the new row
     * @param item item just credited, AVAILABLE
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity acquired(UUID rowId, InventoryItemEntity item) {
        return withoutChallenge(rowId, item, ItemTransitionType.ACQUIRED, null);
    }

    /**
     * Builds the row of an item that Mercado revoked. It has no challenge;
     * call it after the item was revoked.
     * @param rowId identifier of the new row
     * @param item item already REVOKED
     * @param before status of the item before the revocation
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity revoked(UUID rowId, InventoryItemEntity item, ItemStatus before) {
        requireParameter(before, BEFORE);
        return withoutChallenge(rowId, item, ItemTransitionType.REVOKED, before);
    }

    /**
     * Builds the row of a time based item that ended with no challenge. It spends no
     * charge and has none left to count; call it after the item expired.
     * @param rowId identifier of the new row
     * @param item item already CONSUMED by its expiry
     * @param before status of the item before it expired
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity expired(UUID rowId, InventoryItemEntity item, ItemStatus before) {
        requireParameter(before, BEFORE);
        return withoutChallenge(rowId, item, ItemTransitionType.EXPIRED, before);
    }

    private static InventoryItemTransitionEntity withoutChallenge(UUID rowId, InventoryItemEntity item,
                                                                  ItemTransitionType type, ItemStatus before) {
        requireParameter(rowId, ROW_ID);
        requireParameter(item, ITEM);
        InventoryItemTransitionEntity row = new InventoryItemTransitionEntity();
        row.id = rowId;
        row.accountId = item.getAccountId();
        row.itemId = item.getId();
        row.transitionType = type;
        row.fromStatus = before;
        row.toStatus = item.getStatus();
        row.remainingUsesAfter = item.getRemainingUses();
        row.active = true;
        return row;
    }

    /**
     * Builds the row of a charge that a rectification to disapproved spent on a free
     * shield. Call it after the change: the rest is read from the item.
     * @param rowId identifier of the new row
     * @param item shield after losing the charge
     * @param challenge rectified attempt
     * @param before shield status before the spend
     * @param revision revision of the rectification
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity rectificationSpent(UUID rowId, InventoryItemEntity item,
                                                                   String challenge, ItemStatus before,
                                                                   int revision) {
        return rectification(rowId, item, challenge, ItemTransitionType.RECTIFICATION_SPENT, before, revision);
    }

    /**
     * Builds the row of a charge that a rectification to approved gave back; like
     * {@link #restored}, plus the revision.
     * @param rowId identifier of the new row
     * @param item item after getting its charge back
     * @param challenge attempt that is rectified
     * @param before status of the item before the charge came back
     * @param revision revision of the rectification
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity rectificationRestored(UUID rowId, InventoryItemEntity item,
                                                                      String challenge, ItemStatus before,
                                                                      int revision) {
        return rectification(rowId, item, challenge, ItemTransitionType.RECTIFICATION_RESTORED, before, revision);
    }

    /**
     * Builds the RESOLVED row of a late closure (#588): the stale reservation job
     * already put the item back in its row, so it leaves the status it has now, not
     * RESERVED. Same kind as the resolution of a normal closure, so the reversal and
     * the rectification read both alike. Call it after the change.
     * @param rowId identifier of the new row
     * @param item item after the resolution
     * @param challenge attempt that is settled late
     * @param before status of the item before the resolution
     * @param spent whether the closure spent one of its charges
     * @return transient row for the native insert
     */
    public static InventoryItemTransitionEntity lateResolved(UUID rowId, InventoryItemEntity item, String challenge,
                                                             ItemStatus before, boolean spent) {
        requireParameter(rowId, ROW_ID);
        requireParameter(item, ITEM);
        requireParameter(before, BEFORE);
        InventoryItemTransitionEntity row = new InventoryItemTransitionEntity();
        row.id = rowId;
        row.accountId = item.getAccountId();
        row.itemId = item.getId();
        row.challengeId = identifier(challenge, CHALLENGE);
        row.transitionType = ItemTransitionType.RESOLVED;
        row.fromStatus = before;
        row.toStatus = item.getStatus();
        row.chargeSpent = spent;
        row.remainingUsesAfter = item.getRemainingUses();
        row.active = true;
        return row;
    }

    private static InventoryItemTransitionEntity rectification(UUID rowId, InventoryItemEntity item,
                                                               String challenge, ItemTransitionType type,
                                                               ItemStatus before, int revision) {
        requireParameter(rowId, ROW_ID);
        requireParameter(item, ITEM);
        requireParameter(before, BEFORE);
        if (revision < FIRST_REVISION) {
            throw new IllegalArgumentException("A rectification revision is at least 1");
        }
        InventoryItemTransitionEntity row = new InventoryItemTransitionEntity();
        row.id = rowId;
        row.accountId = item.getAccountId();
        row.itemId = item.getId();
        row.challengeId = identifier(challenge, CHALLENGE);
        row.transitionType = type;
        row.fromStatus = before;
        row.toStatus = item.getStatus();
        row.chargeSpent = type == ItemTransitionType.RECTIFICATION_SPENT;
        row.remainingUsesAfter = item.getRemainingUses();
        row.resultRevision = revision;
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
