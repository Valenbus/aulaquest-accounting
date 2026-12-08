package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsLedgerLookup;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.CollectiveChargeService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.CollectiveChargeListener;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the batch charge of a collective goal, Market's sixth command.
 *
 * <p>On by default (app.holds.collective.enabled=true). The per-contribution write is wired here too, on top of the hold
 * service, so it also needs app.holds.commands.enabled: with the commands off there is no
 * hold service and startup fails, which beats accepting a batch nobody can charge.</p>
 */
@Configuration
@ConditionalOnProperty(name = "app.holds.collective.enabled", havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: the @param tags of the bean exceed 6
public class CollectiveChargeConfiguration {

    /**
     * UTC time source of the expiry check. Built here, like every other holds configuration:
     * the context has no Clock bean, so asking for one as a parameter failed at startup.
     */
    private final Clock clock = Clock.systemUTC();

    /**
     * Orchestration of the batch: idempotency, lock order and the all-or-nothing rule.
     * @param commandReplies transactions, idempotency and saved replies
     * @param collectiveCharge charges one contribution inside the batch transaction
     * @param holds coin_holds persistence, read without a lock to validate and order
     * @param mapper JSON writer of the reply
     * @param audit audit writer
     * @param maxBatchSize largest batch accepted
     * @return the batch processor
     */
    @Bean
    public CollectiveChargeProcessor collectiveChargeProcessor(
            CommandReplyProcessor commandReplies, CollectiveChargeService collectiveCharge,
            CoinHoldRepository holds, ObjectMapper mapper, AuditLogger audit,
            @Value("${app.holds.collective.max-batch-size:200}") int maxBatchSize) {
        return new CollectiveChargeProcessor(commandReplies, collectiveCharge, holds, mapper, audit,
                clock, maxBatchSize);
    }

    /**
     * The write of one contribution, which the batch processor requires. It needs the hold
     * service, so turning this flag on without app.holds.commands.enabled fails at startup.
     * @param holdTransactions write of a single hold
     * @param coinsLedger ledger read back to learn how a contribution was charged
     * @return the per-contribution charge
     */
    @Bean
    public CollectiveChargeService collectiveChargeService(HoldTransactionService holdTransactions,
                                                           CoinsLedgerLookup coinsLedger) {
        return new CollectiveChargeServiceImpl(holdTransactions, coinsLedger);
    }

    /**
     * Transport-independent entry point of the collective charge on accounting.events.
     * @param processor batch processor
     * @param mapper JSON reader
     * @return the listener
     */
    @Bean
    public CollectiveChargeListener collectiveChargeListener(CollectiveChargeProcessor processor,
                                                             ObjectMapper mapper) {
        return new CollectiveChargeListener(processor, mapper);
    }
}
