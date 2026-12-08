package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemRevocationService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemRevokeRequestedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Idempotent handler of the revocation command, over the command reply processor: it registers
 * the command once and saves the answer as the reply; a duplicate resends that answer with its
 * eventId instead of running the revocation again.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ItemRevokeRequestedHandlerImpl implements ItemRevokeRequestedHandler {

    /** Transactions, idempotency and replies of the commands. */
    private final CommandReplyProcessor commandReplies;
    /** The revocation itself. */
    private final ItemRevocationService revocation;

    /**
     * {@inheritDoc}
     * <p>The processor opens the transaction, so the caller must not have one.
     */
    @Override
    public void handle(String eventId, String eventType, String sourceService, ItemRevokeRequested request) {
        commandReplies.process(new InboundCommand(eventId, eventType, sourceService),
                () -> revocation.revoke(eventId, sourceService, request));
    }

}
