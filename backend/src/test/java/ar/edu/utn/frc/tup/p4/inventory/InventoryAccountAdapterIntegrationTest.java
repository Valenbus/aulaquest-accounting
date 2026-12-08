package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryAccountAdapter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.support.TestOrganizationExtension;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The inventory account adapter over Persona 1's real accounts module, both
 * built by the application's own Spring context: no double on either side.
 * <p>It has its own in-memory H2 database. Every other {@code @SpringBootTest} shares
 * {@code jdbc:h2:mem:test} and Hibernate runs {@code create-drop}, so when Spring evicts one of
 * those contexts from its cache (it keeps at most 32) the context's close drops the schema while
 * this test, reusing a cached context, is still running: "Table STUDENT_ACCOUNTS not found",
 * depending on the order the classes run. {@code DB_CLOSE_DELAY=-1} keeps this database alive
 * for as long as the JVM runs, so nothing else can empty it.
 */
@SpringBootTest(properties = "spring.datasource.url="
        + "jdbc:h2:mem:inventory_account_adapter;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE")
@ExtendWith(TestOrganizationExtension.class)
class InventoryAccountAdapterIntegrationTest {

    @Autowired
    private InventoryAccountAdapter adapter;
    @Autowired
    private AccountAccessService accountAccess;
    @Autowired
    private PlatformTransactionManager transactionManager;

    private final TransactionTemplate transaction() {
        return new TransactionTemplate(transactionManager);
    }

    @Test
    void readsAndLocksReachTheSameRealAccountTheFacadeCreated() {
        String studentId = UUID.randomUUID().toString();
        String cohortId = UUID.randomUUID().toString();
        UUID accountId = transaction().execute(status ->
                accountAccess.create(new AccountKey(studentId, cohortId), "enrollment-1", "creator-1")
                        .getAccountId());

        InventoryAccountHandle byKey = adapter.findOptionalByKey(studentId, cohortId).orElseThrow();
        assertEquals(accountId, byKey.getAccountId());
        assertTrue(byKey.isActive());

        InventoryAccountHandle byId = adapter.findByAccountId(accountId).orElseThrow();
        assertEquals(studentId, byId.getStudentId());
        assertEquals(cohortId, byId.getCourseCohortId());

        InventoryAccountHandle locked = transaction().execute(status -> adapter.lockByKey(studentId, cohortId));
        assertEquals(accountId, locked.getAccountId());
    }

    @Test
    void aMissingAccountIsEmptyForReadsAndThrowsForTheLock() {
        String studentId = UUID.randomUUID().toString();
        String cohortId = "ghost-cohort";

        assertTrue(adapter.findOptionalByKey(studentId, cohortId).isEmpty());
        assertTrue(adapter.findByAccountId(UUID.randomUUID()).isEmpty());
        assertThrows(AccountNotFoundException.class, () ->
                transaction().execute(status -> adapter.lockByKey(studentId, cohortId)));
    }

    @Test
    void theAdapterNeverWritesBackToTheAccountItReads() {
        String studentId = UUID.randomUUID().toString();
        String cohortId = UUID.randomUUID().toString();
        transaction().executeWithoutResult(status -> {
            StudentAccount created = accountAccess.create(new AccountKey(studentId, cohortId), "enrollment-1",
                    "creator-1");
            entityOf(created).setCurrentLives(5);
            entityOf(created).setReservedLives(2);
            accountAccess.saveLocked(created);
        });

        InventoryAccountHandle handle = adapter.findOptionalByKey(studentId, cohortId).orElseThrow();
        assertEquals(5, handle.getCurrentLives());
        assertEquals(2, handle.getReservedLives());

        StudentAccount reread = accountAccess.findByKey(new AccountKey(studentId, cohortId));
        assertEquals(5, reread.getCurrentLives());
        assertEquals(2, reread.getReservedLives());
    }

    @Test
    void theHandleReadsTheRealBalancesAndDerivesTheAvailableOne() {
        String studentId = UUID.randomUUID().toString();
        String cohortId = UUID.randomUUID().toString();
        transaction().executeWithoutResult(status -> {
            StudentAccount created = accountAccess.create(new AccountKey(studentId, cohortId), "enrollment-1",
                    "creator-1");
            entityOf(created).setTotalBalance(new BigDecimal("500.00"));
            entityOf(created).setReservedBalance(new BigDecimal("120.50"));
            accountAccess.saveLocked(created);
        });

        InventoryAccountHandle handle = adapter.findOptionalByKey(studentId, cohortId).orElseThrow();

        assertEquals(0, new BigDecimal("500.00").compareTo(handle.getTotalBalance()));
        assertEquals(0, new BigDecimal("120.50").compareTo(handle.getReservedBalance()));
        assertEquals(0, new BigDecimal("379.50").compareTo(handle.getAvailableBalance()));
    }

    @Test
    void findByAccountIdOfAMissingAccountInsideATransactionIsEmptyAndCommits() {
        // #590: it caught the AccountNotFoundException of findById, which had
        // already marked the shared transaction rollback-only, so the commit threw
        // UnexpectedRollbackException. findOptionalById never throws on a miss.
        Optional<InventoryAccountHandle> missing =
                transaction().execute(status -> adapter.findByAccountId(UUID.randomUUID()));

        assertTrue(missing.isEmpty());
    }
}
