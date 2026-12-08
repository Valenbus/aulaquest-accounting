package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectionReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Coins reversal metrics, exposed at /actuator/prometheus. Name
 * accounting.coins.reversal and low-cardinality tags (platform convention):
 * never an account, student, event or ledger entry id.
 */
@Component
public class CoinsReversalMetrics {

    /** Reversal requests by result and reason. */
    public static final String REVERSAL = "accounting.coins.reversal";

    /** Value of the reason tag when the result has no rejection reason. */
    public static final String NO_REASON = "none";

    /** How one reversal request ended. */
    public enum Result {
        /** The reversal was applied and its reply saved. */
        COMPLETED,
        /** A business rule refused it and the rejection was published. */
        REJECTED,
        /** A repeated request: its saved reply was sent again. */
        RESENT
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every real series at 0: without it increase() does not see
     * the first event of each pod (the step from "does not exist" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public CoinsReversalMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        counter(Result.COMPLETED, NO_REASON);
        counter(Result.RESENT, NO_REASON);
        for (CoinLedgerReversalRejectionReason reason
                : CoinLedgerReversalRejectionReason.values()) {
            counter(Result.REJECTED, reason.name().toLowerCase(Locale.ROOT));
        }
    }

    /** Counts a reversal whose transaction already committed. */
    public void completed() {
        count(Result.COMPLETED, NO_REASON);
    }

    /**
     * Counts a rejection whose reply already committed.
     * @param reason why the business rule refused the reversal
     */
    public void rejected(CoinLedgerReversalRejectionReason reason) {
        count(Result.REJECTED, reason.name().toLowerCase(Locale.ROOT));
    }

    /** Counts a repeated request whose saved reply was sent again. */
    public void resent() {
        count(Result.RESENT, NO_REASON);
    }

    private void count(Result result, String reason) {
        counter(result, reason).increment();
    }

    private Counter counter(Result result, String reason) {
        return Counter.builder(REVERSAL)
                .description("Coins reversal requests by result and reason")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .tag("reason", reason)
                .register(registry);
    }
}
