package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;

/**
 * Takes back the item of an order whose purchase was not completed. It runs inside the
 * transaction of the caller (the command reply processor) and returns the answer for Market.
 */
@SuppressWarnings("PMD.CommentSize")
public interface ItemRevocationService {

    /**
     * Revokes the item that an order credited to a student.
     * <ul>
     *   <li>An AVAILABLE or EQUIPPED item becomes REVOKED: ITEM_REVOKED with one item.</li>
     *   <li>No item (it never arrived), an already REVOKED one, or no account: ITEM_REVOKED
     *   with zero items. When the item did not arrive the order is recorded, so an
     *   ITEM_CONFIRMED that comes later is not credited.</li>
     *   <li>A RESERVED or CONSUMED item is in use and stays: ITEM_REVOKE_FAILED.</li>
     * </ul>
     * @param eventId eventId of the ITEM_REVOKE_REQUESTED envelope
     * @param producer service that sent the command, the actor of the audit line
     * @param request payload of the command
     * @return the answer to write to the outbox in the same transaction
     */
    OutboxMessage revoke(String eventId, String producer, ItemRevokeRequested request);
}
