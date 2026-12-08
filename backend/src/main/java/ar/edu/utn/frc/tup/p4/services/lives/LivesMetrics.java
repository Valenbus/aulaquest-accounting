package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Metricas de vidas, expuestas en /actuator/prometheus. Nombres
 * accounting.lives.* y tags de pocos valores (convencion del plan de Bruno,
 * S5): nunca studentId, accountId, eventId ni orderId. Que mide cada una y su
 * consulta: persona-3-entrega-d.md (la compra) y -c.md (los movimientos).
 */
@Component
public class LivesMetrics {

    /** Resultado de cada compra de vidas que llega de Mercado. */
    public static final String PURCHASE = "accounting.lives.purchase";

    /** Cada asiento confirmado del ledger de vidas, por tipo de movimiento. */
    public static final String MOVEMENTS = "accounting.lives.movements";

    /** Resultado de una compra de vidas. */
    public enum PurchaseResult {
        /** Se acredito toda la cantidad comprada. */
        CREDITED,
        /** Se acredito una parte: el resto superaba el maximo de PAR-12. */
        TRUNCATED,
        /** No se acredito nada: la cuenta ya estaba en el maximo o por encima. */
        CAPPED,
        /** La orden ya habia acreditado con otro eventId: no hay otro asiento. */
        DUPLICATE_ORDER,
        /** Rechazada con LIFE_PURCHASE_REJECTED: la cuenta no existe. */
        ACCOUNT_NOT_FOUND,
        /** Rechazada con LIFE_PURCHASE_REJECTED: la cuenta esta inactiva. */
        ACCOUNT_INACTIVE,
        /** Rechazada con LIFE_PURCHASE_REJECTED al agotar los reintentos. */
        TECHNICAL_FAILURE
    }

    /** Registro de Micrometer de la aplicacion. */
    private final MeterRegistry registry;

    /**
     * Registra en 0 un contador por resultado: sin la serie, increase() no ve el
     * primer evento de cada pod (el paso de "no existe" a 1).
     * @param meterRegistry registro de Micrometer de la aplicacion
     */
    public LivesMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (PurchaseResult result : PurchaseResult.values()) {
            purchaseCounter(result);
        }
        for (LifeMovementType type : LifeMovementType.values()) {
            movementCounter(type);
        }
    }

    /**
     * Cuenta un asiento del ledger de vidas por su tipo, despues del commit si
     * hay una transaccion abierta: un asiento revertido no suma.
     * @param type tipo de movimiento del asiento
     */
    public void movement(LifeMovementType type) {
        afterCommit(() -> movementCounter(type).increment());
    }

    /**
     * Cuenta el resultado de una compra de vidas. Con una transaccion abierta,
     * se cuenta recien despues del commit: una compra revertida (fallo tecnico
     * que se reintenta) no suma.
     * @param purchased cantidad comprada
     * @param applied cantidad realmente acreditada
     */
    public void purchaseCredited(int purchased, int applied) {
        PurchaseResult result;
        if (applied == 0) {
            result = PurchaseResult.CAPPED;
        } else if (applied < purchased) {
            result = PurchaseResult.TRUNCATED;
        } else {
            result = PurchaseResult.CREDITED;
        }
        purchaseResult(result);
    }

    /**
     * Cuenta el resultado de una compra de vidas, despues del commit si hay
     * una transaccion abierta.
     * @param result como termino la compra
     */
    public void purchaseResult(PurchaseResult result) {
        afterCommit(() -> purchaseCounter(result).increment());
    }

    private Counter purchaseCounter(PurchaseResult result) {
        return Counter.builder(PURCHASE)
                .description("Life purchases from Market by result")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    private Counter movementCounter(LifeMovementType type) {
        return Counter.builder(MOVEMENTS)
                .description("Lives ledger entries by movement type")
                .tag("movement_type", type.name().toLowerCase(Locale.ROOT))
                .register(registry);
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
