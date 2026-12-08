package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountReservationsRemainException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountDeactivationResourcesImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.AccountInventoryLifecycleAdapter;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The inventory adapter driven by Persona 1's real deactivation orchestration
 * over real persistence. The coin and life ports are the only stand-ins:
 * their implementations belong to other people.
 */
@SpringBootTest
@Import(AccountInventoryLifecycleIntegrationTest.TransitionRows.class)
class AccountInventoryLifecycleIntegrationTest {

    /** H2 has no ON DUPLICATE KEY: the registry of item transitions is kept in memory here. */
    @TestConfiguration
    static class TransitionRows {
        @Bean
        @Primary
        InventoryItemTransitionRepository inMemoryTransitions() {
            return new InMemoryItemTransitions();
        }
    }

    private static final AccountDeactivationContext UNENROLLED =
            AccountDeactivationContext.unenrolled("event-unenrolled", "courses");

    @Autowired
    private InventoryItemRepository repository;
    @Autowired
    private InventoryAccountLifecycleService lifecycle;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private EntityManager entityManager;

    private TransactionTemplate transaction;
    private AccountInventoryLifecycleAdapter adapter;
    private AccountDeactivationResourcesImpl deactivation;
    private UUID accountId;
    private UUID equippedId;
    private UUID reservedId;
    private UUID availableId;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        adapter = new AccountInventoryLifecycleAdapter(lifecycle);
        deactivation = new AccountDeactivationResourcesImpl(
                providerOf(AccountCoinReservationsPort.class, (account, context) -> { }),
                providerOf(AccountLifeReservationsPort.class, (account, context) -> { }),
                providerOf(AccountInventoryPort.class, flushing(adapter)));
        accountId = UUID.randomUUID();

        InventoryItemEntity equipped = newItem("ord-equipped");
        InventoryItemEntity reserved = newItem("ord-reserved");
        InventoryItemEntity available = newItem("ord-available");
        transaction.executeWithoutResult(status -> {
            repository.insert(equipped);
            repository.insert(reserved);
            repository.insert(available);
            equipped.equip(EquipmentRow.PRACTICAL);
            reserved.equip(EquipmentRow.PRACTICAL);
            reserved.reserve("challenge-1");
        });
        equippedId = equipped.getId();
        reservedId = reserved.getId();
        availableId = available.getId();
    }

    @Test
    void releasingAnAccountPutsItsItemsBackToAvailableAndInactiveInOneTransaction() {
        transaction.executeWithoutResult(status -> deactivation.release(account(BigDecimal.ZERO, 0), UNENROLLED));

        for (UUID id : new UUID[] {equippedId, reservedId, availableId}) {
            InventoryItemEntity back = repository.findById(id).orElseThrow();
            assertEquals(ItemStatus.AVAILABLE, back.getStatus());
            assertFalse(back.isActive());
        }
    }

    @Test
    void whenReservationsRemainTheWholeTransactionRollsBackIncludingTheItems() {
        assertThrows(AccountReservationsRemainException.class, () -> transaction.executeWithoutResult(
                status -> deactivation.release(account(BigDecimal.TEN, 0), UNENROLLED)));

        assertEquals(ItemStatus.EQUIPPED, repository.findById(equippedId).orElseThrow().getStatus());
        assertEquals(ItemStatus.RESERVED, repository.findById(reservedId).orElseThrow().getStatus());
        for (UUID id : new UUID[] {equippedId, reservedId, availableId}) {
            assertTrue(repository.findById(id).orElseThrow().isActive());
        }
    }

    @Test
    void reactivationMakesTheItemsActiveAgain() {
        transaction.executeWithoutResult(status -> deactivation.release(account(BigDecimal.ZERO, 0), UNENROLLED));

        transaction.executeWithoutResult(status -> adapter.reactivate(account(BigDecimal.ZERO, 0)));

        for (UUID id : new UUID[] {equippedId, reservedId, availableId}) {
            InventoryItemEntity back = repository.findById(id).orElseThrow();
            assertTrue(back.isActive());
            assertEquals(ItemStatus.AVAILABLE, back.getStatus());
        }
    }

    /** Flushes after the adapter, so a later failure has real writes to roll back. */
    private AccountInventoryPort flushing(AccountInventoryPort delegate) {
        return new AccountInventoryPort() {
            @Override
            public void deactivate(StudentAccount lockedAccount) {
                delegate.deactivate(lockedAccount);
                entityManager.flush();
            }

            @Override
            public void reactivate(StudentAccount lockedAccount) {
                delegate.reactivate(lockedAccount);
                entityManager.flush();
            }
        };
    }

    private StudentAccount account(BigDecimal reservedBalance, int reservedLives) {
        StudentAccount account = mock(StudentAccount.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(account.getReservedBalance()).thenReturn(reservedBalance);
        when(account.getReservedLives()).thenReturn(reservedLives);
        return account;
    }

    private InventoryItemEntity newItem(String orderId) {
        return InventoryItemEntity.create(accountId, "lifecycle-test",
                new ItemSnapshot("ITEM-PLACEHOLDER-1", "Escudo", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, orderId, 1, null, null, null, null, true));
    }

    /**
     * Same trick as person 1's package-private {@code TestProviders} (accounts test package,
     * out of reach from here): a single-bean factory standing in for the real DI container.
     */
    private static <T> ObjectProvider<T> providerOf(Class<T> type, T bean) {
        return new StaticListableBeanFactory(Map.of("bean", bean)).getBeanProvider(type);
    }
}
