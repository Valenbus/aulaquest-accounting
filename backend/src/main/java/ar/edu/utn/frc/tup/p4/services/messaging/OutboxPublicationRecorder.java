package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import java.time.Instant;
import java.util.Collection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Anota en la base que filas del outbox ya se publicaron.
 * Vive aparte del relay a proposito: marcar tiene que ocurrir en su propia
 * transaccion, una por tanda confirmada, y una llamada a un metodo del mismo
 * bean no pasaria por el proxy de Spring, asi que la anotacion quedaria sin
 * efecto.
 */
@Component
@RequiredArgsConstructor
public class OutboxPublicationRecorder {

    /** Acceso Spring Data a la tabla de outbox. */
    private final JpaOutboxEventRepository outboxRepository;

    /**
     * Marca las filas como publicadas en una transaccion propia y corta.
     * @param ids filas que el broker confirmo, nunca vacia
     * @param publishedAt instante en que el broker confirmo
     * @return cuantas marco: las que ya estaban marcadas no cuentan
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int markPublished(Collection<Long> ids, Instant publishedAt) {
        return outboxRepository.markPublished(ids, publishedAt);
    }
}
