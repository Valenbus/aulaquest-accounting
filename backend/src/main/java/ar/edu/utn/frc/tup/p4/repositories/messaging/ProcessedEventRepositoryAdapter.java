package ar.edu.utn.frc.tup.p4.repositories.messaging;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implementacion por defecto del contrato de idempotencia.
 * Solo adapta el contrato publicado a las sentencias nativas.
 * Todo metodo declara MANDATORY: llamarlo fuera de una transaccion falla,
 * en vez de commitear el registro aparte del cambio de negocio que protege.
 */
@Repository
@RequiredArgsConstructor
public class ProcessedEventRepositoryAdapter implements ProcessedEventRepository {

    /** Acceso Spring Data con las sentencias nativas. */
    private final JpaProcessedEventRepository jpaRepository;

    /** Cuenta los mensajes repetidos de todos los consumidores, sin tocarlos. */
    private final MessagingMetrics metrics;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int registerIfAbsent(String eventId, String eventType, String sourceService) {
        int registered = jpaRepository.registerIfAbsent(OrganizationContext.require(), eventId, eventType,
                sourceService);
        if (registered == 0) {
            metrics.duplicate(eventType);
        }
        return registered;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int saveResultPayload(String eventId, String resultPayload) {
        return jpaRepository.saveResultPayload(OrganizationContext.require(), eventId, resultPayload);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY, readOnly = true)
    public Optional<String> findResultPayload(String eventId) {
        return jpaRepository.findResultPayload(OrganizationContext.require(), eventId);
    }
}
