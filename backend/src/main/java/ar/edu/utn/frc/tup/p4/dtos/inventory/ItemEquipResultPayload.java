package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.UUID;

/**
 * JSON payload of ITEM_EQUIP_RESULT and ITEM_UNEQUIP_RESULT for Roadmap.
 * @param correlationId event id of the request being answered
 * @param studentId external student identifier
 * @param courseCohortId external cohort identifier
 * @param equipped identifiers of the instances that transitioned
 * @param rejected instances that could not be processed, each with its reason
 */
public record ItemEquipResultPayload(String correlationId, String studentId,
                                     @JsonProperty("course_id") String courseCohortId,
                                     List<UUID> equipped, List<RejectedItem> rejected) {
}
