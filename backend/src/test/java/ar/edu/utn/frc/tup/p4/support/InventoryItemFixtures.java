package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.BoostEffect;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Reusable person 5 fixture: leaves an inventory item in a known state (AVAILABLE, EQUIPPED,
 * RESERVED or consumed) for integration tests that need one before exercising another domain
 * (challenge reservation, settlement, queries). Nothing is ever inserted by SQL: there are two
 * routes, both through the real inventory.
 * <p><b>Message route: {@link #buyAndEquipItem}.</b> Goes through the two real entry points of
 * the inventory: Market's {@code ITEM_CONFIRMED} (creates the instance) and Roadmap's
 * {@code ITEM_EQUIP_REQUESTED} (equips it, on behalf of the student), via
 * {@link ItemConfirmedHandler} and {@link ItemEquipRequestedHandler}, the same beans the Kafka
 * listeners call. Both handlers open their own transaction and register their {@code eventId} in
 * {@code processed_events}, so the test has to pass the tracker of
 * {@link AbstractDomainMySqlIntegrationTest#trackEvent} to get those rows deleted. The only read is
 * a {@code SELECT} of the new item's id, because the handlers return nothing. It always ends
 * EQUIPPED.
 * <p><b>Service route: {@link #createAvailable}, {@link #createEquipped}, {@link #reserve} and
 * {@link #createConsumed}.</b> Goes through {@link InventoryItemService} and
 * {@link InventoryItemTransactionService} ({@code creditItem}, {@code equipItems},
 * {@code reserveItemsForChallenge} and {@code resolveReservedItemsForChallenge}), the entry points
 * the handlers and the challenge flow call, so it reaches states the message route does not
 * (AVAILABLE, RESERVED, consumed). It does not register idempotency, so there is nothing to track.
 * Each method takes the test's {@link TransactionTemplate} and runs every step in a transaction of
 * its own, which commits before the next one. <b>Call them outside any transaction</b>, the way
 * {@link ChallengeReservationFixtures} does. That mirrors production, where each step is a separate
 * message or request, and it is required: the inventory repository's {@code lockById} refreshes the
 * item from the database, so a state change not yet committed is discarded by the next lock in the
 * same transaction and the next step sees the old state. Do not "optimize" these into a single
 * transaction.
 * <p>Both routes require {@code app.inventory.writer.enabled=true} on the test and an account that
 * already exists, created by {@link StudentAccountFixtures} (or {@code createAccount} of
 * {@link AbstractDomainMySqlIntegrationTest}); this fixture never creates one.
 * <p>The charge ceiling travels in the event, as Market sends it: {@link #TWO_CHARGE_ITEM} is built
 * with 2 charges and any other catalog id with 1. The scope is optional: use the overload of
 * {@code createAvailable} that takes an {@link ApplicableChallengeScope}; otherwise the item
 * applies to any challenge.
 * <p>The equip event is written to {@code outbox_events} with the id of the <b>account</b>, not of
 * the item, so cleanup has to delete the outbox rows by both ids: use {@link #deleteItemsOf}. The
 * application never deletes items; this is for tests only.
 */
public final class InventoryItemFixtures {

    /**
     * Producer of the purchase event ({@code ITEM_CONFIRMED}), as Market publishes it in its develop (checked
     * 2026-09-30). It does not follow the tema-XX-service-name format of contratos-kafka v5; change it once the name
     * is agreed.
     */
    public static final String MARKET_PRODUCER = "market-service";

    /**
     * Producer of the equip and unequip commands ({@code ITEM_EQUIP_REQUESTED}): the asyncapi contract says Roadmap
     * publishes them. As in its develop (checked 2026-10-01); change it once the name is agreed.
     */
    public static final String ROADMAP_PRODUCER = "tema-10-roadmap-service";

    /** Catalog id of a single-charge item; the id is arbitrary, Accounting accepts any. */
    public static final String SINGLE_CHARGE_ITEM = "ITEM-PLACEHOLDER-1";

    /** Catalog id of a two-charge item: its first use returns it to AVAILABLE instead of consuming it. */
    public static final String TWO_CHARGE_ITEM = "ITEM-PLACEHOLDER-2";

    /** Default item type: a shield, which has no challenge scope restriction. */
    public static final String SHIELD = "SHIELD";

    /** Default item effect of the shield. */
    public static final String ABSORB_FAILURE = "ABSORB_FAILURE";

    /** A coins booster: an item that is not a shield, so an approval does not become SHIELD_APPLIED. */
    public static final String BOOST_COINS = "BOOST_COINS";

    /** Effect of the coins booster, as Mercado emits it for a BOOST_COINS item. */
    public static final String BOOST_COINS_EFFECT = "BOOST_COINS";

    /** Factor of every boost of the tests; one without it comes only from {@link #removeFactor}. */
    public static final BigDecimal BOOST_MULTIPLIER = new BigDecimal("1.50");

    private static final String CONFIRMED = "ITEM_CONFIRMED";
    private static final String EQUIP_REQUESTED = "ITEM_EQUIP_REQUESTED";

    private InventoryItemFixtures() {
    }

    /**
     * The factor an item carries by its effect: only a boost has one.
     * @param effect item effect
     * @return {@link #BOOST_MULTIPLIER} for a boost, null for anything else, such as a shield
     */
    public static BigDecimal factorFor(String effect) {
        return BoostEffect.isBoost(effect) ? BOOST_MULTIPLIER : null;
    }

    /**
     * Same as {@link #factorFor}, as the JSON node of ITEM_CONFIRMED.
     * @param effect item effect
     * @return the factor node for a boost, null for anything else
     */
    public static JsonNode factorNodeFor(String effect) {
        return BoostEffect.isBoost(effect) ? JsonNodeFactory.instance.numberNode(BOOST_MULTIPLIER) : null;
    }

    /**
     * Leaves a boost as one credited before tpi-accounting#439, the only way to get one:
     * ITEM_CONFIRMED no longer credits a boost without a factor.
     * @param jdbc the test's connection
     * @param item the boost
     */
    public static void removeFactor(JdbcTemplate jdbc, UUID item) {
        jdbc.update("UPDATE inventory_items SET multiplier = NULL WHERE id = ?", item.toString());
    }

    /**
     * Buys and equips a single-charge shield for {@code account}, through the message handlers.
     * @param confirmed real {@link ItemConfirmedHandler} bean, injected by the test
     * @param equip real {@link ItemEquipRequestedHandler} bean, injected by the test
     * @param jdbc used only to read the id of the instance the handler created
     * @param account account created by {@link StudentAccountFixtures}
     * @param trackEvent receives each {@code eventId} the fixture registers, to delete it afterwards
     * @return the id of the equipped item instance
     */
    public static UUID buyAndEquipItem(ItemConfirmedHandler confirmed, ItemEquipRequestedHandler equip,
                                       JdbcTemplate jdbc, StudentAccountFixtures.CreatedAccount account,
                                       Consumer<String> trackEvent) {
        return buyAndEquipItem(confirmed, equip, jdbc, account, SHIELD, ABSORB_FAILURE, trackEvent);
    }

    /**
     * Same as {@link #buyAndEquipItem(ItemConfirmedHandler, ItemEquipRequestedHandler, JdbcTemplate,
     * StudentAccountFixtures.CreatedAccount, Consumer)}, with a caller-chosen type and effect.
     * @param confirmed real {@link ItemConfirmedHandler} bean, injected by the test
     * @param equip real {@link ItemEquipRequestedHandler} bean, injected by the test
     * @param jdbc used only to read the id of the instance the handler created
     * @param account account created by {@link StudentAccountFixtures}
     * @param itemType type of the purchased item
     * @param itemEffect effect of the purchased item
     * @param trackEvent receives each {@code eventId} the fixture registers, to delete it afterwards
     * @return the id of the equipped item instance
     */
    public static UUID buyAndEquipItem(ItemConfirmedHandler confirmed, ItemEquipRequestedHandler equip,
                                       JdbcTemplate jdbc, StudentAccountFixtures.CreatedAccount account,
                                       String itemType, String itemEffect, Consumer<String> trackEvent) {
        String studentId = account.key().studentId();
        String courseId = account.key().courseCohortId();
        String orderId = UUID.randomUUID().toString();
        confirmed.handle(tracked(trackEvent), CONFIRMED, MARKET_PRODUCER, new ItemConfirmed(studentId, courseId,
                orderId, SINGLE_CHARGE_ITEM, defaultItemName(itemType), itemType, itemEffect, 1, "ALL", null, null, null, factorNodeFor(itemEffect), null, BooleanNode.TRUE));
        UUID item = UUID.fromString(jdbc.queryForObject("SELECT id FROM inventory_items WHERE order_id = ?",
                String.class, orderId));
        equip.handle(tracked(trackEvent), EQUIP_REQUESTED, ROADMAP_PRODUCER,
                new ItemEquipRequested(studentId, courseId, List.of(item), EquipmentRow.PRACTICAL), true);
        assertEquals("EQUIPPED", jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?",
                String.class, item.toString()));
        return item;
    }

    /**
     * Credits a single-charge shield to the account, as Market's {@code ITEM_CONFIRMED} would, through
     * {@link InventoryItemService}.
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param key student/cohort pair of an existing active account
     * @param orderId Market order the item comes from
     * @return the id of the new AVAILABLE item
     */
    public static UUID createAvailable(TransactionTemplate transaction, InventoryItemService items,
                                       AccountKey key, String orderId) {
        return createAvailable(transaction, items, key, orderId, SINGLE_CHARGE_ITEM);
    }

    /**
     * Same as {@link #createAvailable(TransactionTemplate, InventoryItemService, AccountKey, String)},
     * for a chosen catalog item, for example {@link #TWO_CHARGE_ITEM}.
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param key student/cohort pair of an existing active account
     * @param orderId Market order the item comes from
     * @param catalogItemId catalog item known to the local catalog
     * @return the id of the new AVAILABLE item
     */
    public static UUID createAvailable(TransactionTemplate transaction, InventoryItemService items,
                                       AccountKey key, String orderId, String catalogItemId) {
        return createAvailable(transaction, items, key, orderId, catalogItemId, ApplicableChallengeScope.ALL);
    }

    /**
     * Credits one confirmed purchase and returns the persisted instance.
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param eventId identifier of the ITEM_CONFIRMED message
     * @param confirmed confirmed purchase payload
     * @return the persisted item instance
     */
    public static InventoryItemEntity createItemInstance(InventoryItemService items, String eventId,
                                                         ItemConfirmed confirmed) {
        return items.creditItem(eventId, confirmed).item();
    }

    /**
     * Same as {@link #createAvailable(TransactionTemplate, InventoryItemService, AccountKey, String, String)},
     * for an item restricted to a challenge scope.
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param key student/cohort pair of an existing active account
     * @param orderId Market order the item comes from
     * @param catalogItemId arbitrary catalog id; {@link #TWO_CHARGE_ITEM} gives 2 charges, any other 1
     * @param scope scope the professor chose, or null for none
     * @return the id of the new AVAILABLE item
     */
    public static UUID createAvailable(TransactionTemplate transaction, InventoryItemService items,
                                       AccountKey key, String orderId, String catalogItemId,
                                       ApplicableChallengeScope scope) {
        ItemConfirmed confirmed = new ItemConfirmed(key.studentId(), key.courseCohortId(), orderId, catalogItemId,
                defaultItemName(SHIELD), SHIELD, ABSORB_FAILURE, TWO_CHARGE_ITEM.equals(catalogItemId) ? 2 : 1,
                scope.name(), null, null, null, null, null, BooleanNode.TRUE);
        return transaction.execute(status ->
                createItemInstance(items, UUID.randomUUID().toString(), confirmed).getId());
    }

    /**
     * Credits an unactivated time-based boost (durationMinutes, null expiresAt).
     * @param transaction the test's transaction template
     * @param items real inventory service
     * @param key student/cohort key
     * @param orderId Market order reference
     * @param durationMinutes positive duration in minutes
     * @return instance id of the newly created AVAILABLE time-based item
     */
    public static UUID createAvailableTimeBased(TransactionTemplate transaction, InventoryItemService items,
                                               AccountKey key, String orderId, int durationMinutes) {
        ItemConfirmed confirmed = new ItemConfirmed(key.studentId(), key.courseCohortId(), orderId, "cat-boost-ttl",
                "Boost XP", "BOOST_XP", "BOOST_XP", null,
                "ALL", null, null, null, factorNodeFor("BOOST_XP"),
                JsonNodeFactory.instance.numberNode(durationMinutes), BooleanNode.TRUE);
        return transaction.execute(status ->
                createItemInstance(items, UUID.randomUUID().toString(), confirmed).getId());
    }

    /**
     * Credits a single-charge shield and equips it, through the services (see the class comment for how
     * this differs from {@link #buyAndEquipItem}).
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param equipment real {@link InventoryItemTransactionService} bean, injected by the test
     * @param key student/cohort pair of an existing active account
     * @param orderId Market order the item comes from
     * @return the id of the new EQUIPPED item
     */
    public static UUID createEquipped(TransactionTemplate transaction, InventoryItemService items,
                                      InventoryItemTransactionService equipment, AccountKey key, String orderId) {
        return createEquipped(transaction, items, equipment, key, orderId, SINGLE_CHARGE_ITEM);
    }

    /**
     * Same as {@link #createEquipped(TransactionTemplate, InventoryItemService,
     * InventoryItemTransactionService, AccountKey, String)}, for a chosen catalog item.
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param equipment real {@link InventoryItemTransactionService} bean, injected by the test
     * @param key student/cohort pair of an existing active account
     * @param orderId Market order the item comes from
     * @param catalogItemId catalog item known to the local catalog
     * @return the id of the new EQUIPPED item
     */
    public static UUID createEquipped(TransactionTemplate transaction, InventoryItemService items,
                                      InventoryItemTransactionService equipment, AccountKey key, String orderId,
                                      String catalogItemId) {
        UUID itemId = createAvailable(transaction, items, key, orderId, catalogItemId);
        EquipResult result = transaction.execute(status -> equipment.equipItems(UUID.randomUUID().toString(),
                new ItemEquipRequested(key.studentId(), key.courseCohortId(), List.of(itemId), EquipmentRow.PRACTICAL)));
        if (result == null || !result.equipped().contains(itemId)) {
            throw new IllegalStateException("Fixture could not equip item " + itemId + ": "
                    + (result == null ? null : result.rejected()));
        }
        return itemId;
    }

    /**
     * Reserves an EQUIPPED item for a challenge, as the challenge reservation does.
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param accountId account that owns the item
     * @param itemId EQUIPPED item to reserve
     * @param challengeId Motor's attempt id
     */
    public static void reserve(TransactionTemplate transaction, InventoryItemService items, UUID accountId,
                               UUID itemId, String challengeId) {
        List<ReservedItem> reserved = transaction.execute(status ->
                items.reserveItemsForChallenge(accountId, challengeId, List.of(itemId)));
        if (reserved == null || reserved.size() != 1) {
            throw new IllegalStateException("Fixture expected to reserve item " + itemId + ", got " + reserved);
        }
    }

    /**
     * Credits, equips, reserves and then settles an item as consumed by a challenge. The item ends CONSUMED
     * only if that was its last charge: with {@link #SINGLE_CHARGE_ITEM} it does; with
     * {@link #TWO_CHARGE_ITEM} it goes back to AVAILABLE with one charge left.
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param equipment real {@link InventoryItemTransactionService} bean, injected by the test
     * @param key student/cohort pair of an existing active account
     * @param accountId id of that same account
     * @param orderId Market order the item comes from
     * @param challengeId Motor's attempt id the item is consumed in
     * @return the id of the item
     */
    public static UUID createConsumed(TransactionTemplate transaction, InventoryItemService items,
                                      InventoryItemTransactionService equipment, AccountKey key, UUID accountId,
                                      String orderId, String challengeId) {
        return createConsumed(transaction, items, equipment, key, accountId, orderId, challengeId,
                SINGLE_CHARGE_ITEM);
    }

    /**
     * Same as {@link #createConsumed(TransactionTemplate, InventoryItemService,
     * InventoryItemTransactionService, AccountKey, UUID, String, String)}, for a chosen catalog item.
     * @param transaction the test's {@link TransactionTemplate}; the caller must not be in a transaction
     * @param items real {@link InventoryItemService} bean, injected by the test
     * @param equipment real {@link InventoryItemTransactionService} bean, injected by the test
     * @param key student/cohort pair of an existing active account
     * @param accountId id of that same account
     * @param orderId Market order the item comes from
     * @param challengeId Motor's attempt id the item is consumed in
     * @param catalogItemId catalog item known to the local catalog
     * @return the id of the item
     */
    public static UUID createConsumed(TransactionTemplate transaction, InventoryItemService items,
                                      InventoryItemTransactionService equipment, AccountKey key, UUID accountId,
                                      String orderId, String challengeId, String catalogItemId) {
        UUID itemId = createEquipped(transaction, items, equipment, key, orderId, catalogItemId);
        reserve(transaction, items, accountId, itemId, challengeId);
        transaction.executeWithoutResult(status ->
                items.resolveReservedItemsForChallenge(accountId, challengeId, List.of(itemId),
                        UUID.randomUUID().toString(), "fixtures"));
        return itemId;
    }

    /**
     * Deletes the items of an account and the outbox rows tied to them. Fixture-only {@code DELETE}: the
     * application never deletes items. The purchase event is keyed by the item id and the equip event by the
     * account id, so both are removed (and so is any other outbox row keyed by that account id). Call it before
     * deleting the account itself (foreign keys are RESTRICT), typically from {@code deleteDomainData}.
     * @param jdbc the test's {@link JdbcTemplate}
     * @param accountId account whose items to delete
     */
    public static void deleteItemsOf(JdbcTemplate jdbc, UUID accountId) {
        String id = accountId.toString();
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
        // The items still have to exist here: the purchase event is found through them.
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbc.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbc.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    /**
     * A name that matches the type, so the events that carry it (ITEM_CREDITED, ITEM_CONSUMED) are coherent.
     * @param itemType type of the item
     * @return the Spanish name Market would give it, or the type itself when there is none
     */
    public static String defaultItemName(String itemType) {
        return switch (itemType) {
            case SHIELD -> "Escudo";
            case BOOST_COINS -> "Multiplicador";
            default -> itemType;
        };
    }

    private static String tracked(Consumer<String> trackEvent) {
        String eventId = UUID.randomUUID().toString();
        trackEvent.accept(eventId);
        return eventId;
    }
}
