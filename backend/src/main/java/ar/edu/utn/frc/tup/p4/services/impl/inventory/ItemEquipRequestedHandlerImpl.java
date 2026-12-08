package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Idempotent handler of equip/unequip commands, over persona 8's
 * CommandReplyProcessor: it registers the command once and saves the result
 * event as the reply; a duplicate resends that reply with its eventId instead
 * of re-running the business logic. Equip has no business rejection: each
 * item that cannot transition is reported inside the result.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
public class ItemEquipRequestedHandlerImpl implements ItemEquipRequestedHandler {

    /** Transactions, idempotency and replies of the commands (persona 8). */
    private final CommandReplyProcessor commandReplies;
    /** Equip/unequip transaction service. */
    private final InventoryItemTransactionService transactionService;

    /**
     * {@inheritDoc}
     * <p>The processor opens the transaction, so the caller must not have one:
     * nothing upstream (Kafka listener, common dispatcher) opens one.
     */
    @Override
    public void handle(String eventId, String eventType, String sourceService, ItemEquipRequested request,
                       boolean equip) {
        commandReplies.process(new InboundCommand(eventId, eventType, sourceService), () -> {
            EquipResult result = equip ? transactionService.equipItems(eventId, request)
                    : transactionService.unequipItems(eventId, request);
            return result.reply();
        });
    }

}
