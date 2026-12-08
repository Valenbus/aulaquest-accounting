package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResponse;
import java.util.List;

/** The student's own equipment selection, the use case behind the HTTP route. */
public interface InventoryEquipmentService {

    /**
     * Replaces the equipped set of the authenticated student in one cohort.
     * @param courseCohortId external cohort identifier, from the route
     * @param selection the whole selection, each item with its row; never null
     * @return resulting set, what was unequipped and what was rejected
     */
    EquipSelectionResponse replaceMySelection(String courseCohortId, List<EquipSelectionItem> selection);
}
