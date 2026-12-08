package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import java.util.List;
import java.util.UUID;

/**
 * Payload of HOLDS_EXPIRY_EXTENDED, the reply to HOLD_EXPIRY_EXTEND_REQUESTED.
 * @param correlationId eventId of the command
 * @param orderId Market order whose holds were extended
 * @param extendedHoldIds extended holds in identifier order; empty when none was PENDING
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record HoldsExpiryExtendedPayload(String correlationId, String orderId, List<UUID> extendedHoldIds) {

    /** Keeps an immutable copy of the list. */
    public HoldsExpiryExtendedPayload {
        extendedHoldIds = List.copyOf(extendedHoldIds);
    }
}
