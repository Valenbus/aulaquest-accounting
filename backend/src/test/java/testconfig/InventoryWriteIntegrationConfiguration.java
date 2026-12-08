package testconfig;

import ar.edu.utn.frc.tup.p4.authz.AuthzProperties;
import ar.edu.utn.frc.tup.p4.authz.DecisionLogger;
import ar.edu.utn.frc.tup.p4.authz.LegacyAuthorization;
import ar.edu.utn.frc.tup.p4.authz.PermissionCache;
import ar.edu.utn.frc.tup.p4.authz.PermissionEvaluator;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryAccountLifecycleServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransitionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.ItemConfirmedHandlerImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryQueryServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Test-only inventory context with real H2 persistence and in-memory port
 * doubles. Persona 1 and 8 provide production implementations; these doubles
 * only stand in for their published contracts until their branches reach
 * develop. Lives outside the component-scanned package so the full Spring Boot
 * context never picks it up.
 */
@Configuration
public class InventoryWriteIntegrationConfiguration {

    /** In-memory accounts shared by the account port double. */
    private final TestInventoryAccountPort accounts = new TestInventoryAccountPort();
    /** Collecting outbox double that can fail on demand. */
    private final TestInventoryOutboxPort outbox = new TestInventoryOutboxPort();
    /** In-memory idempotency double shared by the handlers. */
    private final TestInventoryIdempotencyPort idempotency = new TestInventoryIdempotencyPort();
    /** Identity double shared by the query service. */
    private final TestInventoryIdentityPort identity = new TestInventoryIdentityPort();

    @Bean
    public ObjectMapper objectMapper() {
        return new MappersConfig().objectMapper().registerModule(new JavaTimeModule());
    }

    @Bean
    public TestInventoryAccountPort testInventoryAccountPort() {
        return accounts;
    }

    @Bean
    public TestInventoryOutboxPort testInventoryOutboxPort() {
        return outbox;
    }

    @Bean
    public TestInventoryIdempotencyPort testInventoryIdempotencyPort() {
        return idempotency;
    }

    @Bean
    public TestInventoryIdentityPort testInventoryIdentityPort() {
        return identity;
    }

    @Bean
    public AuthzProperties authzProperties() {
        return new AuthzProperties();
    }

    @Bean
    public PermissionEvaluator permissionEvaluator(AuthzProperties properties) {
        // No permission source here: with authz off the legacy roles of the
        // Gateway headers decide, exactly as they do in production today.
        return new PermissionEvaluator(properties,
                new PermissionCache(userId -> null, Clock.systemUTC(), properties.getCache()),
                LegacyAuthorization.headerRoles(), new DecisionLogger());
    }

    @Bean
    public InventoryQueryService inventoryQueryService(InventoryItemRepository repository,
                                                       TestInventoryAccountPort accountPort,
                                                       TestInventoryIdentityPort identityPort,
                                                       PermissionEvaluator permissionEvaluator,
                                                       AuthzProperties authzProperties) {
        return new InventoryQueryServiceImpl(repository, accountPort, identityPort, new AuditLogger(),
                permissionEvaluator, authzProperties);
    }

    @Bean
    public InMemoryItemTransitions inMemoryItemTransitions() {
        return new InMemoryItemTransitions();
    }

    @Bean
    public InventoryItemTransitionService inventoryItemTransitionService(InMemoryItemTransitions rows) {
        // The table and its ON DUPLICATE KEY live in MySQL: H2 keeps the rows in memory.
        return new InventoryItemTransitionServiceImpl(rows);
    }

    @Bean
    public InventoryAccountLifecycleService inventoryAccountLifecycleService(InventoryItemRepository repository,
                                                                             InventoryItemTransitionService transitions) {
        return new InventoryAccountLifecycleServiceImpl(repository, transitions);
    }

    @Bean
    public InventoryItemService inventoryItemService(InventoryItemRepository repository,
                                                     TestInventoryAccountPort accountPort,
                                                     TestInventoryOutboxPort outboxPort, ObjectMapper mapper,
                                                     InventoryItemTransitionService transitions) {
        // No order is revoked in these tests: the table lives in MySQL, covered by the Kafka integration test.
        RevokedOrderRepository noRevokedOrders = new RevokedOrderRepository() {
            @Override
            public boolean registerIfAbsent(UUID accountId, String orderId, String revokeReason, String eventId) {
                return true;
            }

            @Override
            public boolean isRevoked(UUID accountId, String orderId) {
                return false;
            }
        };
        return new InventoryItemServiceImpl(repository, accountPort, outboxPort, mapper,
                new InventoryMetrics(new SimpleMeterRegistry()), new AuditLogger(), noRevokedOrders, transitions,
                java.time.Clock.systemUTC());
    }

    @Bean
    public TestInventoryPurchasePort inventoryPurchasePort() {
        return new TestInventoryPurchasePort();
    }

    @Bean
    public InventoryItemTransactionService inventoryItemTransactionService(InventoryItemRepository repository,
                                                                           TestInventoryAccountPort accountPort,
                                                                           ObjectMapper mapper,
                                                                           InventoryPurchasePort purchasePort) {
        return new InventoryItemTransactionServiceImpl(repository, accountPort, mapper,
                new InventoryMetrics(new SimpleMeterRegistry()), purchasePort,
                java.time.Clock.systemUTC());
    }

    @Bean
    public ItemConfirmedHandler itemConfirmedHandler(TestInventoryIdempotencyPort idempotencyPort,
                                                     InventoryItemService itemService) {
        return new ItemConfirmedHandlerImpl(idempotencyPort, itemService, new AuditLogger());
    }

    /** Purchase status per order; every purchase is paid until a test says otherwise. */
    public static final class TestInventoryPurchasePort implements InventoryPurchasePort {
        private final Map<String, PurchaseStatus> byOrder = new HashMap<>();

        /**
         * Sets the status of an order.
         * @param orderId the order
         * @param status its payment status
         */
        public void set(String orderId, PurchaseStatus status) {
            byOrder.put(orderId, status);
        }

        @Override
        public PurchaseStatus statusOf(UUID accountId, String orderId) {
            return byOrder.getOrDefault(orderId, PurchaseStatus.CONFIRMED);
        }
    }

    /** Mutable account store for the read/lock boundary of person 1. */
    public final class TestInventoryAccountPort implements InventoryAccountPort {
        private final Map<AccountKey, Stored> stored = new HashMap<>();

        private record AccountKey(String studentId, String courseCohortId) {
        }

        private record Stored(UUID id, String student, String cohort, boolean active, int currentLives,
                              int reservedLives, BigDecimal totalBalance, BigDecimal reservedBalance) {
        }

        @Override
        public Optional<InventoryAccountHandle> findOptionalByKey(String studentId, String courseCohortId) {
            Stored account = stored.get(new AccountKey(studentId, courseCohortId));
            return account == null ? Optional.empty() : Optional.of(toHandle(account));
        }

        @Override
        public InventoryAccountHandle lockByKey(String studentId, String courseCohortId) {
            Stored account = stored.get(new AccountKey(studentId, courseCohortId));
            if (account == null) {
                throw new AccountNotFoundException(studentId, courseCohortId);
            }
            return toHandle(account);
        }

        @Override
        public Optional<InventoryAccountHandle> findByAccountId(UUID accountId) {
            return stored.values().stream()
                    .filter(candidate -> candidate.id().equals(accountId))
                    .findFirst()
                    .map(this::toHandle);
        }

        public void seed(UUID accountId, String studentId, String courseCohortId, boolean active) {
            seed(accountId, studentId, courseCohortId, active, 0, 0);
        }

        public void seed(UUID accountId, String studentId, String courseCohortId, boolean active,
                         int currentLives, int reservedLives) {
            seed(accountId, studentId, courseCohortId, active, currentLives, reservedLives, BigDecimal.ZERO,
                    BigDecimal.ZERO);
        }

        public void seed(UUID accountId, String studentId, String courseCohortId, boolean active,
                         int currentLives, int reservedLives, BigDecimal totalBalance, BigDecimal reservedBalance) {
            stored.put(new AccountKey(studentId, courseCohortId),
                    new Stored(accountId, studentId, courseCohortId, active, currentLives, reservedLives,
                            totalBalance, reservedBalance));
        }

        private InventoryAccountHandle toHandle(Stored account) {
            return new ar.edu.utn.frc.tup.p4.inventory.InventoryAccountHandleStub(account.id(), account.student(),
                    account.cohort(), account.active(), account.currentLives(), account.reservedLives(),
                    account.totalBalance(), account.reservedBalance());
        }
    }

    /** Collecting outbox double that simulates a failing broker write. */
    public final class TestInventoryOutboxPort implements OutboxEventPort {
        private final List<OutboxMessage> messages = new ArrayList<>();
        private boolean failOnAppend;

        @Override
        public void append(OutboxMessage message) {
            if (failOnAppend) {
                throw new IllegalStateException("outbox unavailable");
            }
            messages.add(message);
        }

        @Override
        public void appendGlobal(OutboxMessage message) {
            throw new UnsupportedOperationException("inventory never writes global events");
        }

        @Override
        public void resend(OutboxMessage message) {
            throw new UnsupportedOperationException("inventory replies go through CommandReplyProcessor");
        }

        public List<OutboxMessage> messages() {
            return messages;
        }

        public void reset() {
            messages.clear();
            failOnAppend = false;
        }

        public void failOnAppend(boolean enabled) {
            this.failOnAppend = enabled;
        }
    }

    /** In-memory idempotency double mirroring Persona 8's ProcessedEventRepository semantics. */
    public final class TestInventoryIdempotencyPort implements ProcessedEventRepository {
        private final Map<String, String> resultPayloads = new HashMap<>();
        private final java.util.Set<String> registered = new java.util.HashSet<>();

        @Override
        public int registerIfAbsent(String eventId, String eventType, String sourceService) {
            return registered.add(eventId) ? 1 : 0;
        }

        @Override
        public int saveResultPayload(String eventId, String resultPayload) {
            if (!registered.contains(eventId)) {
                return 0;
            }
            resultPayloads.put(eventId, resultPayload);
            return 1;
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

    /** Identity double: the test decides who the authenticated caller is, or that there is none. */
    public final class TestInventoryIdentityPort implements InventoryIdentityPort {
        private InventoryActor actor;

        @Override
        public Optional<InventoryActor> currentActor() {
            return Optional.ofNullable(actor);
        }

        public void actAs(String subjectId, InventoryRole... roles) {
            this.actor = new InventoryActor(subjectId, java.util.Set.of(roles));
            // The permission evaluator reads the caller from the Gateway
            // headers, so the double publishes the same roles there.
            MockHttpServletRequest request = new MockHttpServletRequest();
            request.addHeader("X-Principal-Type", "user");
            request.addHeader("X-User-Id", UUID.randomUUID().toString());
            request.addHeader("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
            request.addHeader("X-User-Roles", java.util.Arrays.stream(roles)
                    .map(Enum::name).collect(Collectors.joining(",")));
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        }

        public void anonymous() {
            this.actor = null;
            RequestContextHolder.resetRequestAttributes();
        }
    }
}
