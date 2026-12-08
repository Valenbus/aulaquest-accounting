package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.ChestCoinPrizeService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChestCoinPrizeMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChestCoinPrizeServiceImpl;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Wires the coins prize of a chest bought in Market's store (#419, CHEST_REWARD_CREDIT).
 *
 * <p>On by default (app.coins.chest-coin-prize.enabled=true): Market only sends the event once its
 * own flag is on, and with ours off a paid prize would be ignored. It writes a coins entry, so it
 * also needs the coins writer (app.coins.writer.enabled).</p>
 */
@Configuration
@ConditionalOnProperty(name = {"app.coins.chest-coin-prize.enabled", "app.coins.writer.enabled"},
        havingValue = "true")
@SuppressWarnings("PMD.CommentSize") // one @param per bean parameter
public class ChestCoinPrizeConfiguration {

    /**
     * Metrics of the prize.
     * @param registry Micrometer registry
     * @return the metrics
     */
    @Bean
    public ChestCoinPrizeMetrics chestCoinPrizeMetrics(MeterRegistry registry) {
        return new ChestCoinPrizeMetrics(registry);
    }

    /**
     * The credit of the prize, with its idempotency and audit.
     * @param processedEvents idempotency by event_id
     * @param accounts account lookup and lock
     * @param ledger ledger reads
     * @param ledgerWriter ledger writer
     * @param audit audit writer
     * @param metrics metrics of the prize
     * @param transactions transaction manager
     * @return the service
     */
    @Bean
    public ChestCoinPrizeService chestCoinPrizeService(ProcessedEventRepository processedEvents,
                                                       CoinsAccountPort accounts, CoinsLedgerRepository ledger,
                                                       LedgerWriteService ledgerWriter, AuditLogger audit,
                                                       ChestCoinPrizeMetrics metrics,
                                                       PlatformTransactionManager transactions) {
        return new ChestCoinPrizeServiceImpl(processedEvents, accounts, ledger, ledgerWriter, audit, metrics,
                transactions);
    }
}
