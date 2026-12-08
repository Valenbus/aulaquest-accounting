package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics.PurchaseResult;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Locale;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Nombre y tags de accounting.lives.purchase: son el contrato con el tablero
 * de Grafana, asi que un cambio aca tiene que ser a proposito.
 */
class LivesMetricsTest {

    private static final String PURCHASE = "accounting.lives.purchase";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LivesMetrics metrics = new LivesMetrics(registry);

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    @DisplayName("las seis series existen en 0 desde el arranque, para que increase() vea el primer evento")
    void registersEveryResultAtStartup() {
        for (PurchaseResult result : PurchaseResult.values()) {
            Counter counter = registry.find(PURCHASE).tag("result", result.name().toLowerCase(Locale.ROOT))
                    .counter();
            assertNotNull(counter, result.name());
            assertEquals(0, counter.count(), result.name());
        }
    }

    @Test
    @DisplayName("la compra se clasifica por lo acreditado frente a lo comprado")
    void classifiesTheCreditByTheAppliedDelta() {
        metrics.purchaseCredited(2, 2);
        metrics.purchaseCredited(5, 1);
        metrics.purchaseCredited(1, 0);
        metrics.purchaseCredited(3, 0);

        assertEquals(1, count("credited"));
        assertEquals(1, count("truncated"));
        assertEquals(2, count("capped"), "al maximo o por encima");
    }

    @Test
    @DisplayName("la orden repetida y los rechazos tienen su propio resultado, en minusculas")
    void countsDuplicatesAndRejections() {
        metrics.purchaseResult(PurchaseResult.DUPLICATE_ORDER);
        metrics.purchaseResult(PurchaseResult.ACCOUNT_NOT_FOUND);
        metrics.purchaseResult(PurchaseResult.ACCOUNT_INACTIVE);

        assertEquals(1, count("duplicate_order"));
        assertEquals(1, count("account_not_found"));
        assertEquals(1, count("account_inactive"));
    }

    @Test
    @DisplayName("con una transaccion abierta se cuenta recien despues del commit")
    void countsOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        metrics.purchaseCredited(1, 1);

        assertEquals(0, count("credited"), "todavia sin commit");
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, count("credited"));
    }

    @Test
    @DisplayName("una transaccion revertida no suma")
    void rolledBackPurchaseIsNotCounted() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        metrics.purchaseCredited(1, 1);
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, count("credited"));
    }

    @Test
    @DisplayName("accounting.lives.movements: una serie por tipo de movimiento, en 0 desde el arranque")
    void registersEveryMovementTypeAtStartup() {
        for (LifeMovementType type : LifeMovementType.values()) {
            Counter counter = registry.find(LivesMetrics.MOVEMENTS)
                    .tag("movement_type", type.name().toLowerCase(Locale.ROOT)).counter();
            assertNotNull(counter, type.name());
            assertEquals(0, counter.count(), type.name());
        }
    }

    @Test
    @DisplayName("cada movimiento suma por su tipo, recien despues del commit")
    void countsMovementsAfterCommit() {
        metrics.movement(LifeMovementType.INITIAL_CREDIT);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);

        metrics.movement(LifeMovementType.CHALLENGE_DEDUCT);

        assertEquals(1, movements("initial_credit"), "sin transaccion, en el momento");
        assertEquals(0, movements("challenge_deduct"), "todavia sin commit");
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, movements("challenge_deduct"));
    }

    private double movements(String movementType) {
        return registry.get(LivesMetrics.MOVEMENTS).tag("movement_type", movementType).counter().count();
    }

    private double count(String result) {
        Counter counter = registry.find(PURCHASE).tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }
}
