package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// #440 y tpi-market#358: una compra directa encadena tres respuestas de
// Accounting y cada una esperaba la corrida siguiente del relay. Con esto la
// fila sale apenas confirma la transaccion que la escribio; el polling queda
// de respaldo para lo que no salga en ese primer intento.
// Existe solo con el scheduler prendido: con scheduling-enabled=false los
// tests disparan el relay a mano y uno en segundo plano competiria con ellos.
// Con relay-on-commit-enabled=false el relay vuelve a publicar solo por tiempo.
//
// Limite del orden por clave: el relay publica por id y supone que las filas
// de una clave confirman en orden de id, como pasa cuando se escriben con el
// lock de la cuenta tomado. No lo cumple una transaccion REQUIRES_NEW que
// escribe la misma clave que su exterior todavia abierta: la interior (id
// mayor) sale antes. Hoy ningun camino lo hace (revision de
// tpi-accounting#455); un REQUIRES_NEW nuevo que escriba el outbox no debe.
/**
 * Despierta al relay del outbox cuando confirma una transaccion que escribio
 * filas, en un hilo propio y en una traza propia: el listener o el pedido HTTP
 * no esperan al broker. Una transaccion revertida no lo despierta y varios
 * avisos juntos se resuelven en una corrida.
 */
@Component
@Slf4j
@ConditionalOnProperty(name = "accounting.messaging.scheduling-enabled", havingValue = "true",
        matchIfMissing = true)
@ConditionalOnProperty(name = "accounting.messaging.relay-on-commit-enabled", havingValue = "true",
        matchIfMissing = true)
public class OutboxRelayTrigger implements DisposableBean {

    /** Nombre del hilo y del span de cada corrida, sin ids. */
    public static final String THREAD_NAME = "outbox-relay-on-commit";

    /** Relay que se despierta. */
    private final OutboxRelay relay;

    /** Traza propia de cada corrida, como las del scheduler. */
    private final TracePropagation tracePropagation;

    /** Un solo hilo: las corridas nunca se pisan dentro de la instancia. */
    private final ExecutorService executor;

    /** Cuanto se espera, al apagar, que termine la corrida en marcha. */
    private final Duration shutdownWait;

    /** true si ya hay una corrida encolada que todavia no arranco. */
    private final AtomicBoolean queued = new AtomicBoolean();

    /**
     * Crea el disparador con su hilo propio.
     * @param outboxRelay relay que se despierta
     * @param tracing abre la traza de cada corrida
     * @param awaitTermination espera del apagado ordenado, la del scheduler,
     *        como texto ("20s"): no depende del conversor de Boot
     */
    @Autowired
    public OutboxRelayTrigger(OutboxRelay outboxRelay, TracePropagation tracing,
                              @Value("${spring.task.scheduling.shutdown.await-termination-period:20s}")
                              String awaitTermination) {
        this(outboxRelay, tracing, DurationStyle.detectAndParse(awaitTermination));
    }

    /**
     * Crea el disparador con su hilo propio.
     * @param outboxRelay relay que se despierta
     * @param tracing abre la traza de cada corrida
     * @param awaitTermination cuanto se espera, al apagar, la corrida en marcha
     */
    public OutboxRelayTrigger(OutboxRelay outboxRelay, TracePropagation tracing,
                              Duration awaitTermination) {
        this.relay = outboxRelay;
        this.tracePropagation = tracing;
        this.shutdownWait = awaitTermination;
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, THREAD_NAME);
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * Pide publicar cuando confirme la transaccion en curso: un aviso por
     * transaccion, aunque escriba varias filas. Una REQUIRES_NEW tiene el
     * suyo, porque Spring suspende los de la exterior. Sin transaccion no
     * hace nada: despertar antes del commit no veria la fila.
     */
    public void publishAfterCommit() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            // El outbox se escribe con MANDATORY: no deberia pasar. La fila,
            // si existe, la publica el polling.
            log.debug("Outbox escrito sin sincronizacion de transaccion; la fila sale por tiempo");
            return;
        }
        boolean registered = TransactionSynchronizationManager.getSynchronizations().stream()
                .anyMatch(WakeAfterCommit.class::isInstance);
        if (!registered) {
            TransactionSynchronizationManager.registerSynchronization(new WakeAfterCommit(this));
        }
    }

    /**
     * Encola una corrida del relay, salvo que ya haya una esperando: esa va a
     * ver tambien las filas de este aviso.
     */
    void wake() {
        if (!queued.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(this::run);
        } catch (RejectedExecutionException e) {
            // Apagando: las filas quedan pendientes y salen en el proximo arranque.
            queued.set(false);
            log.debug("Relay no despertado: el servicio se esta apagando");
        }
    }

    private void run() {
        // Antes de correr: un aviso que llega durante la corrida encola otra.
        queued.set(false);
        tracePropagation.newTrace(THREAD_NAME, () -> {
            try {
                relay.publishPending();
            } catch (RuntimeException e) {
                // La transaccion ya confirmo y las filas siguen pendientes:
                // las publica el polling.
                log.warn("La corrida del relay despues de un commit fallo; las filas salen en la "
                        + "proxima corrida por tiempo", e);
            }
        });
    }

    /**
     * Deja de aceptar avisos y espera la corrida en marcha, como el scheduler.
     */
    @Override
    public void destroy() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(shutdownWait.toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("La corrida del relay no termino en {}; se interrumpe", shutdownWait);
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            executor.shutdownNow();
        }
    }

    /** Aviso registrado en una transaccion: despierta al relay si confirma. */
    private static final class WakeAfterCommit implements TransactionSynchronization {

        /** Disparador que encola la corrida. */
        private final OutboxRelayTrigger trigger;

        /**
         * Crea el aviso de una transaccion.
         * @param relayTrigger disparador que encola la corrida
         */
        WakeAfterCommit(OutboxRelayTrigger relayTrigger) {
            this.trigger = relayTrigger;
        }

        @Override
        public void afterCommit() {
            trigger.wake();
        }
    }
}
