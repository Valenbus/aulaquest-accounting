package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldLookup;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.PurchaseRefundService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundProcessor;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundServiceImpl;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the refund of a purchase that Market confirmed and could not deliver (#435).
 *
 * <p>Off by default (app.coins.purchase-refund.enabled=false): who may ask for it is a
 * provisional rule to confirm with the PO. It writes a COINS_REVERSAL, so it also needs the coins
 * writer (app.coins.writer.enabled).</p>
 */
@Configuration
@ConditionalOnProperty(name = {"app.coins.purchase-refund.enabled", "app.coins.writer.enabled"},
        havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // one @param per bean parameter
public class PurchaseRefundConfiguration {

    /**
     * The refund itself, inside the transaction of the command.
     * @param accounts account lookup and lock
     * @param holds coin_holds persistence
     * @param reversals finds the debit and writes the reversal
     * @return the refund service
     */
    @Bean
    public PurchaseRefundService purchaseRefundService(CoinsAccountPort accounts, CoinHoldLookup holds,
                                                       LedgerReversalService reversals) {
        return new PurchaseRefundServiceImpl(accounts, holds, reversals);
    }

    /**
     * Metrics of the refund commands.
     * @param registry Micrometer registry
     * @return the metrics
     */
    @Bean
    public PurchaseRefundMetrics purchaseRefundMetrics(MeterRegistry registry) {
        return new PurchaseRefundMetrics(registry);
    }

    /**
     * Idempotency, reply and audit of the refund command.
     * @param commandReplies transactions, idempotency and saved replies
     * @param refunds the refund itself
     * @param mapper JSON writer of the reply
     * @param audit audit writer
     * @param metrics metrics of the refund commands
     * @return the processor
     */
    @Bean
    public PurchaseRefundProcessor purchaseRefundProcessor(CommandReplyProcessor commandReplies,
                                                           PurchaseRefundService refunds, ObjectMapper mapper,
                                                           AuditLogger audit, PurchaseRefundMetrics metrics) {
        return new PurchaseRefundProcessor(commandReplies, refunds, mapper, audit, metrics);
    }
}
