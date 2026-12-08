package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * One instance of the selection that could not be equipped, with its reason.
 * The HTTP twin of {@link RejectedItem}, which stays in camelCase because it
 * travels in a Kafka payload.
 * @param itemInstanceId identifier of the rejected instance
 * @param reason why it was rejected; kept as it is for the current clients
 * @param code the code of the reason, the one the front translates
 */
public record RejectedItemView(@JsonProperty("item_instance_id") UUID itemInstanceId,
                               ItemRejectionReason reason,
                               AccountingResultCode code) {

    /**
     * The view of one rejected item, with the code of its reason.
     * @param itemInstanceId identifier of the rejected instance
     * @param reason why it was rejected
     * @return the view
     */
    public static RejectedItemView of(UUID itemInstanceId, ItemRejectionReason reason) {
        return new RejectedItemView(itemInstanceId, reason, reason.code());
    }
}
