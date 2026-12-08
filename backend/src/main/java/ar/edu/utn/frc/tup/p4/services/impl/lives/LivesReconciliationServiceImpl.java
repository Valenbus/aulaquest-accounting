package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.dtos.AccountingResultCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesCohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesReconciliationRequestException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerSums;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Conciliacion de vidas, espejo de la de monedas. Una transaccion corta por
 * cuenta en READ COMMITTED: lockById lee la cuenta sin lock antes del FOR UPDATE,
 * y en REPEATABLE READ esa lectura fijaria la foto de las sumas antes de esperar
 * el lock. Con el lock tomado nadie confirma asientos de la cuenta: misma foto.
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "app.lives.reconciliation.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class LivesReconciliationServiceImpl implements LivesReconciliationService {

    /** Lote minimo de cuentas. */
    public static final int MIN_BATCH_SIZE = 1;
    /** Lote maximo de cuentas, el mismo tope que el recorrido de Persona 1. */
    public static final int MAX_BATCH_SIZE = 500;

    /** Acceso a cuentas de Persona 1: lock y recorrido por cohorte. */
    private final AccountAccessService accountAccessService;
    /** Ledger de vidas, solo para sus consultas de suma. */
    private final LivesLedgerRepository ledgerRepository;
    /** Transaccion corta por cuenta, nunca compartida entre cuentas. */
    private final TransactionTemplate shortTransaction;
    /** Lectura de un lote entero, sin lock: solo lee. */
    private final TransactionTemplate batchRead;
    /** Cuenta cada alerta en accounting.lives.reconciliation.discrepancies. */
    private final LivesReconciliationMetrics metrics;
    /** Identidad del ADMIN que pide el reporte, la misma del historial. */
    private final AccountIdentityProvider identityProvider;
    /** Linea LIVES_RECONCILIATION_REQUESTED del reporte del ADMIN. */
    private final AuditLogger auditLogger;

    /**
     * Crea el servicio con su propia plantilla de transaccion por cuenta.
     * @param accounts acceso a cuentas de Persona 1
     * @param repository ledger de vidas
     * @param manager administrador de transacciones de la plataforma
     * @param reconciliationMetrics contador de las alertas
     * @param identity identidad verificada del ADMIN, para la auditoria del reporte
     * @param audit auditoria comun (S3)
     */
    public LivesReconciliationServiceImpl(AccountAccessService accounts, LivesLedgerRepository repository,
                                          PlatformTransactionManager manager,
                                          LivesReconciliationMetrics reconciliationMetrics,
                                          AccountIdentityProvider identity, AuditLogger audit) {
        this.accountAccessService = accounts;
        this.ledgerRepository = repository;
        this.metrics = reconciliationMetrics;
        this.identityProvider = identity;
        this.auditLogger = audit;
        this.shortTransaction = new TransactionTemplate(manager);
        this.shortTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.batchRead = new TransactionTemplate(manager);
        this.batchRead.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.batchRead.setReadOnly(true);
    }

    /** {@inheritDoc} */
    @Override
    public LivesReconciliationResult reconcileAccount(UUID accountId) {
        LivesReconciliationResult result = shortTransaction.execute(status -> {
            StudentAccount account = accountAccessService.lockById(accountId);
            int observedLives = account.getCurrentLives();
            int observedLost = account.getTotalLivesLost();
            long reconstructedLives = ledgerRepository.sumQuantity(accountId);
            long reconstructedLost = ledgerRepository.sumNetLivesLost(accountId);
            boolean initialized = ledgerRepository.existsInitialCredit(accountId);
            return evaluate(accountId, account.getKey(), observedLives, reconstructedLives, observedLost,
                    reconstructedLost, initialized);
        });
        if (result != null && result.status() != LivesReconciliationStatus.CONSISTENT) {
            logAlert(result);
        }
        return result;
    }

    /** {@inheritDoc} */
    @Override
    public LivesCohortReconciliationReport reconcileCohort(String courseCohortId, int batchSize) {
        requireBatchSize(batchSize);
        List<LivesReconciliationResult> results = new ArrayList<>();
        UUID cursor = null;
        List<UUID> page;
        do {
            page = accountAccessService.findAccountIdsByCohort(courseCohortId, cursor, batchSize);
            results.addAll(reconcileBatch(page));
            cursor = page.isEmpty() ? cursor : page.get(page.size() - 1);
        } while (page.size() == batchSize);
        return new LivesCohortReconciliationReport(courseCohortId, results, Instant.now());
    }

    /** {@inheritDoc} */
    @Override
    public LivesCohortReconciliationReport requestCohortReport(String courseCohortId, int batchSize) {
        // SEC-03: la ruta ya exige ADMIN (legacyRoles); el servicio lo vuelve a exigir.
        AuthenticatedActor actor = identityProvider.currentActor();
        if (!actor.roles().contains(PlatformRoles.ADMIN)) {
            throw new AccountAccessDeniedException(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
        String adminId = actor.subjectId();
        LivesCohortReconciliationReport report = reconcileCohort(courseCohortId, batchSize);
        // Con el reporte armado: el resultado, no la intencion. Solo totales.
        auditLogger.record(AuditEvent.of("LIVES_RECONCILIATION_REQUESTED", AuditActor.admin(adminId),
                        AuditResult.SUCCESS)
                .reference(courseCohortId)
                .detail("batchSize", batchSize)
                .detail("accounts", report.results().size())
                .detail("discrepancies", count(report, LivesReconciliationStatus.DISCREPANCY))
                .detail("inconclusive", count(report, LivesReconciliationStatus.INCONCLUSIVE))
                .build());
        return report;
    }

    private static long count(LivesCohortReconciliationReport report, LivesReconciliationStatus status) {
        return report.results().stream().filter(result -> result.status() == status).count();
    }

    /** {@inheritDoc} */
    @Override
    public LivesReconciliationRunSummary reconcileAll(int batchSize) {
        // Every account of every organization, on purpose (#590).
        return OrganizationContext.withoutOrganization(() -> reconcileEveryAccount(batchSize));
    }

    private LivesReconciliationRunSummary reconcileEveryAccount(int batchSize) {
        requireBatchSize(batchSize);
        Instant startedAt = Instant.now();
        Map<LivesReconciliationStatus, Integer> counts = new EnumMap<>(LivesReconciliationStatus.class);
        List<UUID> flagged = new ArrayList<>();
        UUID cursor = null;
        List<UUID> page;
        do {
            page = accountAccessService.findAccountIds(cursor, batchSize);
            for (LivesReconciliationResult result : reconcileBatch(page)) {
                counts.merge(result.status(), 1, Integer::sum);
                if (result.status() != LivesReconciliationStatus.CONSISTENT) {
                    flagged.add(result.accountId());
                }
            }
            cursor = page.isEmpty() ? cursor : page.get(page.size() - 1);
        } while (page.size() == batchSize);
        int consistent = counts.getOrDefault(LivesReconciliationStatus.CONSISTENT, 0);
        int discrepancies = counts.getOrDefault(LivesReconciliationStatus.DISCREPANCY, 0);
        int inconclusive = counts.getOrDefault(LivesReconciliationStatus.INCONCLUSIVE, 0);
        return new LivesReconciliationRunSummary(consistent + discrepancies + inconclusive, consistent,
                discrepancies, inconclusive, flagged, startedAt, Instant.now());
    }

    /**
     * Concilia un lote con dos lecturas sin lock (los contadores de las cuentas y las
     * sumas del ledger) en vez de una transaccion con lock por cuenta. Toda cuenta que
     * no da CONSISTENT, o que falta en esa lectura, se vuelve a conciliar con
     * reconcileAccount, con lock: solo ese camino alerta, asi que una escritura que cae
     * entre las dos lecturas nunca termina en un WARN falso. Si la lectura del lote
     * falla, el lote entero sigue por cuenta, como antes.
     * @param page cuentas del lote, en el orden del cursor
     * @return un resultado por cuenta, en el mismo orden
     */
    private List<LivesReconciliationResult> reconcileBatch(List<UUID> page) {
        if (page.isEmpty()) {
            return List.of();
        }
        Optional<BatchRead> read = readBatch(page);
        List<LivesReconciliationResult> results = new ArrayList<>(page.size());
        for (UUID accountId : page) {
            results.add(read.map(batch -> batch.evaluate(accountId))
                    .filter(fast -> fast.status() == LivesReconciliationStatus.CONSISTENT)
                    .orElseGet(() -> reconcileOrReportFailure(accountId)));
        }
        return results;
    }

    private Optional<BatchRead> readBatch(List<UUID> page) {
        try {
            return Optional.ofNullable(batchRead.execute(status -> new BatchRead(
                    accountAccessService.findReconciliationSnapshots(page).stream()
                            .collect(Collectors.toMap(AccountReconciliationSnapshot::accountId, Function.identity())),
                    ledgerRepository.reconciliationSums(page))));
        } catch (RuntimeException failure) {
            log.warn("Lives reconciliation batch read failed, reconciling {} accounts one by one: {}", page.size(),
                    failure.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Las dos lecturas de un lote, por cuenta.
     * @param accounts contadores guardados de cada cuenta
     * @param sums lo que reconstruye el ledger de cada cuenta
     */
    private record BatchRead(Map<UUID, AccountReconciliationSnapshot> accounts, Map<UUID, LivesLedgerSums> sums) {

        /**
         * Concilia una cuenta con lo leido del lote, sin lock.
         * @param accountId cuenta del lote
         * @return el resultado, o null si la cuenta no esta en la lectura
         */
        private LivesReconciliationResult evaluate(UUID accountId) {
            AccountReconciliationSnapshot account = accounts.get(accountId);
            if (account == null) {
                return null;
            }
            LivesLedgerSums ledger = sums.getOrDefault(accountId, LivesLedgerSums.EMPTY);
            return LivesReconciliationServiceImpl.evaluate(accountId, account.key(), account.currentLives(),
                    ledger.lives(), account.totalLivesLost(), ledger.netLivesLost(), ledger.initialized());
        }
    }

    private LivesReconciliationResult reconcileOrReportFailure(UUID accountId) {
        try {
            return reconcileAccount(accountId);
        } catch (RuntimeException failure) {
            // Un fallo no es una discrepancia: el diagnostico queda no concluyente.
            LivesReconciliationResult result = new LivesReconciliationResult(accountId, null, null, null, null,
                    null, null, LivesReconciliationStatus.INCONCLUSIVE, "Read failure: " + failure.getMessage(),
                    AccountingResultCode.ACCOUNTING_RECONCILIATION_FAILED, Instant.now());
            logAlert(result);
            return result;
        }
    }

    private static LivesReconciliationResult evaluate(UUID accountId, AccountKey key, int observedLives,
                                                      long reconstructedLives, int observedLost,
                                                      long reconstructedLost, boolean initialized) {
        LivesReconciliationStatus status;
        String detail = null;
        if (!initialized) {
            // Sin INITIAL_CREDIT la base de la suma no es cero: no se inventa una diferencia.
            status = LivesReconciliationStatus.INCONCLUSIVE;
            detail = "Account has no INITIAL_CREDIT entry: incomplete history";
        } else if (observedLives == reconstructedLives && observedLost == reconstructedLost) {
            status = LivesReconciliationStatus.CONSISTENT;
        } else {
            status = LivesReconciliationStatus.DISCREPANCY;
            detail = observedLives == reconstructedLives ? "totalLivesLost differs"
                    : observedLost == reconstructedLost ? "currentLives differs"
                    : "currentLives and totalLivesLost differ";
        }
        return new LivesReconciliationResult(accountId, key.studentId(), key.courseCohortId(), observedLives,
                reconstructedLives, observedLost, reconstructedLost, status, detail, null, Instant.now());
    }

    /**
     * Alerta de la conciliacion: una linea WARN de formato fijo con los dos
     * valores de cada contador, que se busca por su etiqueta, y que suma en
     * accounting.lives.reconciliation.discrepancies. No corrige nada.
     * @param result diagnostico no consistente de una cuenta
     */
    private void logAlert(LivesReconciliationResult result) {
        metrics.alert(result.status());
        log.warn("LIVES_RECONCILIATION_{} account={} student={} course={} currentLives observed={} "
                        + "reconstructed={} totalLivesLost observed={} reconstructed={} detail=\"{}\"",
                result.status(), result.accountId(), result.studentId(), result.courseCohortId(),
                result.observedCurrentLives(), result.reconstructedCurrentLives(), result.observedTotalLivesLost(),
                result.reconstructedTotalLivesLost(), result.detail());
    }

    private static void requireBatchSize(int batchSize) {
        if (batchSize < MIN_BATCH_SIZE || batchSize > MAX_BATCH_SIZE) {
            throw new InvalidLivesReconciliationRequestException(
                    "batchSize must be between " + MIN_BATCH_SIZE + " and " + MAX_BATCH_SIZE,
                    FieldErrorDetail.outOfRange("batchSize", MIN_BATCH_SIZE, MAX_BATCH_SIZE));
        }
    }
}
