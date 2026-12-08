package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;

/**
 * Handles an {@code ITEM_REVOKE_REQUESTED} command from Market once, answering it with
 * ITEM_REVOKED or ITEM_REVOKE_FAILED.
 */
@SuppressWarnings("PMD.CommentSize")
public interface ItemRevokeRequestedHandler {

    /**
     * Applies the command and saves its answer; a redelivery resends the same answer.
     * @param eventId eventId of the envelope
     * @param eventType event type of the envelope
     * @param sourceService producer of the command
     * @param request payload of the command
     */
    void handle(String eventId, String eventType, String sourceService, ItemRevokeRequested request);
}
