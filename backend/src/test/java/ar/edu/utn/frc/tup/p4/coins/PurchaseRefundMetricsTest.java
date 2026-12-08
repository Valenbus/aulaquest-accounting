package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * accounting.coins.purchase.refund: every real series exists at 0 and each answer counts once,
 * with only the result and the reason as tags.
 */
class PurchaseRefundMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final PurchaseRefundMetrics metrics = new PurchaseRefundMetrics(registry);

    @Test
    @DisplayName("registra en 0 las series de cada resultado y de cada motivo de rechazo")
    void registersEverySeriesAtZero() {
        assertEquals(3 + PurchaseRefundRejectionReason.values().length,
                registry.find(PurchaseRefundMetrics.PURCHASE_REFUND).counters().size());
        assertEquals(0.0, count("refunded", "none"));
        assertEquals(0.0, count("rejected", "account_inactive"));
    }

    @Test
    @DisplayName("cuenta cada respuesta en su serie")
    void countsEachAnswerInItsSeries() {
        metrics.refunded();
        metrics.alreadyRefunded();
        metrics.resent();
        metrics.rejected(PurchaseRefundRejectionReason.HOLD_NOT_REFUNDABLE);

        assertEquals(1.0, count("refunded", "none"));
        assertEquals(1.0, count("already_refunded", "none"));
        assertEquals(1.0, count("resent", "none"));
        assertEquals(1.0, count("rejected", "hold_not_refundable"));
        assertEquals(0.0, count("rejected", "amount_mismatch"));
    }

    private double count(String result, String reason) {
        return registry.get(PurchaseRefundMetrics.PURCHASE_REFUND).tag("result", result).tag("reason", reason)
                .counter().count();
    }
}
