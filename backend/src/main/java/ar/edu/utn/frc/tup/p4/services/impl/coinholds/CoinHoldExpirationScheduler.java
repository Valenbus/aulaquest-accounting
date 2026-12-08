package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.services.jobs.FailedIdParking;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationRun;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationService;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Releases the PENDING coin holds whose TTL passed.
 * Reads a bounded batch of ids in a short transaction, then expires each
 * hold in its own transaction: a failure is logged and retried on the next
 * run without stopping the rest of the batch. Failed holds are listed first
 * again, so a full batch of failures hides the other expired holds and logs
 * a WARN; a shorter batch hides none.
 */
@Slf4j
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class CoinHoldExpirationScheduler {

    /** How long an id that failed waits before it is listed again. */
    static final Duration RETRY_FAILED_AFTER = Duration.ofMinutes(15);

    /** MDC key of the log pattern, as in TraceCorrelationFilter. */
    private static final String MDC_REQUEST_ID = "requestId";

    /** Opens the listing transaction and one transaction per hold. */
    private final TransactionTemplate transaction;
    /** Expires one hold with the account-first lock order. */
    private final CoinHoldExpirationService coinHolds;
    /** Lists the expired PENDING holds. */
    private final CoinHoldRepository holds;
    /** UTC time source of the expiration cut. */
    private final Clock clock;
    /** Holds per run. */
    private final int batchSize;
    /** Ids that failed lately, set aside so they do not take every batch (SCALE-09). */
    private final FailedIdParking parking = new FailedIdParking(RETRY_FAILED_AFTER);
    /** Runs and listed holds of the job. */
    private final CoinHoldMetrics metrics;

    /**
     * Wires the collaborators.
     * @param transactionTemplate template that opens a new transaction per call
     * @param expirationService expiration of one coin hold
     * @param holdRepository coin_holds persistence
     * @param time UTC time source
     * @param holdsPerRun holds per run, greater than zero
     * @param holdMetrics coin hold metrics
     */
    public CoinHoldExpirationScheduler(TransactionTemplate transactionTemplate,
                                       CoinHoldExpirationService expirationService,
                                       CoinHoldRepository holdRepository, Clock time, int holdsPerRun,
                                       CoinHoldMetrics holdMetrics) {
        if (holdsPerRun <= 0) {
            throw new IllegalArgumentException("app.holds.expiration-batch-size must be greater than zero");
        }
        this.transaction = Objects.requireNonNull(transactionTemplate, "transaction");
        this.coinHolds = Objects.requireNonNull(expirationService, "coinHolds");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.clock = Objects.requireNonNull(time, "clock");
        this.batchSize = holdsPerRun;
        this.metrics = Objects.requireNonNull(holdMetrics, "metrics");
    }

    /**
     * One run of the job. Without an HTTP request there is no traceparent,
     * so the run carries its own requestId to group its log lines.
     * @return how many holds it listed, expired and failed
     */
    @Scheduled(fixedDelayString = "${app.holds.expiration-delay:45000}")
    public CoinHoldExpirationRun expireDueHolds() {
        MDC.put(MDC_REQUEST_ID, "coin-hold-expiration-" + UUID.randomUUID());
        try {
            CoinHoldExpirationRun run = expireBatch();
            metrics.runCompleted(run);
            return run;
        } catch (RuntimeException failure) {
            metrics.runFailed();
            throw failure;
        } finally {
            MDC.remove(MDC_REQUEST_ID);
        }
    }

    // Each hold commits in its own transaction before the run is counted.
    private CoinHoldExpirationRun expireBatch() {
        Instant now = clock.instant();
        // SCALE-09: sin los que fallaron hace poco, asi no ocupan el lote de cada corrida.
        List<UUID> due = parking.nextBatch(
                limit -> transaction.execute(status -> holds.findExpiredPendingIds(now, limit)), batchSize, now);
        int expired = 0;
        int failed = 0;
        for (UUID holdId : due) {
            try {
                if (Boolean.TRUE.equals(transaction.execute(status -> coinHolds.expireHold(holdId)))) {
                    expired++;
                }
                parking.succeeded(holdId);
            } catch (RuntimeException failure) {
                failed++;
                FailedIdParking.Outcome outcome = parking.failed(holdId, now, failure);
                log.error("Coin hold {} could not expire; it stays PENDING, {}", holdId, parking.nextTry(outcome),
                        failure);
            }
        }
        if (!due.isEmpty()) {
            log.info("Coin hold expiration: {} due, {} expired, {} failed", due.size(), expired, failed);
        }
        if (failed == batchSize) {
            // Revision de #544: no dice que se apartan; cada linea de arriba dice que paso con cada uno.
            log.warn("Coin hold expiration batch saturated: all {} listed holds failed ({} set aside now, up to {})",
                    batchSize, parking.size(), FailedIdParking.MAX_PARKED);
        }
        return new CoinHoldExpirationRun(due.size(), expired, failed);
    }
}
