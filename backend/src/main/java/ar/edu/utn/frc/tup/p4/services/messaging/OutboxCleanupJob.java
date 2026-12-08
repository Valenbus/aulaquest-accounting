package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import java.time.Duration;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// En tandas cortas y en READ COMMITTED (B19): un solo DELETE en REPEATABLE READ
// dejaba bloqueadas, mientras duraba, las filas pendientes que recorria (el relay
// no podia marcarlas publicadas) y el hueco donde entran las filas nuevas (casi
// toda escritura de negocio pasa por el outbox). En READ COMMITTED solo quedan
// bloqueadas las filas que se borran, y cada tanda suelta sus locks al confirmar.
/**
 * Borra del outbox las filas ya publicadas hace mas de N dias.
 * Sin esto la tabla crece sin techo. Borrar aca no viola la inmutabilidad
 * del sistema: el registro permanente son los ledgers, el outbox es un
 * buzon de salida transitorio. Es la unica tabla con borrado fisico, y
 * processed_events no se toca: esa es la memoria de que mensajes se vieron.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxCleanupJob {

    /** Acceso Spring Data a la tabla de outbox. */
    private final JpaOutboxEventRepository outboxRepository;

    /** Parametros del job. */
    private final MessagingProperties properties;

    /** Abre la transaccion de cada tanda. */
    private final PlatformTransactionManager transactionManager;

    /** Cuenta cada corrida por resultado (JOB-01). */
    private final MessagingMetrics metrics;

    /**
     * Borra las filas publicadas antes del umbral de retencion, tanda por tanda.
     * Nunca borra una fila pendiente, sin importar su antiguedad: seria
     * perder un evento que todavia nadie publico. Si una tanda falla, lo ya
     * borrado queda borrado y la corrida siguiente sigue desde ahi.
     * @return cantidad de filas borradas
     */
    @Scheduled(cron = "${accounting.messaging.cleanup-cron:0 0 3 * * *}", zone = "UTC")
    public int deleteOldPublishedEvents() {
        // Un solo umbral para toda la corrida: una tanda lenta no corre el corte.
        Instant threshold = Instant.now().minus(Duration.ofDays(properties.getCleanupRetentionDays()));
        int batchSize = properties.getCleanupBatchSize();
        TransactionTemplate batch = new TransactionTemplate(transactionManager);
        batch.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        int deleted = 0;
        int batches = 0;
        int last;
        try {
            do {
                Integer rows = batch.execute(status -> outboxRepository.deletePublishedBefore(threshold, batchSize));
                last = rows == null ? 0 : rows;
                deleted += last;
                batches++;
            } while (last == batchSize);
        } catch (RuntimeException failure) {
            // Sigue subiendo: el scheduler la loguea con su stack. Lo ya
            // borrado queda borrado.
            metrics.outboxCleanup(MessagingMetrics.CleanupResult.FAILED);
            throw failure;
        }
        metrics.outboxCleanup(MessagingMetrics.CleanupResult.COMPLETED);
        if (deleted > 0) {
            log.info("Limpieza de outbox: {} filas publicadas antes de {} borradas en {} tandas", deleted, threshold,
                    batches);
        }
        return deleted;
    }
}
