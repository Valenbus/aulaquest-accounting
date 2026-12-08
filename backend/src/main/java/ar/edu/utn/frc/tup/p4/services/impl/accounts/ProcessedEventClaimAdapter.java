package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * AccountEventClaimPort over the shared idempotency contract (processed_events).
 * The claim joins the caller's transaction: if the account change rolls back, so does the claim,
 * and the redelivered event is processed again instead of being lost as "already done".
 */
@Service
@RequiredArgsConstructor
public class ProcessedEventClaimAdapter implements AccountEventClaimPort {
    private final ProcessedEventRepository processedEvents;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean claim(String eventId, String eventType, String sourceService) {
        return processedEvents.registerIfAbsent(eventId, eventType, sourceService) == 1;
    }
}
