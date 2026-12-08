package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;

/**
 * Handler of ITEM_CONFIRMED messages from Mercado. Registers the message once
 * and delegates the instance creation to the item service; a duplicate is
 * discarded without re-running the business logic.
 */
public interface ItemConfirmedHandler {

    /**
     * Processes one confirmed purchase idempotently.
     * @param eventId envelope event id
     * @param eventType envelope event type
     * @param sourceService envelope producer
     * @param confirmed confirmed purchase payload from Mercado
     */
    void handle(String eventId, String eventType, String sourceService, ItemConfirmed confirmed);
}
