package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import org.springframework.security.access.AccessDeniedException;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationFailure;
import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.dtos.coins.CohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidCoinsReconciliationRequestException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsBalanceSnapshot;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Balance diagnostic. Each batch is read without locks (balances and ledger
 * sums, #528); an account that does not match is verified again with a lock,
 * in its own short transaction, and only that path alerts. TransactionTemplate
 * and not @Transactional: reconcileAccount is called on this, and that
 * self-invocation would skip an annotation-based proxy.
 */
@Service
@Slf4j
@ConditionalOnProperty(name = "app.coins.reconciliation.enabled", havingValue = "true", matchIfMissing = false)
public class BalanceReconciliationServiceImpl implements BalanceReconciliationService {

    /** Smallest accepted batch size. */
    public static final int MIN_BATCH_SIZE = 1;
    /** Largest accepted batch size, the same cap as Persona 1's account walk. */
    public static final int MAX_BATCH_SIZE = 500;

    /** Account identity and locking mirror of person 1. */
    private final CoinsAccountPort accountPort;
    /** Append-only ledger repository, used here only for its sum query. */
    private final CoinsLedgerRepository ledgerRepository;
    /** Explicit short transaction wrapper, one per account, never shared. */
    private final TransactionTemplate shortTransaction;
    /** Read of a whole batch, without locks: it only reads. */
    private final TransactionTemplate batchRead;
    /** Verified identity of the ADMIN who asks for a cohort report. */
    private final CoinsIdentityProvider identityProvider;
    /** Single writer of the accounting.audit line. */
    private final AuditLogger auditLogger;

    /**
     * Creates the service and its own per-account transaction template.
     * @param port account identity and locking mirror of person 1
     * @param repository append-only ledger repository
     * @param manager transaction manager, one short transaction per account
     * @param identity verified identity of the current request
     * @param audit writer of the audit line of an ADMIN report
     */
    public BalanceReconciliationServiceImpl(CoinsAccountPort port, CoinsLedgerRepository repository,
                                            PlatformTransactionManager manager,
                                            CoinsIdentityProvider identity, AuditLogger audit) {
        this.accountPort = port;
        this.ledgerRepository = repository;
        this.identityProvider = identity;
        this.auditLogger = audit;
        this.shortTransaction = new TransactionTemplate(manager);
        // READ COMMITTED, like the lives reconciliation: lockById reads the
        // account before its FOR UPDATE, and under REPEATABLE READ that read
        // would pin the ledger snapshot before waiting for the lock. Once the
        // lock is held nobody commits entries of the account.
        this.shortTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.batchRead = new TransactionTemplate(manager);
        this.batchRead.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.batchRead.setReadOnly(true);
    }

    /** {@inheritDoc} */
    @Override
    public AccountReconciliationResult reconcileAccount(UUID accountId) {
        AccountReconciliationResult result = shortTransaction.execute(status -> {
            CoinsAccountHandle account = accountPort.lockById(accountId);
            return compare(accountId, account.getStudentId(), account.getCourseCohortId(),
                    account.getTotalBalance(), ledgerRepository.sumAmountByAccount(accountId));
        });
        if (result != null && !result.isConsistent()) {
            logDiscrepancy(result);
        }
        return result;
    }

    /** {@inheritDoc} */
    @Override
    public CohortReconciliationReport reconcileCohort(String courseCohortId, int batchSize) {
        requireBatchSize(batchSize);
        List<AccountReconciliationResult> results = new ArrayList<>();
        List<AccountReconciliationFailure> failures = new ArrayList<>();
        UUID cursor = null;
        List<UUID> page;
        do {
            page = accountPort.findAccountIdsByCohort(courseCohortId, cursor, batchSize);
            for (AccountReconciliationResult result : reconcileBatch(page, failures::add)) {
                if (result != null) {
                    results.add(result);
                }
            }
            cursor = page.isEmpty() ? cursor : page.get(page.size() - 1);
        } while (page.size() == batchSize);
        return new CohortReconciliationReport(courseCohortId, results, failures, Instant.now());
    }

    /** {@inheritDoc} */
    @Override
    public CohortReconciliationReport requestCohortReport(String courseCohortId, int batchSize) {
        ActorIdentity actor = identityProvider.currentActor();
        // SEC-03: la ruta ya exige ADMIN (legacyRoles); el servicio lo vuelve a exigir,
        // porque el reporte muestra los saldos de toda una cohorte.
        if (!actor.roles().contains(PlatformRoles.ADMIN)) {
            throw new AccessDeniedException("Only an ADMIN can request a coins reconciliation report");
        }
        CohortReconciliationReport report = reconcileCohort(courseCohortId, batchSize);
        int mismatched = (int) report.results().stream().filter(result -> !result.isConsistent()).count();
        // Audited once the report is built: the result, not the intention. No
        // student or account ids and no amounts, only the totals.
        auditLogger.record(AuditEvent.of("COINS_RECONCILIATION_REQUESTED",
                        AuditActor.admin(actor.subjectId()), AuditResult.SUCCESS)
                .reference(courseCohortId)
                .detail("courseId", courseCohortId)
                .detail("batchSize", batchSize)
                .detail("reviewed", report.results().size() + report.failures().size())
                .detail("mismatched", mismatched)
                .detail("inconclusive", report.failures().size())
                .build());
        return report;
    }

    /** {@inheritDoc} */
    @Override
    public CoinsReconciliationRunSummary reconcileAll(int batchSize) {
        // Every account of every organization, on purpose (#590).
        return OrganizationContext.withoutOrganization(() -> reconcileEveryAccount(batchSize));
    }

    private CoinsReconciliationRunSummary reconcileEveryAccount(int batchSize) {
        requireBatchSize(batchSize);
        Instant startedAt = Instant.now();
        int consistent = 0;
        int discrepancies = 0;
        int inconclusive = 0;
        List<UUID> flagged = new ArrayList<>();
        UUID cursor = null;
        List<UUID> page;
        do {
            page = accountPort.findAccountIds(cursor, batchSize);
            // The run summary only counts failures: each one is already in the log.
            List<AccountReconciliationResult> batch = reconcileBatch(page, failure -> { });
            for (int index = 0; index < page.size(); index++) {
                AccountReconciliationResult result = batch.get(index);
                if (result == null) {
                    inconclusive++;
                    flagged.add(page.get(index));
                } else if (result.isConsistent()) {
                    consistent++;
                } else {
                    discrepancies++;
                    flagged.add(page.get(index));
                }
            }
            cursor = page.isEmpty() ? cursor : page.get(page.size() - 1);
        } while (page.size() == batchSize);
        return new CoinsReconciliationRunSummary(consistent + discrepancies + inconclusive, consistent,
                discrepancies, inconclusive, flagged, startedAt, Instant.now());
    }

    /**
     * Two reads without locks per batch (#528). What does not match, or is
     * missing, goes through reconcileAccount with a lock; if the batch read
     * fails, the whole batch goes one account at a time.
     * @param page accounts of the batch, in the order of the cursor
     * @param failures receives each account that could not be read
     * @return one result per account, in the same order; null for a failure
     */
    private List<AccountReconciliationResult> reconcileBatch(List<UUID> page,
                                                             Consumer<AccountReconciliationFailure> failures) {
        if (page.isEmpty()) {
            return List.of();
        }
        Optional<BatchRead> read = readBatch(page);
        List<AccountReconciliationResult> results = new ArrayList<>(page.size());
        for (UUID accountId : page) {
            results.add(read.map(batch -> batch.evaluate(accountId))
                    .filter(AccountReconciliationResult::isConsistent)
                    .orElseGet(() -> reconcileOrRecordFailure(accountId, failures)));
        }
        return results;
    }

    private Optional<BatchRead> readBatch(List<UUID> page) {
        try {
            return Optional.ofNullable(batchRead.execute(status -> new BatchRead(
                    accountPort.findBalanceSnapshots(page).stream()
                            .collect(Collectors.toMap(CoinsBalanceSnapshot::accountId, Function.identity())),
                    ledgerRepository.sumAmountByAccounts(page))));
        } catch (RuntimeException failure) {
            log.warn("Coins reconciliation batch read failed, reconciling {} accounts one by one: {}",
                    page.size(), failure.getMessage());
            return Optional.empty();
        }
    }

    private static AccountReconciliationResult compare(UUID accountId, String studentId, String courseCohortId,
                                                       BigDecimal observed, BigDecimal reconstructed) {
        return new AccountReconciliationResult(accountId, studentId, courseCohortId, observed, reconstructed,
                observed.subtract(reconstructed), Instant.now());
    }

    /**
     * The two reads of a batch, by account.
     * @param accounts stored balance of each account
     * @param sums ledger sum of each account; absent when it has no entries
     */
    private record BatchRead(Map<UUID, CoinsBalanceSnapshot> accounts, Map<UUID, BigDecimal> sums) {

        /**
         * Reconciles one account with what the batch read, without a lock.
         * @param accountId account of the batch
         * @return the result, or null when the account is not in the read
         */
        private AccountReconciliationResult evaluate(UUID accountId) {
            CoinsBalanceSnapshot account = accounts.get(accountId);
            if (account == null) {
                return null;
            }
            return compare(accountId, account.studentId(), account.courseCohortId(), account.totalBalance(),
                    sums.getOrDefault(accountId, BigDecimal.ZERO));
        }
    }

    // A failure is not a discrepancy: it is recorded apart (null result)
    // and never stops the batch.
    private AccountReconciliationResult reconcileOrRecordFailure(UUID accountId,
                                                                 Consumer<AccountReconciliationFailure> failures) {
        try {
            return reconcileAccount(accountId);
        } catch (RuntimeException failure) {
            log.warn("COINS_RECONCILIATION_INCONCLUSIVE account={} detail=\"Read failure: {}\"", accountId,
                    failure.getMessage());
            failures.accept(AccountReconciliationFailure.of(accountId, failure.getMessage()));
            return null;
        }
    }

    /**
     * Alert of the reconciliation: one WARN line with a fixed tag and both
     * balances, searchable by that tag. Nothing is corrected.
     * @param result non-consistent diagnostic of one account
     */
    private static void logDiscrepancy(AccountReconciliationResult result) {
        log.warn("COINS_RECONCILIATION_DISCREPANCY account={} student={} course={} totalBalance observed={} "
                        + "reconstructed={} difference={}",
                result.accountId(), result.studentId(), result.courseCohortId(), result.observedBalance(),
                result.reconstructedBalance(), result.difference());
    }

    private static void requireBatchSize(int batchSize) {
        if (batchSize < MIN_BATCH_SIZE || batchSize > MAX_BATCH_SIZE) {
            throw new InvalidCoinsReconciliationRequestException(
                    "batchSize must be between " + MIN_BATCH_SIZE + " and " + MAX_BATCH_SIZE,
                    FieldErrorDetail.outOfRange("batchSize", MIN_BATCH_SIZE, MAX_BATCH_SIZE));
        }
    }
}
