package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Messaging collaborators that register a coins reversal request and
 * publish its reply. It also keeps
 * the handler's constructor within Checkstyle's ParameterNumber (7).
 * @param idempotency idempotency mirror of person 8
 * @param outbox outbox of the coins domain
 */
@Component
@ConditionalOnProperty(name = "app.coins.reversal-handler.enabled", havingValue = "true", matchIfMissing = false)
public record CoinReversalReplyChannel(ProcessedEventRepository idempotency, OutboxEventPort outbox) {

    /** Rejects a missing collaborator. */
    public CoinReversalReplyChannel {
        Objects.requireNonNull(idempotency, "idempotency");
        Objects.requireNonNull(outbox, "outbox");
    }
}
