package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/**
 * Spring Data access to inventory_item_transitions. It extends Repository
 * and not JpaRepository so it has no save(), which would merge over an
 * existing row. Querying before inserting would race between threads, and
 * INSERT IGNORE turns any error into a warning: the insert is a single
 * native statement.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface JpaInventoryItemTransitionRepository extends Repository<InventoryItemTransitionEntity, UUID> {

    /** Name of the account parameter of the native queries. */
    String ACCOUNT_ID = "accountId";

    /** Name of the attempt parameter of the native queries. */
    String CHALLENGE_ID = "challengeId";

    /**
     * Inserts the row unless the item already has one for the attempt and
     * the kind of transition. A duplicate changes nothing: id = id leaves the
     * existing row as it is. The columns come from the entity by SpEL, so the
     * method keeps one parameter (Checkstyle allows seven).
     * @param row transient row built by its factory
     * @return 1 if it inserted, 0 if the row already existed
     */
    @Modifying
    @Query(value = "INSERT INTO inventory_item_transitions ("
            + "id, account_id, item_id, challenge_id, transition_type, from_status, to_status, "
            + "charge_spent, remaining_uses_after, result_revision, created_user, created_datetime, "
            + "last_updated_user, last_updated_datetime, is_active) "
            + "VALUES (:#{#row.id.toString()}, :#{#row.accountId.toString()}, :#{#row.itemId.toString()}, "
            + ":#{#row.challengeId}, :#{#row.transitionType.name()}, :#{#row.fromStatus?.name()}, "
            + ":#{#row.toStatus.name()}, :#{#row.chargeSpent}, :#{#row.remainingUsesAfter}, "
            + ":#{#row.resultRevision}, "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), "
            + "'" + SystemActor.SYSTEM_USER_ID + "', NOW(6), TRUE) "
            + "ON DUPLICATE KEY UPDATE id = id",
            nativeQuery = true)
    int registerIfAbsent(@Param("row") InventoryItemTransitionEntity row);

    /**
     * Ids of the items whose charge the attempt spent in the account, net of the rectifications:
     * the charges spent by the closure (RESOLVED) and by the rectifications to disapproved,
     * minus the ones that the rectifications to approved gave back. An item counts while it
     * has more spent than given back.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the item ids
     */
    @Query(value = "SELECT item_id FROM inventory_item_transitions WHERE account_id = :accountId "
            + "AND challenge_id = :challengeId AND transition_type IN "
            + "('RESOLVED', 'RECTIFICATION_SPENT', 'RECTIFICATION_RESTORED') GROUP BY item_id "
            + "HAVING SUM(CASE WHEN transition_type = 'RESOLVED' AND charge_spent = 1 THEN 1 "
            + "WHEN transition_type = 'RECTIFICATION_SPENT' THEN 1 "
            + "WHEN transition_type = 'RECTIFICATION_RESTORED' THEN -1 ELSE 0 END) > 0",
            nativeQuery = true)
    List<String> findSpentItemIds(@Param(ACCOUNT_ID) String accountId, @Param(CHALLENGE_ID) String challengeId);

    /**
     * Ids of the items whose charge the closure of the attempt spent (RESOLVED), whatever the
     * rectifications did afterwards. It is what Motor listed in its closure.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the item ids
     */
    @Query(value = "SELECT DISTINCT item_id FROM inventory_item_transitions WHERE account_id = :accountId "
            + "AND challenge_id = :challengeId AND transition_type = 'RESOLVED' AND charge_spent = 1",
            nativeQuery = true)
    List<String> findClosureSpentItemIds(@Param(ACCOUNT_ID) String accountId,
                                         @Param(CHALLENGE_ID) String challengeId);

    /**
     * Ids of shields resolved by the settlement of the attempt.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the item ids
     */
    @Query(value = "SELECT DISTINCT t.item_id FROM inventory_item_transitions t "
            + "JOIN inventory_items i ON i.id = t.item_id WHERE t.account_id = :accountId "
            + "AND t.challenge_id = :challengeId AND t.transition_type = 'RESOLVED' "
            + "AND i.item_effect = 'ABSORB_FAILURE'",
            nativeQuery = true)
    List<String> findResolvedShieldItemIds(@Param(ACCOUNT_ID) String accountId,
                                           @Param(CHALLENGE_ID) String challengeId);

    /**
     * Ids of the items the attempt released with no resolution of it yet (#588).
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the item ids, ordered
     */
    @Query(value = "SELECT DISTINCT t.item_id FROM inventory_item_transitions t WHERE t.account_id = :accountId "
            + "AND t.challenge_id = :challengeId AND t.transition_type = 'RELEASED' AND NOT EXISTS ("
            + "SELECT 1 FROM inventory_item_transitions r WHERE r.item_id = t.item_id "
            + "AND r.challenge_id = t.challenge_id AND r.transition_type = 'RESOLVED') ORDER BY t.item_id",
            nativeQuery = true)
    List<String> findReleasedUnresolvedItemIds(@Param(ACCOUNT_ID) String accountId,
                                               @Param(CHALLENGE_ID) String challengeId);

    /**
     * Ids of the items that already got their charge back for the attempt.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return the item ids
     */
    @Query(value = "SELECT DISTINCT item_id FROM inventory_item_transitions WHERE account_id = :accountId "
            + "AND challenge_id = :challengeId AND transition_type = 'CHARGE_RESTORED'",
            nativeQuery = true)
    List<String> findRestoredItemIds(@Param(ACCOUNT_ID) String accountId,
                                     @Param(CHALLENGE_ID) String challengeId);

    /**
     * Rows of the transitions that change the effect of an attempt on its items, with the item copy.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier
     * @return one array per row, in the order of the select
     */
    @Query(value = "SELECT t.item_id, t.transition_type, t.charge_spent, t.remaining_uses_after, "
            + "t.result_revision, DATE_FORMAT(t.created_datetime, '%Y-%m-%dT%H:%i:%s.%fZ'), i.item_name, i.item_type, i.item_effect, "
            + "i.icon_shape, i.icon_variant, i.max_charges FROM inventory_item_transitions t "
            + "JOIN inventory_items i ON i.id = t.item_id WHERE t.account_id = :accountId "
            + "AND t.challenge_id = :challengeId AND t.transition_type IN ('RESOLVED', "
            + "'CHARGE_RESTORED', 'RECTIFICATION_SPENT', 'RECTIFICATION_RESTORED') "
            + "ORDER BY t.created_datetime, t.id",
            nativeQuery = true)
    List<Object[]> findAttemptEffectRows(@Param(ACCOUNT_ID) String accountId,
                                         @Param(CHALLENGE_ID) String challengeId);
}
