package ar.edu.utn.frc.tup.p4.services.accounts;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Metricas del ciclo de vida de las cuentas (alta, baja, reactivacion y
 * archivado), expuestas en /actuator/prometheus. Tags de pocos valores: nunca
 * studentId, accountId, enrollmentId ni eventId. Que mide y su consulta:
 * metrics.md, catalogo.
 */
@Component
public class AccountLifecycleMetrics {

    /** Cada evento de ciclo de vida procesado, por accion y resultado. */
    public static final String LIFECYCLE = "accounting.accounts.lifecycle";

    /** Cuentas que fallaron al archivarse, una por cuenta y por corrida (#511, COIN-04). */
    public static final String ARCHIVE_FAILURES = "accounting.accounts.archive.failures";

    /** Cohortes cuyo archivado seguia PENDING al terminar la ultima revision del supervisor. */
    public static final String ARCHIVE_PENDING_COHORTS = "accounting.accounts.archive.pending.cohorts";

    private static final Logger LOGGER = LoggerFactory.getLogger(AccountLifecycleMetrics.class);

    /** Que evento de Cursos se atendio. */
    public enum Action {
        /** STUDENT_ENROLLED: alta o reactivacion. */
        ENROLL(EnumSet.of(AccountLifecycleResult.CREATED, AccountLifecycleResult.REACTIVATED,
                AccountLifecycleResult.ALREADY_ACTIVE, AccountLifecycleResult.ALREADY_PROCESSED)),
        /** STUDENT_UNENROLLED: baja de una cuenta. */
        UNENROLL(EnumSet.of(AccountLifecycleResult.DEACTIVATED, AccountLifecycleResult.ALREADY_INACTIVE,
                AccountLifecycleResult.ALREADY_ARCHIVED, AccountLifecycleResult.ALREADY_PROCESSED)),
        /**
         * COURSE_COHORT_ARCHIVED: baja definitiva de cada cuenta de la cohorte.
         * Una cuenta ya archivada no se cuenta: cada reintento de la corrida
         * recorre otra vez toda la cohorte.
         */
        ARCHIVE(EnumSet.of(AccountLifecycleResult.ARCHIVED));

        /** Resultados que puede dar esta accion. */
        private final Set<AccountLifecycleResult> results;

        Action(Set<AccountLifecycleResult> possibleResults) {
            this.results = possibleResults;
        }
    }

    /** Registro de Micrometer de la aplicacion. */
    private final MeterRegistry registry;

    /** Valor del gauge de cohortes PENDING; lo actualiza el supervisor del archivado. */
    private final AtomicLong pendingArchiveCohorts = new AtomicLong();

    /**
     * Registra en 0 cada combinacion valida de accion y resultado, el contador
     * de fallas del archivado y el gauge de cohortes pendientes: sin la serie,
     * increase() no ve el primer evento de cada pod.
     * @param meterRegistry registro de Micrometer de la aplicacion
     */
    public AccountLifecycleMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (Action action : Action.values()) {
            for (AccountLifecycleResult result : action.results) {
                counter(action, result);
            }
        }
        archiveFailureCounter();
        Gauge.builder(ARCHIVE_PENDING_COHORTS, pendingArchiveCohorts, AtomicLong::get)
                .description("Cohorts whose archive was still PENDING after the last supervisor check")
                .register(registry);
    }

    /**
     * Cuenta una cuenta que fallo al archivarse. Cada corrida que la vuelve a
     * intentar suma otra vez, asi que una cuenta trabada mantiene la serie
     * subiendo y se puede alertar sobre ella. No lanza.
     */
    public void archiveFailed() {
        try {
            archiveFailureCounter().increment();
        } catch (RuntimeException failure) {
            LOGGER.error("Account archive failure could not be counted", failure);
        }
    }

    /**
     * Guarda cuantas cohortes siguen con el archivado PENDING.
     * @param cohorts cohortes que la ultima revision no pudo completar
     */
    public void pendingArchives(int cohorts) {
        pendingArchiveCohorts.set(cohorts);
    }

    private Counter archiveFailureCounter() {
        return Counter.builder(ARCHIVE_FAILURES)
                .description("Accounts that failed to archive, once per account and per run")
                .register(registry);
    }

    /**
     * Cuenta un evento de ciclo de vida, despues del commit si hay una
     * transaccion abierta: uno revertido (y reintentado) no suma. No lanza.
     * @param action el evento atendido
     * @param result como termino
     */
    public void processed(Action action, AccountLifecycleResult result) {
        Runnable count = () -> increment(action, result);
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    count.run();
                }
            });
            return;
        }
        count.run();
    }

    // Corre tambien dentro del afterCommit, con el dato ya confirmado: una falla
    // del registro no puede llegarle al llamador.
    private void increment(Action action, AccountLifecycleResult result) {
        try {
            counter(action, result).increment();
        } catch (RuntimeException failure) {
            LOGGER.error("Account lifecycle metric could not be counted", failure);
        }
    }

    private Counter counter(Action action, AccountLifecycleResult result) {
        return Counter.builder(LIFECYCLE)
                .description("Account lifecycle events by action and result")
                .tag("action", action.name().toLowerCase(Locale.ROOT))
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
