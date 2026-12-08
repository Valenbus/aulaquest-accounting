package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;

/**
 * Purchase refund metrics (#435), exposed at /actuator/prometheus. Name
 * accounting.coins.purchase.refund and low-cardinality tags (platform convention):
 * never an account, student, order, hold or event id.
 */
@SuppressWarnings("PMD.CommentSize") // one line per series
public class PurchaseRefundMetrics {

    /** Purchase refund commands by result and reason. */
    public static final String PURCHASE_REFUND = "accounting.coins.purchase.refund";

    /** Value of the reason tag when the result has no rejection reason. */
    public static final String NO_REASON = "none";

    /** How one refund command ended. */
    public enum Result {
        /** The refund was written and its reply saved. */
        REFUNDED,
        /** The order had been refunded before: answered again with that refund, nothing written. */
        ALREADY_REFUNDED,
        /** A business rule refused it and the rejection was published. */
        REJECTED,
        /** A repeated command (same event_id): its saved reply was sent again. */
        RESENT
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every real series at 0: without it increase() does not see
     * the first event of each pod (the step from "does not exist" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public PurchaseRefundMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        counter(Result.REFUNDED, NO_REASON);
        counter(Result.ALREADY_REFUNDED, NO_REASON);
        counter(Result.RESENT, NO_REASON);
        for (PurchaseRefundRejectionReason reason : PurchaseRefundRejectionReason.values()) {
            counter(Result.REJECTED, tagOf(reason));
        }
    }

    /** Counts a refund whose transaction already committed. */
    public void refunded() {
        counter(Result.REFUNDED, NO_REASON).increment();
    }

    /** Counts an order refunded before, answered again after the commit. */
    public void alreadyRefunded() {
        counter(Result.ALREADY_REFUNDED, NO_REASON).increment();
    }

    /**
     * Counts a rejection whose reply already committed.
     * @param reason why the business rule refused the refund
     */
    public void rejected(PurchaseRefundRejectionReason reason) {
        counter(Result.REJECTED, tagOf(reason)).increment();
    }

    /** Counts a repeated command whose saved reply was sent again. */
    public void resent() {
        counter(Result.RESENT, NO_REASON).increment();
    }

    private static String tagOf(PurchaseRefundRejectionReason reason) {
        return reason.name().toLowerCase(Locale.ROOT);
    }

    private Counter counter(Result result, String reason) {
        return Counter.builder(PURCHASE_REFUND)
                .description("Purchase refund commands by result and reason")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .tag("reason", reason)
                .register(registry);
    }
}
