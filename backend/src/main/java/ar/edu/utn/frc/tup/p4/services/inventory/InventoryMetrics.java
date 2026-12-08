package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Inventory metrics, exposed on /actuator/prometheus. Names are
 * accounting.inventory.* and tags have few known values (metrics.md):
 * never a student, account, order, event or item id. Every fact is counted
 * after the commit, so a rolled back message that is retried adds up once.
 */
@SuppressWarnings("PMD.CommentSize")
@Component
public class InventoryMetrics {

    /** Items credited from Market's ITEM_CONFIRMED, by result. */
    public static final String CREDIT = "accounting.inventory.credit";

    /** Charges spent by a settled attempt, by the state the item ends in. */
    public static final String CONSUMPTION = "accounting.inventory.consumption";

    /** Items equipped or unequipped, by action and result. */
    public static final String EQUIPMENT = "accounting.inventory.equipment";

    /** Revocation requests of Market, by how each one ended. */
    public static final String REVOCATION = "accounting.inventory.revocation";

    /** Runs of the item expiry job, by result. */
    public static final String EXPIRATION_RUNS = "accounting.inventory.expiration.runs";

    /** Time based items the expiry job listed, by how each one ended. */
    public static final String EXPIRATION_ITEMS = "accounting.inventory.expiration.items";

    /** Tag with how the operation ended. */
    private static final String RESULT = "result";

    /** Tag with what was asked of the item. */
    private static final String ACTION = "action";

    /** How a credit ended: new instance, repeated order or another item. */
    public enum CreditResult {
        /** The instance was created. */
        CREDITED,
        /** The order already had its instance: nothing was created. */
        DUPLICATE,
        /** The order already had another catalog item: nothing was created. */
        REJECTED
    }

    /** State an item ends in after a charge was spent. */
    public enum ConsumptionResult {
        /** It was the last charge: the item is terminal. */
        CONSUMED,
        /** Charges are left: the item is usable again, in its row. */
        AVAILABLE
    }

    /** How a revocation request of Market ended. */
    public enum RevocationResult {
        /** The item was AVAILABLE or EQUIPPED and was taken back. */
        REVOKED,
        /** There was nothing to take back: already revoked, no item yet or no account. */
        NOTHING,
        /** The item is in a challenge in progress: it stays and Market is told. */
        RESERVED,
        /** The item was already used up: it stays and Market is told. */
        CONSUMED
    }

    /** How one run of the expiry job ended. */
    public enum RunResult {
        /** It went through its whole batch, even if some items failed. */
        COMPLETED,
        /** It stopped with an exception before going through the batch. */
        FAILED
    }

    /** How one listed item ended in the expiry job. */
    public enum ExpiryResult {
        /** Moved to CONSUMED, with its transition, event and audit line. */
        EXPIRED,
        /** Nothing to do: a reservation or a revocation won the lock first. */
        SKIPPED,
        /** Its transaction failed; it is listed again on the next run. */
        FAILED
    }

    /** What was asked of the items. */
    public enum Action {
        /** AVAILABLE to EQUIPPED. */
        EQUIP,
        /** EQUIPPED to AVAILABLE. */
        UNEQUIP
    }

    /** How one requested item ended. */
    public enum EquipmentResult {
        /** The item changed state. */
        CHANGED,
        /** The item could not change state; it is reported inside the reply. */
        REJECTED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every series at 0: without it, increase() does not see the first
     * fact of each pod (the step from "does not exist" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public InventoryMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (CreditResult result : CreditResult.values()) {
            creditCounter(result);
        }
        for (ConsumptionResult result : ConsumptionResult.values()) {
            consumptionCounter(result);
        }
        for (RunResult result : RunResult.values()) {
            runCounter(result);
        }
        for (ExpiryResult result : ExpiryResult.values()) {
            expiryCounter(result);
        }
        for (Action action : Action.values()) {
            for (EquipmentResult result : EquipmentResult.values()) {
                equipmentCounter(action, result);
            }
        }
        for (RevocationResult result : RevocationResult.values()) {
            revocationCounter(result);
        }
    }

    /**
     * Counts how a credit ended, after the commit if a transaction is open.
     * @param outcome what the credit did
     */
    public void creditEnded(ItemCreditResult.Outcome outcome) {
        CreditResult result = switch (outcome) {
            case CREDITED -> CreditResult.CREDITED;
            case DUPLICATE -> CreditResult.DUPLICATE;
        };
        afterCommit(() -> creditCounter(result).increment());
    }

    /**
     * Counts one credit that could not be done and was answered to Market with
     * ITEM_CREDIT_FAILED, after the commit if a transaction is open. It goes in the same
     * series as a rejected credit.
     */
    public void creditRejected() {
        afterCommit(() -> creditCounter(CreditResult.REJECTED).increment());
    }

    /**
     * Counts one charge spent, after the commit if a transaction is open.
     * @param result state the item ended in
     */
    public void chargeSpent(ConsumptionResult result) {
        afterCommit(() -> consumptionCounter(result).increment());
    }

    /**
     * Counts one charge for each listed item that an attempt just settled,
     * by the state it ended in.
     * @param settled items of the attempt, already resolved
     * @param spent ids that Motor listed as used
     */
    public void chargesSpent(Collection<InventoryItemEntity> settled, Set<UUID> spent) {
        for (InventoryItemEntity item : settled) {
            if (spent.contains(item.getId())) {
                chargeSpent(item.getStatus() == ItemStatus.CONSUMED
                        ? ConsumptionResult.CONSUMED : ConsumptionResult.AVAILABLE);
            }
        }
    }

    /**
     * Counts the items of one equip or unequip request, after the commit if a
     * transaction is open.
     * @param action what was asked
     * @param changed items that changed state
     * @param rejected items that were reported as rejected
     */
    public void equipRequest(Action action, int changed, int rejected) {
        afterCommit(() -> {
            equipmentCounter(action, EquipmentResult.CHANGED).increment(changed);
            equipmentCounter(action, EquipmentResult.REJECTED).increment(rejected);
        });
    }

    /**
     * Counts how a revocation request ended, after the commit if a transaction
     * is open. A repeated request is answered again without running, so it
     * does not count twice.
     * @param result how the request ended
     */
    public void revocationEnded(RevocationResult result) {
        afterCommit(() -> revocationCounter(result).increment());
    }

    /**
     * Counts a run of the expiry job and how each listed item ended. The job calls it
     * after the per-item transactions committed, so it does not wait for a commit.
     * @param run what the run listed, expired and failed
     */
    public void expirationRunCompleted(InventoryExpirationRun run) {
        runCounter(RunResult.COMPLETED).increment();
        expiryCounter(ExpiryResult.EXPIRED).increment(run.expired());
        expiryCounter(ExpiryResult.FAILED).increment(run.failed());
        expiryCounter(ExpiryResult.SKIPPED).increment(run.listed() - run.expired() - run.failed());
    }

    /** Counts a run of the expiry job that stopped with an exception. */
    public void expirationRunFailed() {
        runCounter(RunResult.FAILED).increment();
    }

    private Counter runCounter(RunResult result) {
        return Counter.builder(EXPIRATION_RUNS)
                .description("Runs of the item expiry job by result")
                .tag(RESULT, name(result))
                .register(registry);
    }

    private Counter expiryCounter(ExpiryResult result) {
        return Counter.builder(EXPIRATION_ITEMS)
                .description("Time based items listed by the expiry job, by result")
                .tag(RESULT, name(result))
                .register(registry);
    }

    private Counter creditCounter(CreditResult result) {
        return Counter.builder(CREDIT)
                .description("Items credited from Market by result")
                .tag(RESULT, name(result))
                .register(registry);
    }

    private Counter consumptionCounter(ConsumptionResult result) {
        return Counter.builder(CONSUMPTION)
                .description("Charges spent by a settled attempt, by the state the item ends in")
                .tag(RESULT, name(result))
                .register(registry);
    }

    private Counter revocationCounter(RevocationResult result) {
        return Counter.builder(REVOCATION)
                .description("Revocation requests of Market by how they ended")
                .tag(RESULT, name(result))
                .register(registry);
    }

    private Counter equipmentCounter(Action action, EquipmentResult result) {
        return Counter.builder(EQUIPMENT)
                .description("Items equipped or unequipped, by action and result")
                .tag(ACTION, name(action))
                .tag(RESULT, name(result))
                .register(registry);
    }

    private static String name(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private static void afterCommit(Runnable count) {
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
}
