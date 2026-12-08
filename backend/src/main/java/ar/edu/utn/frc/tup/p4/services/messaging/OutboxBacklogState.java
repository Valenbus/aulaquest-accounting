package ar.edu.utn.frc.tup.p4.services.messaging;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Ultima lectura buena del backlog del outbox. La escribe
 * OutboxBacklogMetricsJob y la lee OutboxHealthIndicator, asi el health no
 * consulta la base en cada pedido: Eureka y la plataforma lo piden seguido.
 */
@Component
@NoArgsConstructor
public class OutboxBacklogState {

    /** Ultima lectura; null hasta la primera corrida buena del job. */
    private final AtomicReference<OutboxBacklogReading> latestReading = new AtomicReference<>();

    /**
     * Guarda una lectura nueva, reemplazando la anterior.
     * @param reading lectura del job
     */
    public void record(OutboxBacklogReading reading) {
        latestReading.set(reading);
    }

    /**
     * Devuelve la ultima lectura buena.
     * @return la lectura, o vacio si el job todavia no corrio bien ninguna vez
     */
    public Optional<OutboxBacklogReading> latest() {
        return Optional.ofNullable(latestReading.get());
    }
}
