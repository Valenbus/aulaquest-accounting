package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;

/**
 * Handler of ITEM_EQUIP_REQUESTED and ITEM_UNEQUIP_REQUESTED commands from
 * Roadmap. Registers the command once, delegates to the transaction service
 * and saves the result event as the reply; a duplicate resends that reply,
 * with its eventId, instead of re-running the business logic.
 */
public interface ItemEquipRequestedHandler {

    /**
     * Processes one equip or unequip command idempotently.
     * @param eventId envelope event id
     * @param eventType envelope event type
     * @param sourceService envelope producer
     * @param request equip/unequip command payload from Roadmap
     * @param equip true to equip, false to unequip
     */
    void handle(String eventId, String eventType, String sourceService, ItemEquipRequested request,
                boolean equip);
}
