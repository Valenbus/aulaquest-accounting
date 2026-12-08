package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquippedItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;

import java.util.List;
import java.util.UUID;

/**
 * Item service for Mercado's purchases and Persona 6/7's challenge attempts.
 * Every method joins the caller's transaction; none opens its own.
 */
@SuppressWarnings("PMD.CommentSize")
public interface InventoryItemService {

    /**
     * Credits a confirmed purchase at most once per account and order. A
     * repeated order, even with another eventId, creates nothing and
     * answers with the ITEM_CREDITED of the instance it already has.
     * @param eventId identifier of the ITEM_CONFIRMED message, for correlation
     * @param confirmed confirmed purchase payload from Mercado
     * @return the instance and whether it is new, repeated or a mismatch
     */
    ItemCreditResult creditItem(String eventId, ItemConfirmed confirmed);

    /**
     * Reserves EQUIPPED items for a challenge, all or nothing.
     * @param accountId account that owns every requested instance, never null
     * @param challengeId challenge that reserves the items
     * @param itemInstanceIds instances to reserve; duplicates processed once
     * @return one {@link ReservedItem} per instance reserved
     */
    List<ReservedItem> reserveItemsForChallenge(UUID accountId, String challengeId, List<UUID> itemInstanceIds);

    /**
     * Reserves, all or nothing, the EQUIPPED items that apply: by the row
     * where each was equipped (in an exam, only the items usable in exams), effect,
     * one per effect and {@code maxItems}. Items already RESERVED are returned
     * as they are (retry).
     * @param accountId account that owns the items, never null
     * @param challengeId challenge that reserves the items
     * @param contentType THEORETICAL or PRACTICAL, as Motor sends it
     * @param filter teacher's policy; {@link ItemSelectionFilter#none()} for none
     * @param isExam whether the attempt is an exam; {@code false} if absent
     * @return one {@link ReservedItem} per reserved instance; empty when none applies
     * @throws ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException
     *         when an item stopped being EQUIPPED between the read and the reservation
     */
    List<ReservedItem> reserveApplicableItemsForChallenge(UUID accountId, String challengeId, String contentType,
            ItemSelectionFilter filter, boolean isExam);

    /**
     * Reads the EQUIPPED items of one account, without locking. The caller decides
     * which of them apply to a given challenge (see {@code equippedRow}
     * of each) — inventory only projects, it never decides applicability itself.
     * @param accountId account whose equipped items are read, never null
     * @return one {@link EquippedItem} per instance currently EQUIPPED
     */
    List<EquippedItem> findEquippedItems(UUID accountId);

    /**
     * Reads the RESERVED items of one account for one challenge, without locking.
     * Used to rebuild a reservation response on a retry, when the life hold already
     * existed and nothing needs to be reserved again.
     * @param accountId account that owns the instances, never null
     * @param challengeId challenge whose reserved items are read
     * @return one {@link ReservedItem} per instance currently RESERVED for that challenge
     */
    List<ReservedItem> findReservedItemsForChallenge(UUID accountId, String challengeId);

    /**
     * Resolves RESERVED items of one account/challenge at liquidation.
     * @param accountId account whose RESERVED items are resolved, never null
     * @param challengeId challenge being liquidated
     * @param consumedItemIds instances Motor decided were spent
     * @param eventId eventId of the CHALLENGE_COMPLETED, for the audit lines
     * @param producer producer of the CHALLENGE_COMPLETED, the actor of the audit lines
     */
    void resolveReservedItemsForChallenge(UUID accountId, String challengeId, List<UUID> consumedItemIds,
                                          String eventId, String producer);

    /**
     * Returns RESERVED items of one account/challenge to the equipment row they had,
     * without spending a charge, for an attempt that ended unused: aborted, released
     * as stale or released technically. Only items still RESERVED for that exact
     * attempt are touched. An item without a row falls back to AVAILABLE. No event.
     * @param accountId account whose RESERVED items are released, never null
     * @param challengeId attempt whose reserved items are returned
     * @return released instance identifiers, empty when nothing was reserved
     */
    List<UUID> releaseReservedItemsForChallenge(UUID accountId, String challengeId);

    /**
     * Lectura pura, sin lock, acotada a los ítems RESERVED de esa cuenta/desafío.
     * @param accountId cuenta dueña de los ítems reservados, nunca null
     * @param challengeId desafío que reservó los ítems
     * @param itemInstanceIds ids a inspeccionar
     * @return true si alguno es una instancia RESERVED con item_effect ABSORB_FAILURE (un escudo)
     */
    boolean anyIsShield(UUID accountId, String challengeId, List<UUID> itemInstanceIds);

    /**
     * Lectura pura, sin lock, acotada a los ítems RESERVED de esa cuenta/desafío.
     * @param accountId cuenta dueña de los ítems reservados, nunca null
     * @param challengeId desafío que reservó los ítems
     * @param itemInstanceIds ids a inspeccionar
     * @return los ids de esa lista que son instancias RESERVED con item_effect ABSORB_FAILURE
     */
    List<UUID> findReservedShields(UUID accountId, String challengeId, List<UUID> itemInstanceIds);

    /**
     * Lectura pura, sin lock, acotada a los ítems RESERVED de esa cuenta/desafío
     * (tpi-accounting#148). El escudo (item_effect ABSORB_FAILURE) nunca entra: tiene su
     * propia regla.
     * @param accountId cuenta dueña de los ítems reservados, nunca null
     * @param challengeId desafío que reservó los ítems
     * @param itemInstanceIds ids a inspeccionar
     * @return los ids de esa lista que son instancias RESERVED con la regla CONSUME_ON_PASS_ONLY
     */
    List<UUID> findReservedPassOnlyItems(UUID accountId, String challengeId, List<UUID> itemInstanceIds);
}
