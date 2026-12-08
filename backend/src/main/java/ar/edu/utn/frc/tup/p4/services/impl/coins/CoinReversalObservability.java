package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * What the coins reversal handler reports about each request: the audit
 * line and the metrics. Like CoinReversalReplyChannel, it keeps the
 * handler's constructor within Checkstyle's ParameterNumber (7).
 * @param audit single writer of the accounting.audit line
 * @param metrics counter of how each request ended
 */
@Component
@ConditionalOnProperty(name = "app.coins.reversal-handler.enabled", havingValue = "true", matchIfMissing = false)
public record CoinReversalObservability(AuditLogger audit, CoinsReversalMetrics metrics) {

    /** Rejects a missing collaborator. */
    public CoinReversalObservability {
        Objects.requireNonNull(audit, "audit");
        Objects.requireNonNull(metrics, "metrics");
    }
}
