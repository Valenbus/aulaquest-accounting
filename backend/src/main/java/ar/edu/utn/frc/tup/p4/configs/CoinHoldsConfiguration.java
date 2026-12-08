package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldExpiryExtensionService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldsProperties;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandProcessor;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandSyncProcessor;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldExpiryExtensionProcessor;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldExpiryExtensionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersBootstrap;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersCache;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldParametersRefresher;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

/**
 * Coin-hold command handling, off until app.holds.commands.enabled=true.
 *
 * <p>Turning it on requires person 2's LedgerWriteService (app.coins.writer.enabled
 * and its account adapter). Without it, or without
 * app.holds.direct-purchase-ttl-seconds, the application does not start.</p>
 *
 * <p>CoinHoldEventWriter is not declared here: it lives in
 * CoinHoldReservationsConfiguration, which is always on for the account
 * deactivation, so a second bean of the same type is never created.</p>
 */
@Configuration
@ConditionalOnProperty(name = "app.holds.commands.enabled", havingValue = "true")
@EnableConfigurationProperties(HoldsProperties.class)
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public class CoinHoldsConfiguration {

    /** Single time source shared by the hold service and the command processor. */
    private final Clock clock = Clock.systemUTC();

    /**
     * Lifetimes in force of the coin holds: the factory values until Backoffice reports others.
     * @param properties factory values of application.properties
     * @return the t08.holds.* parameter cache
     */
    @Bean
    public HoldParametersCache holdParametersCache(HoldsProperties properties) {
        return new HoldParametersCache(properties);
    }

    /**
     * Reads a t08.holds.* value from Backoffice and applies it, global or for one organization.
     * @param cache values in force
     * @param gateway calls through the Gateway
     * @param mapper JSON reader
     * @param audit writer of the audit line
     * @return the refresher
     */
    @Bean
    public HoldParametersRefresher holdParametersRefresher(HoldParametersCache cache, GatewayClient gateway,
                                                           ObjectMapper mapper, AuditLogger audit) {
        return new HoldParametersRefresher(cache, gateway, mapper, audit);
    }

    /**
     * Startup and periodic read of the t08.holds.* values, off with app.holds.parameters.backoffice-enabled=false.
     * @param refresher reads and applies each key
     * @param holds lists the organizations with accounts
     * @param tracePropagation opens the trace of each run
     * @param metrics counts each organization read
     * @return the bootstrap
     */
    @Bean
    @ConditionalOnProperty(name = "app.holds.parameters.backoffice-enabled", havingValue = "true")
    public HoldParametersBootstrap holdParametersBootstrap(HoldParametersRefresher refresher, CoinHoldRepository holds,
                                                           TracePropagation tracePropagation,
                                                           CoinHoldMetrics metrics) {
        return new HoldParametersBootstrap(refresher, holds, tracePropagation, metrics);
    }

    /**
     * Hold transitions.
     * @param accounts person 1's account access
     * @param holds coin_holds persistence
     * @param ledger person 2's ledger writer
     * @param ttl lifetimes in force
     * @return the transaction service
     */
    @Bean
    public HoldTransactionService holdTransactionService(AccountAccessService accounts, CoinHoldRepository holds,
                                                         LedgerWriteService ledger, HoldParametersCache ttl) {
        return new HoldTransactionServiceImpl(accounts, holds, ledger, ttl, clock);
    }

    /**
     * Extension of the expiration of the holds of an order.
     * @param accounts person 1's account access
     * @param holds coin_holds persistence
     * @param ttl lifetimes in force, with the TTL cap
     * @return the extension service
     */
    @Bean
    public HoldExpiryExtensionService holdExpiryExtensionService(AccountAccessService accounts,
                                                                 CoinHoldRepository holds,
                                                                 HoldParametersCache ttl) {
        return new HoldExpiryExtensionServiceImpl(accounts, holds, ttl, clock);
    }

    /**
     * Hold commands over persona 8's CommandReplyProcessor, which opens the attempt and
     * the rejection as two independent transactions and resends the saved reply of a
     * redelivered command. It fails fast if the caller already has a transaction open,
     * so a rejection is never lost in a transaction already marked rollback-only.
     * @param commandReplies transactions, idempotency and replies of the commands
     * @param holdService hold transitions
     * @param holds coin_holds persistence
     * @param mapper JSON serializer
     * @param audit writer of the audit line
     * @param metrics coin hold metrics
     * @return the command processor
     */
    @Bean
    public HoldCommandProcessor holdCommandProcessor(CommandReplyProcessor commandReplies,
                                                     HoldTransactionService holdService, CoinHoldRepository holds,
                                                     ObjectMapper mapper, AuditLogger audit,
                                                     CoinHoldMetrics metrics) {
        return new HoldCommandProcessor(commandReplies, holdService, holds, mapper, clock, audit, metrics);
    }

    /**
     * The synchronous direct-purchase create and confirm, off until app.holds.http.enabled=true.
     * Lives in this configuration, so it also needs app.holds.commands.enabled: without it
     * CoinHoldSyncServiceImpl stops the startup naming both flags.
     * @param processor asynchronous processor whose attempt, rejection and audit it reuses
     * @param commandReplies transactions and idempotency of the commands
     * @param holds coin_holds persistence
     * @param accounts organization-scoped account lookup
     * @param mapper JSON reader of the saved replies
     * @return the synchronous processor
     */
    @Bean
    @ConditionalOnProperty(name = "app.holds.http.enabled", havingValue = "true")
    public HoldCommandSyncProcessor holdCommandSyncProcessor(HoldCommandProcessor processor,
                                                             CommandReplyProcessor commandReplies,
                                                             CoinHoldRepository holds, AccountAccessService accounts,
                                                             ObjectMapper mapper) {
        return new HoldCommandSyncProcessor(processor, commandReplies, holds, accounts, mapper);
    }

    /**
     * HOLD_EXPIRY_EXTEND_REQUESTED over the transactions of the other hold commands.
     * @param processor command processor
     * @param expiryExtension expiration extension of the holds of an order
     * @param mapper JSON serializer
     * @param audit writer of the audit line
     * @param metrics coin hold metrics
     * @return the expiration extension processor
     */
    @Bean
    public HoldExpiryExtensionProcessor holdExpiryExtensionProcessor(HoldCommandProcessor processor,
                                                                     HoldExpiryExtensionService expiryExtension,
                                                                     ObjectMapper mapper, AuditLogger audit,
                                                                     CoinHoldMetrics metrics) {
        return new HoldExpiryExtensionProcessor(processor, expiryExtension, mapper, audit, metrics);
    }

    /**
     * Transport-independent entry point of Market's hold commands on accounting.events.
     * @param processor command processor
     * @param expiryProcessor expiration extension processor
     * @param mapper JSON reader
     * @return the listener
     */
    @Bean
    public HoldEventListener holdEventListener(HoldCommandProcessor processor,
                                               HoldExpiryExtensionProcessor expiryProcessor, ObjectMapper mapper) {
        return new HoldEventListener(processor, expiryProcessor, mapper);
    }
}
