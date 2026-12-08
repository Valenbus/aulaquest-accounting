package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import java.util.List;

/**
 * Equip/unequip transactions. The command path, which Roadmap left on
 * 2026-09-30, joins the transaction of its caller and builds the result event
 * without writing it: that handler registers the command, writes the event to
 * the outbox and saves it as the reply. The student's own selection over HTTP
 * opens its own transaction and publishes nothing.
 */
@SuppressWarnings("PMD.CommentSize")
public interface InventoryItemTransactionService {

    /**
     * Transitions each owned AVAILABLE instance to EQUIPPED. Partial operation:
     * invalid instances are rejected individually, never the whole batch. Each
     * instance goes to the row of the command; without one, to the only row its
     * scope admits. A row that does not admit the scope, or an item of scope ALL
     * without a row, is rejected with ROW_NOT_ALLOWED. An instance whose effect
     * is already equipped in that row is rejected with DUPLICATE_EFFECT_IN_ROW.
     * @param eventId identifier of the request, for correlation and the result event
     * @param request equip command payload from Roadmap
     * @return transitioned and rejected instances, and the result event
     */
    EquipResult equipItems(String eventId, ItemEquipRequested request);

    /**
     * Transitions each owned EQUIPPED instance back to AVAILABLE. Partial
     * operation, same rejection semantics as {@link #equipItems}.
     * @param eventId identifier of the request, for correlation and the result event
     * @param request unequip command payload from Roadmap
     * @return transitioned and rejected instances, and the result event
     */
    EquipResult unequipItems(String eventId, ItemEquipRequested request);

    /**
     * Replaces the equipped set of one account with the selection: equips what
     * is selected in its row, moves what changed row and unequips what is not
     * selected. A row that does not admit the item's scope is rejected with
     * ROW_NOT_ALLOWED. Only one instance of each effect can remain equipped in
     * a row; duplicates are rejected with DUPLICATE_EFFECT_IN_ROW. One
     * transaction and no event.
     * @param studentId external student identifier
     * @param courseCohortId external cohort identifier
     * @param selection the whole selection, possibly empty, never null
     * @return resulting set, what was unequipped and what was rejected
     */
    EquipSelectionResult replaceEquippedSelection(String studentId, String courseCohortId,
                                                  List<EquipSelectionItem> selection);
}
