package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountDeactivationResourcesImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.AccountInventoryLifecycleAdapter;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import ar.edu.utn.frc.tup.p4.support.TestOrganizationExtension;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures.createItemInstance;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full inventory-over-accounts chain with only the pieces Entrega F owns
 * real: person 1's {@code AccountAccessService}, the F3 account read port,
 * the real writer service, and the F1/F2 lifecycle pair. Two things stay
 * doubled here, {@code @Primary} over the real adapters that exist now, both
 * for infrastructure reasons unrelated to Entrega F: the outbox row's
 * {@code created_datetime} is DB-default-only (never set by Hibernate), which
 * only real MySQL provides — H2 rejects the insert, so this {@code @SpringBootTest}
 * cannot exercise {@code OutboxEventInventoryOutboxAdapter} directly; that
 * needs a MySQL/Testcontainers test instead. Same reasoning for the coin/life
 * reservation lambdas: lives already has a real adapter
 * ({@code LifeHoldDeactivationAdapter}, person 6); it stays doubled here too
 * because coins still does not, and {@code app.accounts.lifecycle-enabled}
 * only turns both on together. Released as no-ops on a fresh account with
 * nothing reserved, so the deactivate/reactivate steps call the real
 * inventory adapter directly, in the exact order
 * {@code AccountLifecycleServiceImpl} uses in production.
 */
@SpringBootTest
@Import(InventoryAccountEndToEndTest.MessagingDoubles.class)
@TestPropertySource(properties = "app.inventory.writer.enabled=true")
@ExtendWith(TestOrganizationExtension.class)
class InventoryAccountEndToEndTest {
    private static final AccountDeactivationContext UNENROLLED =
            AccountDeactivationContext.unenrolled("event-unenrolled", "courses");

    private static final String SINGLE_CHARGE_ITEM = "ITEM-PLACEHOLDER-1";

    @Autowired
    private AccountAccessService accountAccess;
    @Autowired
    private InventoryAccountPort inventoryAccountPort;
    @Autowired
    private InventoryItemService itemService;
    @Autowired
    private InventoryItemTransactionService transactionService;
    @Autowired
    private InventoryAccountLifecycleService lifecycleService;
    @Autowired
    private InventoryItemRepository itemRepository;
    @Autowired
    private MessagingDoubles.TestOutbox outbox;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private String studentId;
    private String cohortId;
    private UUID accountId;

    @BeforeEach
    void setUp() {
        // TestOutbox is a singleton Spring bean shared by every test method in this
        // class; without clearing it, a message from an earlier test would let a
        // later assertion pass even if this test published nothing itself.
        outbox.clear();
        studentId = UUID.randomUUID().toString();
        cohortId = UUID.randomUUID().toString();
        accountId = transaction().execute(status ->
                accountAccess.create(new AccountKey(studentId, cohortId), "enrollment-1", "creator-1")
                        .getAccountId());
    }

    @Test
    void creditingAnItemThroughTheRealWriterUsesTheRealAccountAdapterToFindTheAccount() {
        InventoryItemEntity credited = transaction().execute(status -> createItemInstance(itemService, "evt-credit-1",
                new ItemConfirmed(studentId, cohortId, "ord-1", SINGLE_CHARGE_ITEM, "Escudo", "SHIELD",
                        "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE)));

        assertEquals(accountId, credited.getAccountId());
        assertEquals(ItemStatus.AVAILABLE, credited.getStatus());
        assertTrue(outbox.messages().stream().anyMatch(m -> "ITEM_CREDITED".equals(m.getEventType())));
    }

    @Test
    void deactivatingTheRealAccountReachesTheRealInventoryLifecycleThroughF1AndF2() {
        UUID itemId = creditAndEquipOneItem();

        deactivate();

        InventoryItemEntity item = itemRepository.findById(itemId).orElseThrow();
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertFalse(item.isActive());
        InventoryAccountHandle handle = inventoryAccountPort.findOptionalByKey(studentId, cohortId).orElseThrow();
        assertFalse(handle.isActive());
    }

    @Test
    void reactivatingTheRealAccountMakesTheItemActiveAgainThroughF1AndF2() {
        UUID itemId = creditAndEquipOneItem();
        deactivate();

        reactivate();

        InventoryItemEntity item = itemRepository.findById(itemId).orElseThrow();
        assertTrue(item.isActive());
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        InventoryAccountHandle handle = inventoryAccountPort.findOptionalByKey(studentId, cohortId).orElseThrow();
        assertTrue(handle.isActive());
    }

    private UUID creditAndEquipOneItem() {
        InventoryItemEntity credited = transaction().execute(status -> createItemInstance(itemService, "evt-credit-2",
                new ItemConfirmed(studentId, cohortId, "ord-2", SINGLE_CHARGE_ITEM, "Escudo", "SHIELD",
                        "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE)));
        EquipResult equipped = transaction().execute(status -> transactionService.equipItems("evt-equip-1",
                new ItemEquipRequested(studentId, cohortId, List.of(credited.getId()), EquipmentRow.PRACTICAL)));
        assertEquals(List.of(credited.getId()), equipped.equipped());
        return credited.getId();
    }

    /** Same call order as {@code AccountLifecycleServiceImpl.unenroll}, minus the parts outside Entrega F. */
    private void deactivate() {
        AccountDeactivationResourcesImpl deactivation = new AccountDeactivationResourcesImpl(
                providerOf(AccountCoinReservationsPort.class, (account, context) -> { }),
                providerOf(AccountLifeReservationsPort.class, (account, context) -> { }),
                providerOf(AccountInventoryPort.class, new AccountInventoryLifecycleAdapter(lifecycleService)));
        transaction().executeWithoutResult(status -> {
            StudentAccount locked = accountAccess.lockByKey(new AccountKey(studentId, cohortId));
            deactivation.release(locked, UNENROLLED);
            locked.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.now());
            accountAccess.saveLocked(locked);
        });
    }

    /** Same call order as {@code AccountLifecycleServiceImpl.enroll}'s reactivation branch. */
    private void reactivate() {
        AccountInventoryLifecycleAdapter adapter = new AccountInventoryLifecycleAdapter(lifecycleService);
        transaction().executeWithoutResult(status -> {
            StudentAccount locked = accountAccess.lockByKey(new AccountKey(studentId, cohortId));
            locked.reactivate("enrollment-1");
            adapter.reactivate(locked);
            accountAccess.saveLocked(locked);
        });
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    /**
     * Same trick as person 1's package-private {@code TestProviders}: a single-bean factory
     * standing in for the real DI container.
     */
    private static <T> ObjectProvider<T> providerOf(Class<T> type, T bean) {
        return new StaticListableBeanFactory(Map.of("bean", bean)).getBeanProvider(type);
    }

    /**
     * Messaging doubles, {@code @Primary} over the real adapters that exist now
     * (see the class Javadoc for why this test still needs them).
     */
    @TestConfiguration
    static class MessagingDoubles {

        @Bean
        @Primary
        TestOutbox testOutbox() {
            return new TestOutbox();
        }

        @Bean
        @Primary
        TestIdempotency testIdempotency() {
            return new TestIdempotency();
        }

        /** The item ledger insert is ON DUPLICATE KEY UPDATE, which H2 does not parse: kept in memory here. */
        @Bean
        @Primary
        InventoryItemTransitionRepository inMemoryItemTransitions() {
            return new InMemoryItemTransitions();
        }

        /** The revoked_orders table and its FOR SHARE read live in MySQL (H2 has neither): no order is revoked here. */
        @Bean
        @Primary
        RevokedOrderRepository noRevokedOrders() {
            return new RevokedOrderRepository() {
                @Override
                public boolean registerIfAbsent(UUID accountId, String orderId, String revokeReason,
                                                String eventId) {
                    return true;
                }

                @Override
                public boolean isRevoked(UUID accountId, String orderId) {
                    return false;
                }
            };
        }

        /** Collecting outbox double; only proves the writer actually published something. */
        static final class TestOutbox implements OutboxEventPort {
            private final List<OutboxMessage> messages = new ArrayList<>();

            @Override
            public void append(OutboxMessage message) {
                messages.add(message);
            }

            @Override
            public void appendGlobal(OutboxMessage message) {
                throw new UnsupportedOperationException("no global events here");
            }

            @Override
            public void resend(OutboxMessage message) {
                throw new UnsupportedOperationException("no replies here");
            }

            List<OutboxMessage> messages() {
                return messages;
            }

            void clear() {
                messages.clear();
            }
        }

        /** In-memory idempotency double mirroring person 8's registerIfAbsent semantics. */
        static final class TestIdempotency implements ProcessedEventRepository {
            private final Set<String> registered = new HashSet<>();

            @Override
            public int registerIfAbsent(String eventId, String eventType, String sourceService) {
                return registered.add(eventId) ? 1 : 0;
            }

            @Override
            public int saveResultPayload(String eventId, String resultPayload) {
                return registered.contains(eventId) ? 1 : 0;
            }

            @Override
            public Optional<String> findResultPayload(String eventId) {
                return Optional.empty();
            }
        }
    }
}
