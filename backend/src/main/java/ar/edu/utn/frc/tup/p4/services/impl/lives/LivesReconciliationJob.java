package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * LivesReconciliationJob del modelo (2.a): corre la conciliacion de vidas de
 * todas las cuentas fuera de los picos de uso. Solo diagnostica: cada cuenta
 * con diferencias queda en su propia linea de log y nunca se corrige nada.
 * El scheduler lo habilita MessagingSchedulingConfig; este job ademas necesita
 * sus dos flags, para no arrancar sin el servicio de conciliacion.
 */
@Component
@Slf4j
@ConditionalOnProperty(name = {"app.lives.reconciliation.enabled", "app.lives.reconciliation.job-enabled"},
        havingValue = "true", matchIfMissing = false)
public class LivesReconciliationJob {

    /** Clave de MDC del patron de log, igual que en TraceCorrelationFilter. */
    private static final String MDC_REQUEST_ID = "requestId";

    /** Conciliacion por cuenta, en transacciones cortas. */
    private final LivesReconciliationService reconciliation;
    /** Corridas, cuentas, duracion y ultima corrida. */
    private final LivesReconciliationMetrics metrics;
    /** Cuentas por lote. */
    private final int batchSize;

    /**
     * Crea el job; un lote fuera de rango impide que el servicio arranque.
     * @param service conciliacion de vidas
     * @param runMetrics metricas de cada corrida
     * @param accountsPerBatch cuentas por lote, entre 1 y 500, sin default
     * @throws IllegalArgumentException si el lote esta fuera de rango
     */
    public LivesReconciliationJob(LivesReconciliationService service, LivesReconciliationMetrics runMetrics,
                                  @Value("${app.lives.reconciliation.batch-size}") int accountsPerBatch) {
        if (accountsPerBatch < LivesReconciliationServiceImpl.MIN_BATCH_SIZE
                || accountsPerBatch > LivesReconciliationServiceImpl.MAX_BATCH_SIZE) {
            throw new IllegalArgumentException("app.lives.reconciliation.batch-size must be between "
                    + LivesReconciliationServiceImpl.MIN_BATCH_SIZE + " and "
                    + LivesReconciliationServiceImpl.MAX_BATCH_SIZE + ": " + accountsPerBatch);
        }
        this.reconciliation = service;
        this.metrics = runMetrics;
        this.batchSize = accountsPerBatch;
    }

    /**
     * Recorre todas las cuentas. Sin request HTTP no hay traceparent: la corrida
     * lleva su propio requestId para poder juntar sus lineas de log.
     * @return resumen de la corrida
     */
    @Scheduled(cron = "${app.lives.reconciliation.cron}", zone = "UTC")
    public LivesReconciliationRunSummary run() {
        MDC.put(MDC_REQUEST_ID, "lives-reconciliation-" + UUID.randomUUID());
        try {
            LivesReconciliationRunSummary summary = reconcileCountingFailure();
            metrics.runCompleted(summary);
            log.info("Lives reconciliation finished: {} accounts, {} consistent, {} discrepancies, {} inconclusive",
                    summary.checkedAccounts(), summary.consistentAccounts(), summary.discrepancyAccounts(),
                    summary.inconclusiveAccounts());
            return summary;
        } finally {
            MDC.remove(MDC_REQUEST_ID);
        }
    }

    // Solo la conciliacion decide "fallo", nunca un error de las metricas.
    private LivesReconciliationRunSummary reconcileCountingFailure() {
        try {
            return reconciliation.reconcileAll(batchSize);
        } catch (RuntimeException | Error failure) {
            metrics.runFailed();
            throw failure;
        }
    }
}
