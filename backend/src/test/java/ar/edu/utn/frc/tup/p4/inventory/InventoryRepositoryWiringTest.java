package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The inventory repository as the real application wires it. The persistence
 * tests build it by hand, so they cannot notice that nothing registers it as a
 * bean: with a query or writer flag on, the app would fail to start.
 * <p>It has its own in-memory H2 database. Every other {@code @SpringBootTest} shares
 * {@code jdbc:h2:mem:test} and Hibernate runs {@code create-drop}, so when Spring evicts one of
 * those contexts from its cache (it keeps at most 32) the context's close drops the schema while
 * this test, reusing a cached context, is still running: "Table INVENTORY_ITEMS not found",
 * depending on the order the classes run. {@code DB_CLOSE_DELAY=-1} keeps this database alive
 * for as long as the JVM runs, so nothing else can empty it.
 */
@SpringBootTest(properties = "spring.datasource.url="
        + "jdbc:h2:mem:inventory_wiring;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
class InventoryRepositoryWiringTest {

    @Autowired
    private InventoryItemRepository repository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @Autowired
    private InventoryAccountLifecycleService lifecycleService;
    @Autowired
    private ApplicationContext context;

    @Test
    void theLifecycleServiceExistsWithEveryInventoryFlagOff() {
        assertNotNull(lifecycleService);
        assertTrue(context.getBeansOfType(InventoryItemService.class).isEmpty(),
                "the writer service is behind its flag; the lifecycle service must not be");
    }

    @Test
    void theLifecycleServiceNormalizesTheItemsOfAnAccountThroughTheApplicationsOwnJpaSetup() {
        UUID account = UUID.randomUUID();
        InventoryItemEntity item = InventoryItemEntity.create(account, "wiring-test",
                new ItemSnapshot("ITEM-PLACEHOLDER-1", "Escudo", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-life", 1, null, null, null, null, true));
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.executeWithoutResult(status -> {
            repository.insert(item);
            item.equip(EquipmentRow.PRACTICAL);
        });

        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(account));

        InventoryItemEntity back = repository.findById(item.getId()).orElseThrow();
        assertEquals(ItemStatus.AVAILABLE, back.getStatus());
        assertFalse(back.isActive());
    }

    @Test
    void theRepositoryIsABeanOfTheApplicationContext() {
        assertNotNull(repository);
    }

    @Test
    void itWritesAndReadsThroughTheApplicationsOwnJpaSetup() {
        UUID account = UUID.randomUUID();
        InventoryItemEntity item = InventoryItemEntity.create(account, "wiring-test",
                new ItemSnapshot("ITEM-PLACEHOLDER-1", "Escudo", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-wiring", 1, null, null, null, null, true));

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> repository.insert(item));

        InventoryItemEntity back = repository.findById(item.getId()).orElseThrow();
        assertEquals(account, back.getAccountId());
        assertEquals(ItemStatus.AVAILABLE, back.getStatus());
        assertEquals(1, repository.findViewsByAccountId(account).size());
    }
}
