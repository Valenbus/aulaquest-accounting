package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

/**
 * Payload of an ITEM_EQUIP_REQUESTED or ITEM_UNEQUIP_REQUESTED command from
 * Roadmap, parsed from the envelope.
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier
 * @param itemInstanceIds identifiers of the instances to transition
 * @param row row where every instance is equipped; optional, and without it only an
 *            item whose scope admits a single row is equipped. Unequipping ignores it
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemEquipRequested(String studentId, @JsonProperty("course_id") String courseCohortId,
                                 List<UUID> itemInstanceIds, EquipmentRow row) {

    /**
     * A command that names no row.
     * @param student external student identifier
     * @param cohort external cohort identifier
     * @param ids identifiers of the instances to transition
     */
    public ItemEquipRequested(String student, String cohort, List<UUID> ids) {
        this(student, cohort, ids, null);
    }
}
