package testconfig;

import ar.edu.utn.frc.tup.p4.coins.CoinsAccountHandleStub;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsBalanceSnapshot;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.BalanceReconciliationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalObservability;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalReplyChannel;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalRequestHandlerImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsCreditMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsDebitMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsCreditServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReversalMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerReversalServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerWriteServiceImpl;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Test-only coins context with real H2 persistence and in-memory port doubles.
 * The production adapters over Persona 1 and 8 are tested against MySQL in
 * coins.integration; these doubles keep the H2 suites fast and failure-injectable.
 * Lives outside the component-scanned package so the full Spring Boot context
 * never picks it up.
 */
@Configuration
@Import(CoinsPersistenceConfiguration.class)
public class CoinsWriteIntegrationConfiguration {

    /** In-memory accounts map shared by the port double. */
    private final TestCoinsAccountPort accounts = new TestCoinsAccountPort();
    /** Collecting outbox double that can fail on demand. */
    private final TestCoinsOutboxPort outbox = new TestCoinsOutboxPort();
    /** In-memory idempotency double shared by the reversal handler tests. */
    private final TestCoinsIdempotencyPort idempotency = new TestCoinsIdempotencyPort();

    @Bean
    public ObjectMapper objectMapper() {
        return new MappersConfig().objectMapper().registerModule(new JavaTimeModule());
    }

    @Bean
    public TestCoinsAccountPort testCoinsAccountPort() {
        return accounts;
    }

    @Bean
    public TestCoinsOutboxPort testCoinsOutboxPort() {
        return outbox;
    }

    @Bean
    public TestCoinsIdempotencyPort testCoinsIdempotencyPort() {
        return idempotency;
    }

    @Bean
    public LedgerWriteService ledgerWriteService(CoinsLedgerRepository repository,
                                                 TestCoinsAccountPort accountPort, TestCoinsOutboxPort outboxPort,
                                                 ObjectMapper mapper, CoinsDebitMetrics debitMetrics) {
        return new LedgerWriteServiceImpl(repository, accountPort, outboxPort, mapper, debitMetrics);
    }

    @Bean
    public SimpleMeterRegistry meterRegistry() {
        return new SimpleMeterRegistry();
    }

    @Bean
    public CoinsCreditMetrics coinsCreditMetrics(SimpleMeterRegistry registry) {
        return new CoinsCreditMetrics(registry);
    }

    @Bean
    public CoinsDebitMetrics coinsDebitMetrics(SimpleMeterRegistry registry) {
        return new CoinsDebitMetrics(registry);
    }

    @Bean
    public CoinsReversalMetrics coinsReversalMetrics(SimpleMeterRegistry registry) {
        return new CoinsReversalMetrics(registry);
    }

    @Bean
    public CoinsCreditService coinsCreditService(TestCoinsAccountPort accountPort, LedgerWriteService writeService,
                                                 CoinsLedgerRepository repository, CoinsCreditMetrics metrics) {
        return new CoinsCreditServiceImpl(accountPort, writeService, repository, metrics);
    }

    @Bean
    public LedgerReversalService ledgerReversalService(CoinsLedgerRepository repository,
                                                        TestCoinsAccountPort accountPort,
                                                        LedgerWriteService writeService) {
        return new LedgerReversalServiceImpl(repository, accountPort, writeService, new AuditLogger());
    }

    @Bean
    public BalanceReconciliationService balanceReconciliationService(TestCoinsAccountPort accountPort,
                                                                      CoinsLedgerRepository repository,
                                                                      PlatformTransactionManager transactionManager) {
        return new BalanceReconciliationServiceImpl(accountPort, repository, transactionManager,
                () -> new ActorIdentity("00000000-0000-0000-0000-0000000000ad", Set.of("ADMIN")),
                new AuditLogger());
    }

    @Bean
    public CoinReversalRequestHandler coinReversalRequestHandler(TestCoinsIdempotencyPort idempotencyPort,
                                                                  LedgerReversalService reversalService,
                                                                  TestCoinsAccountPort accountPort,
                                                                  TestCoinsOutboxPort outboxPort,
                                                                  CoinsLedgerRepository ledgerRepository,
                                                                  PlatformTransactionManager transactionManager,
                                                                  ObjectMapper mapper,
                                                                  CoinsReversalMetrics metrics) {
        return new CoinReversalRequestHandlerImpl(new CoinReversalReplyChannel(idempotencyPort, outboxPort),
                reversalService, accountPort, ledgerRepository, transactionManager, mapper,
                new CoinReversalObservability(new AuditLogger(), metrics));
    }

    /** Mutable account store for the read/lock/save boundary of person 1. */
    public final class TestCoinsAccountPort implements CoinsAccountPort {
        private final Map<UUID, Stored> stored = new HashMap<>();

        private record Stored(UUID id, String student, String cohort, boolean active, BigDecimal balance,
                              BigDecimal reserved) {
        }

        @Override
        public CoinsAccountHandle findById(UUID accountId) {
            return toHandle(require(accountId));
        }

        @Override
        public CoinsAccountHandle lockById(UUID accountId) {
            return toHandle(require(accountId));
        }

        @Override
        public void saveLocked(CoinsAccountHandle lockedAccount) {
            stored.put(lockedAccount.getAccountId(), new Stored(lockedAccount.getAccountId(),
                    lockedAccount.getStudentId(), lockedAccount.getCourseCohortId(), lockedAccount.isActive(),
                    lockedAccount.getTotalBalance(), lockedAccount.getReservedBalance()));
        }

        @Override
        public void saveAllLocked(List<CoinsAccountHandle> lockedAccounts) {
            lockedAccounts.forEach(this::saveLocked);
        }

        @Override
        public List<UUID> findAccountIdsByCohort(String courseCohortId, UUID afterAccountId, int limit) {
            return stored.values().stream()
                    .filter(account -> courseCohortId.equals(account.cohort()))
                    .filter(account -> afterAccountId == null || account.id().compareTo(afterAccountId) > 0)
                    .sorted(Comparator.comparing(Stored::id))
                    .limit(limit)
                    .map(Stored::id)
                    .toList();
        }

        @Override
        public List<UUID> findAccountIds(UUID afterAccountId, int limit) {
            return stored.values().stream()
                    .filter(account -> afterAccountId == null || account.id().compareTo(afterAccountId) > 0)
                    .sorted(Comparator.comparing(Stored::id))
                    .limit(limit)
                    .map(Stored::id)
                    .toList();
        }

        @Override
        public List<CoinsBalanceSnapshot> findBalanceSnapshots(List<UUID> accountIds) {
            return accountIds.stream()
                    .map(stored::get)
                    .filter(Objects::nonNull)
                    .map(account -> new CoinsBalanceSnapshot(account.id(), account.student(), account.cohort(),
                            account.balance()))
                    .toList();
        }

        @Override
        public Optional<UUID> findAccountIdByKey(String studentId, String courseCohortId) {
            return stored.values().stream()
                    .filter(account -> studentId.equals(account.student()) && courseCohortId.equals(account.cohort()))
                    .map(Stored::id)
                    .findFirst();
        }

        public void seed(UUID accountId, String student, String cohort, boolean active, BigDecimal balance) {
            seed(accountId, student, cohort, active, balance, BigDecimal.ZERO);
        }

        public void seed(UUID accountId, String student, String cohort, boolean active, BigDecimal balance,
                         BigDecimal reserved) {
            stored.put(accountId, new Stored(accountId, student, cohort, active, balance, reserved));
        }

        public BigDecimal balanceOf(UUID accountId) {
            return require(accountId).balance();
        }

        public void clear() {
            stored.clear();
        }

        private Stored require(UUID accountId) {
            Stored account = stored.get(accountId);
            if (account == null) {
                throw new AccountNotFoundException(accountId);
            }
            return account;
        }

        private CoinsAccountHandle toHandle(Stored account) {
            return new CoinsAccountHandleStub(account.id(), account.student(), account.cohort(), account.active(),
                    account.balance(), account.reserved());
        }
    }

    /**
     * Collecting outbox double that simulates a failing broker write. Transaction-aware like the
     * real table, as the idempotency double is: a message is visible inside the transaction that
     * wrote it and disappears if that transaction rolls back.
     */
    public final class TestCoinsOutboxPort implements OutboxEventPort {
        private final List<OutboxMessage> messages = new ArrayList<>();
        private final List<OutboxMessage> resent = new ArrayList<>();
        private boolean failOnAppend;

        @Override
        public void append(OutboxMessage message) {
            failIfUnavailable();
            messages.add(message);
            removeOnRollback(messages, message);
        }

        @Override
        public void resend(OutboxMessage message) {
            failIfUnavailable();
            resent.add(message);
            removeOnRollback(resent, message);
        }

        @Override
        public void appendGlobal(OutboxMessage message) {
            throw new UnsupportedOperationException("coins never write global events");
        }

        private void failIfUnavailable() {
            if (failOnAppend) {
                throw new IllegalStateException("outbox unavailable");
            }
        }

        private void removeOnRollback(List<OutboxMessage> target, OutboxMessage message) {
            if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                return;
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        target.remove(message);
                    }
                }
            });
        }

        public List<OutboxMessage> messages() {
            return messages;
        }

        /** Replies requeued with their original eventId, apart from the ones appended. */
        public List<OutboxMessage> resent() {
            return resent;
        }

        public void reset() {
            messages.clear();
            resent.clear();
            failOnAppend = false;
        }

        public void failOnAppend(boolean enabled) {
            this.failOnAppend = enabled;
        }
    }

    /**
     * In-memory idempotency double mirroring Persona 8's ProcessedEventRepository semantics.
     * Transaction-aware like the real table: a rollback of the caller transaction undoes the
     * registration and the saved payload, so a redelivery can reprocess the event.
     */
    public final class TestCoinsIdempotencyPort implements ProcessedEventRepository {
        private final Map<String, String> resultPayloads = new HashMap<>();
        private final java.util.Set<String> registered = new java.util.HashSet<>();

        @Override
        public int registerIfAbsent(String eventId, String eventType, String sourceService) {
            if (!registered.add(eventId)) {
                return 0;
            }
            onRollback(() -> {
                registered.remove(eventId);
                resultPayloads.remove(eventId);
            });
            return 1;
        }

        @Override
        public int saveResultPayload(String eventId, String resultPayload) {
            if (!registered.contains(eventId)) {
                return 0;
            }
            String previous = resultPayloads.put(eventId, resultPayload);
            onRollback(() -> {
                if (previous == null) {
                    resultPayloads.remove(eventId);
                } else {
                    resultPayloads.put(eventId, previous);
                }
            });
            return 1;
        }

        private void onRollback(Runnable undo) {
            if (!TransactionSynchronizationManager.isSynchronizationActive()) {
                return;
            }
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status == STATUS_ROLLED_BACK) {
                        undo.run();
                    }
                }
            });
        }

        @Override
        public Optional<String> findResultPayload(String eventId) {
            return Optional.ofNullable(resultPayloads.get(eventId));
        }

        public void clear() {
            registered.clear();
            resultPayloads.clear();
        }
    }
}
