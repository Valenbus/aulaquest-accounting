package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.services.jobs.FailedIdParking;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryExpirationRun;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryExpirationService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Ends the time based items that nobody reserved and whose time passed (#447).
 * Reads a bounded batch of ids in a short transaction, then expires each item in its
 * own transaction: a failure is logged and retried on the next run without stopping
 * the rest. Failed items are listed first again, so a full batch of failures hides the
 * other ended items and logs a WARN; a shorter batch hides none. A RESERVED item is not
 * listed: the closure of its attempt ends it, or its release puts it back in a row
 * where this job takes it on a later run.
 */
@Slf4j
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class InventoryExpirationScheduler {

    /** How long an id that failed waits before it is listed again. */
    static final Duration RETRY_FAILED_AFTER = Duration.ofMinutes(15);

    /** Opens the listing transaction and one transaction per item. */
    private final TransactionTemplate transaction;
    /** Expires one item with the account-first lock order. */
    private final InventoryExpirationService expiration;
    /** Lists the ended items. */
    private final InventoryItemRepository items;
    /** UTC time source of the cut. */
    private final Clock clock;
    /** Items per run. */
    private final int batchSize;
    /** Ids that failed lately, set aside so they do not take every batch (SCALE-09). */
    private final FailedIdParking parking = new FailedIdParking(RETRY_FAILED_AFTER);
    /** Runs and listed items of the job. */
    private final InventoryMetrics metrics;

    /**
     * Wires the collaborators.
     * @param transactionTemplate template that opens a new transaction per call
     * @param expirationService expiry of one item
     * @param itemRepository inventory persistence
     * @param time UTC time source
     * @param itemsPerRun items per run, greater than zero
     * @param inventoryMetrics inventory metrics
     */
    public InventoryExpirationScheduler(TransactionTemplate transactionTemplate,
                                        InventoryExpirationService expirationService,
                                        InventoryItemRepository itemRepository, Clock time, int itemsPerRun,
                                        InventoryMetrics inventoryMetrics) {
        if (itemsPerRun <= 0) {
            throw new IllegalArgumentException("app.inventory.expiration-batch-size must be greater than zero");
        }
        this.transaction = Objects.requireNonNull(transactionTemplate, "transaction");
        this.expiration = Objects.requireNonNull(expirationService, "expiration");
        this.items = Objects.requireNonNull(itemRepository, "items");
        this.clock = Objects.requireNonNull(time, "clock");
        this.batchSize = itemsPerRun;
        this.metrics = Objects.requireNonNull(inventoryMetrics, "metrics");
    }

    /**
     * One run of the job.
     * @return how many items it listed, expired and failed
     */
    @Scheduled(fixedDelayString = "${app.inventory.expiration-delay:60000}")
    public InventoryExpirationRun expireDueItems() {
        try {
            InventoryExpirationRun run = expireBatch();
            metrics.expirationRunCompleted(run);
            return run;
        } catch (RuntimeException failure) {
            metrics.expirationRunFailed();
            throw failure;
        }
    }

    // Each item commits in its own transaction before the run is counted.
    private InventoryExpirationRun expireBatch() {
        Instant now = clock.instant();
        // SCALE-09: sin los que fallaron hace poco, asi no ocupan el lote de cada corrida.
        List<UUID> due = parking.nextBatch(
                limit -> transaction.execute(status -> items.findExpiredIds(now, limit)), batchSize, now);
        int expired = 0;
        int failed = 0;
        for (UUID itemId : due) {
            try {
                if (Boolean.TRUE.equals(transaction.execute(status -> expiration.expireItem(itemId)))) {
                    expired++;
                }
                parking.succeeded(itemId);
            } catch (RuntimeException failure) {
                failed++;
                FailedIdParking.Outcome outcome = parking.failed(itemId, now, failure);
                log.error("Item {} could not expire; it stays as it is, {}", itemId, parking.nextTry(outcome),
                        failure);
            }
        }
        if (!due.isEmpty()) {
            log.info("Item expiration: {} due, {} expired, {} failed", due.size(), expired, failed);
        }
        if (failed == batchSize) {
            // Revision de #544: no dice que se apartan; cada linea de arriba dice que paso con cada uno.
            log.warn("Item expiration batch saturated: all {} listed items failed ({} set aside now, up to {})",
                    batchSize, parking.size(), FailedIdParking.MAX_PARKED);
        }
        return new InventoryExpirationRun(due.size(), expired, failed);
    }
}
