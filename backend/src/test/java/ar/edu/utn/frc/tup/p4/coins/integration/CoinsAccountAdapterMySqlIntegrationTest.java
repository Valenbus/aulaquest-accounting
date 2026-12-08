package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.coins.CoinsAccountHandleStub;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * G1: the real coins account adapter over Persona 1's AccountAccessService, against MySQL.
 */
class CoinsAccountAdapterMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    @Autowired
    private CoinsAccountPort accountPort;

    private UUID createAccount(String cohort) {
        return createAccount(UUID.randomUUID().toString(), cohort);
    }

    @Test
    @DisplayName("a balance set on a locked handle and saved is persisted on commit")
    void lockedWriteCommits() {
        UUID id = createAccount(UUID.randomUUID().toString());

        transactionTemplate.executeWithoutResult(status -> {
            CoinsAccountHandle account = accountPort.lockById(id);
            entityOf(account).setTotalBalance(account.getTotalBalance().add(new BigDecimal("25.00")));
            accountPort.saveLocked(account);
        });

        assertEquals(0, new BigDecimal("25.00").compareTo(persistedBalance(id)));
    }

    @Test
    @DisplayName("a rollback of the caller transaction discards the balance change")
    void callerRollbackDiscardsWrite() {
        UUID id = createAccount(UUID.randomUUID().toString());

        transactionTemplate.executeWithoutResult(status -> {
            CoinsAccountHandle account = accountPort.lockById(id);
            entityOf(account).setTotalBalance(new BigDecimal("99.00"));
            accountPort.saveLocked(account);
            status.setRollbackOnly();
        });

        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(id)));
    }

    @Test
    @DisplayName("the handle exposes the account key and state from Persona 1")
    void handleMapsAccountData() {
        String cohort = UUID.randomUUID().toString();
        UUID id = createAccount(cohort);

        CoinsAccountHandle account = transactionTemplate.execute(status -> accountPort.findById(id));

        assertEquals(id, account.getAccountId());
        assertEquals(cohort, account.getCourseCohortId());
        assertTrue(account.isActive());
        assertEquals(0, BigDecimal.ZERO.compareTo(account.getReservedBalance()));
    }

    @Test
    @DisplayName("a read handle cannot change the balance")
    void readHandleIsNotWritable() {
        UUID id = createAccount(UUID.randomUUID().toString());

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status ->
                accountPort.findById(id).moveBalance(BigDecimal.TEN)));
    }

    @Test
    @DisplayName("locking outside a transaction fails instead of opening one")
    void lockRequiresCallerTransaction() {
        UUID id = createAccount(UUID.randomUUID().toString());

        assertThrows(IllegalTransactionStateException.class, () -> accountPort.lockById(id));
    }

    @Test
    @DisplayName("a handle not issued by the adapter is rejected on save")
    void foreignHandleIsRejected() {
        CoinsAccountHandle foreign = new CoinsAccountHandleStub(UUID.randomUUID(), "s", "c", true,
                BigDecimal.ZERO, BigDecimal.ZERO);

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status ->
                accountPort.saveLocked(foreign)));
    }

    @Test
    @DisplayName("a missing account throws Persona 1's canonical exception")
    void missingAccountThrowsCanonicalException() {
        UUID missing = UUID.randomUUID();

        assertThrows(AccountNotFoundException.class, () -> accountPort.findById(missing));
    }

    @Test
    @DisplayName("account lookup by key returns the id, or empty without throwing")
    void findAccountIdByKey() {
        String cohort = UUID.randomUUID().toString();
        UUID id = createAccount(cohort);
        String student = transactionTemplate.execute(status -> accountPort.findById(id).getStudentId());

        assertEquals(id, accountPort.findAccountIdByKey(student, cohort).orElseThrow());
        assertFalse(accountPort.findAccountIdByKey(student, UUID.randomUUID().toString()).isPresent());
    }

    @Test
    @DisplayName("cohort batches only list that cohort's accounts")
    void findAccountIdsByCohort() {
        String cohort = UUID.randomUUID().toString();
        UUID first = createAccount(cohort);
        UUID second = createAccount(cohort);
        createAccount(UUID.randomUUID().toString());

        List<UUID> ids = accountPort.findAccountIdsByCohort(cohort, null, 10);

        assertEquals(2, ids.size());
        assertTrue(ids.containsAll(List.of(first, second)));
    }
}
