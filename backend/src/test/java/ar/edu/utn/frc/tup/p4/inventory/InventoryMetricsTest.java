package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The name and the exact tags of each metric are the contract with the Grafana dashboard.
 * Every fact is counted after the commit, and every series exists at 0 from the start.
 */
class InventoryMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final InventoryMetrics metrics = new InventoryMetrics(registry);

    @AfterEach
    void clearSynchronization() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static void openTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    @Test
    @DisplayName("the names are the contract with Grafana")
    void names() {
        assertEquals("accounting.inventory.credit", InventoryMetrics.CREDIT);
        assertEquals("accounting.inventory.consumption", InventoryMetrics.CONSUMPTION);
        assertEquals("accounting.inventory.equipment", InventoryMetrics.EQUIPMENT);
        assertEquals("accounting.inventory.revocation", InventoryMetrics.REVOCATION);
    }

    @Test
    @DisplayName("every series is registered at 0 so increase() sees the first fact")
    void everySeriesStartsAtZero() {
        assertEquals(0, credit("credited"));
        assertEquals(0, credit("duplicate"));
        assertEquals(0, credit("rejected"));
        assertEquals(0, consumption("consumed"));
        assertEquals(0, consumption("available"));
        for (String action : new String[] {"equip", "unequip"}) {
            assertEquals(0, equipment(action, "changed"));
            assertEquals(0, equipment(action, "rejected"));
        }
        for (String result : new String[] {"revoked", "nothing", "reserved", "consumed"}) {
            assertEquals(0, revocation(result));
        }
    }

    @Test
    @DisplayName("each metric carries exactly its tags and no id")
    void tagsAreClosed() {
        assertEquals(1, registry.get(InventoryMetrics.CREDIT).counter().getId().getTags().size());
        assertEquals(1, registry.get(InventoryMetrics.CONSUMPTION).counter().getId().getTags().size());
        assertEquals(2, registry.get(InventoryMetrics.EQUIPMENT).counter().getId().getTags().size());
        assertEquals(1, registry.get(InventoryMetrics.REVOCATION).counter().getId().getTags().size());
    }

    @Test
    @DisplayName("each way a credit ends counts in its own series")
    void eachCreditResultCountsInItsOwnSeries() {
        metrics.creditEnded(ItemCreditResult.Outcome.CREDITED);
        metrics.creditEnded(ItemCreditResult.Outcome.CREDITED);
        metrics.creditEnded(ItemCreditResult.Outcome.DUPLICATE);
        metrics.creditRejected();

        assertEquals(2, credit("credited"));
        assertEquals(1, credit("duplicate"));
        assertEquals(1, credit("rejected"));
    }

    @Test
    @DisplayName("each way a revocation ends counts in its own series")
    void eachRevocationResultCountsInItsOwnSeries() {
        metrics.revocationEnded(InventoryMetrics.RevocationResult.REVOKED);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.REVOKED);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.NOTHING);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.RESERVED);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.CONSUMED);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.CONSUMED);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.CONSUMED);

        assertEquals(2, revocation("revoked"));
        assertEquals(1, revocation("nothing"));
        assertEquals(1, revocation("reserved"));
        assertEquals(3, revocation("consumed"));
    }

    @Test
    void aSpentChargeCountsByTheStateTheItemEndsIn() {
        metrics.chargeSpent(InventoryMetrics.ConsumptionResult.CONSUMED);
        metrics.chargeSpent(InventoryMetrics.ConsumptionResult.AVAILABLE);
        metrics.chargeSpent(InventoryMetrics.ConsumptionResult.AVAILABLE);

        assertEquals(1, consumption("consumed"));
        assertEquals(2, consumption("available"));
    }

    @Test
    void anEquipRequestAddsTheItemsThatChangedAndTheOnesThatWereRejected() {
        metrics.equipRequest(InventoryMetrics.Action.EQUIP, 2, 1);
        metrics.equipRequest(InventoryMetrics.Action.UNEQUIP, 1, 0);

        assertEquals(2, equipment("equip", "changed"));
        assertEquals(1, equipment("equip", "rejected"));
        assertEquals(1, equipment("unequip", "changed"));
        assertEquals(0, equipment("unequip", "rejected"));
    }

    @Test
    @DisplayName("inside a transaction a fact counts only after the commit")
    void waitsForTheCommit() {
        openTransaction();

        metrics.creditEnded(ItemCreditResult.Outcome.CREDITED);
        metrics.creditEnded(ItemCreditResult.Outcome.DUPLICATE);
        metrics.creditRejected();
        metrics.chargeSpent(InventoryMetrics.ConsumptionResult.CONSUMED);
        metrics.equipRequest(InventoryMetrics.Action.EQUIP, 1, 0);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.CONSUMED);

        assertEquals(0, credit("credited"));
        assertEquals(0, credit("duplicate"));
        assertEquals(0, credit("rejected"));
        assertEquals(0, consumption("consumed"));
        assertEquals(0, equipment("equip", "changed"));
        assertEquals(0, revocation("consumed"));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, credit("credited"));
        assertEquals(1, credit("duplicate"));
        assertEquals(1, credit("rejected"));
        assertEquals(1, consumption("consumed"));
        assertEquals(1, equipment("equip", "changed"));
        assertEquals(1, revocation("consumed"));
    }

    @Test
    @DisplayName("inside a transaction that rolls back nothing is counted")
    void isLostOnRollback() {
        openTransaction();

        metrics.creditEnded(ItemCreditResult.Outcome.DUPLICATE);
        metrics.equipRequest(InventoryMetrics.Action.UNEQUIP, 3, 2);
        metrics.revocationEnded(InventoryMetrics.RevocationResult.REVOKED);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, credit("duplicate"));
        assertEquals(0, equipment("unequip", "changed"));
        assertEquals(0, equipment("unequip", "rejected"));
        assertEquals(0, revocation("revoked"));
    }

    private double revocation(String result) {
        return registry.get(InventoryMetrics.REVOCATION).tag("result", result).counter().count();
    }

    private double credit(String result) {
        return registry.get(InventoryMetrics.CREDIT).tag("result", result).counter().count();
    }

    private double consumption(String result) {
        return registry.get(InventoryMetrics.CONSUMPTION).tag("result", result).counter().count();
    }

    private double equipment(String action, String result) {
        return registry.get(InventoryMetrics.EQUIPMENT).tag("action", action).tag("result", result).counter()
                .count();
    }
}
