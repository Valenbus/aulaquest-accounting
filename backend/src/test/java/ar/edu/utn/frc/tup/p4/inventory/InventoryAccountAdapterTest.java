package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryAccountAdapter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Inventory's account port over person 1's real facade: delegation and nothing more. */
class InventoryAccountAdapterTest {

    private static final String STUDENT_ID = "student-1";
    private static final String COHORT_ID = "cohort-1";
    private static final UUID ACCOUNT_ID = UUID.randomUUID();

    private final AccountAccessService accountAccess = mock(AccountAccessService.class);
    private final InventoryAccountAdapter adapter = new InventoryAccountAdapter(accountAccess);
    private final StudentAccount account = mock(StudentAccount.class);

    @Test
    void findOptionalByKeyWrapsWhatTheFacadeFound() {
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);
        when(account.getKey()).thenReturn(new AccountKey(STUDENT_ID, COHORT_ID));
        when(account.isActive()).thenReturn(true);
        when(account.getCurrentLives()).thenReturn(3);
        when(account.getReservedLives()).thenReturn(1);
        when(accountAccess.findOptionalByKey(new AccountKey(STUDENT_ID, COHORT_ID))).thenReturn(Optional.of(account));

        InventoryAccountHandle handle = adapter.findOptionalByKey(STUDENT_ID, COHORT_ID).orElseThrow();

        assertEquals(ACCOUNT_ID, handle.getAccountId());
        assertEquals(STUDENT_ID, handle.getStudentId());
        assertEquals(COHORT_ID, handle.getCourseCohortId());
        assertTrue(handle.isActive());
        assertEquals(3, handle.getCurrentLives());
        assertEquals(1, handle.getReservedLives());
    }

    @Test
    void exposesTheStoredBalancesAndDerivesTheAvailableOneFromThem() {
        when(account.getKey()).thenReturn(new AccountKey(STUDENT_ID, COHORT_ID));
        when(account.getTotalBalance()).thenReturn(new BigDecimal("850.00"));
        when(account.getReservedBalance()).thenReturn(new BigDecimal("100.50"));
        when(accountAccess.findOptionalByKey(new AccountKey(STUDENT_ID, COHORT_ID))).thenReturn(Optional.of(account));

        InventoryAccountHandle handle = adapter.findOptionalByKey(STUDENT_ID, COHORT_ID).orElseThrow();

        assertEquals(new BigDecimal("850.00"), handle.getTotalBalance());
        assertEquals(new BigDecimal("100.50"), handle.getReservedBalance());
        assertEquals(new BigDecimal("749.50"), handle.getAvailableBalance());
    }

    @Test
    void theAvailableBalanceIsNotClampedWhenTheTotalIsNegative() {
        when(account.getKey()).thenReturn(new AccountKey(STUDENT_ID, COHORT_ID));
        when(account.getTotalBalance()).thenReturn(new BigDecimal("-20.00"));
        when(account.getReservedBalance()).thenReturn(BigDecimal.ZERO.setScale(2));
        when(accountAccess.findOptionalByKey(new AccountKey(STUDENT_ID, COHORT_ID))).thenReturn(Optional.of(account));

        InventoryAccountHandle handle = adapter.findOptionalByKey(STUDENT_ID, COHORT_ID).orElseThrow();

        assertEquals(new BigDecimal("-20.00"), handle.getAvailableBalance());
    }

    @Test
    void findOptionalByKeyIsEmptyWhenTheFacadeFoundNothing() {
        when(accountAccess.findOptionalByKey(new AccountKey(STUDENT_ID, COHORT_ID))).thenReturn(Optional.empty());

        assertTrue(adapter.findOptionalByKey(STUDENT_ID, COHORT_ID).isEmpty());
    }

    @Test
    void lockByKeyWrapsTheLockedHandleAndLetsAMissingAccountThrough() {
        when(accountAccess.lockByKey(new AccountKey(STUDENT_ID, COHORT_ID))).thenReturn(account);
        when(account.getKey()).thenReturn(new AccountKey(STUDENT_ID, COHORT_ID));

        assertSame(STUDENT_ID, adapter.lockByKey(STUDENT_ID, COHORT_ID).getStudentId());

        AccountNotFoundException missing = new AccountNotFoundException(STUDENT_ID, COHORT_ID);
        when(accountAccess.lockByKey(new AccountKey("other", COHORT_ID))).thenThrow(missing);
        assertSame(missing, assertThrows(AccountNotFoundException.class,
                () -> adapter.lockByKey("other", COHORT_ID)));
    }

    // #590: the facade's empty lookup, never findById, whose exception left the
    // caller's transaction rollback-only.
    @Test
    void findByAccountIdTurnsAMissingAccountIntoAnEmptyOptionalInsteadOfThrowing() {
        when(accountAccess.findOptionalById(ACCOUNT_ID)).thenReturn(Optional.empty());

        assertFalse(adapter.findByAccountId(ACCOUNT_ID).isPresent());
        verify(accountAccess, never()).findById(ACCOUNT_ID);
    }

    @Test
    void findByAccountIdWrapsWhatTheFacadeFound() {
        when(account.getKey()).thenReturn(new AccountKey(STUDENT_ID, COHORT_ID));
        when(accountAccess.findOptionalById(ACCOUNT_ID)).thenReturn(Optional.of(account));

        assertEquals(COHORT_ID, adapter.findByAccountId(ACCOUNT_ID).orElseThrow().getCourseCohortId());
    }

    @Test
    void requireActiveDelegatesToTheAccountItself() {
        when(account.getKey()).thenReturn(new AccountKey(STUDENT_ID, COHORT_ID));
        when(accountAccess.findOptionalById(ACCOUNT_ID)).thenReturn(Optional.of(account));
        AccountInactiveException inactive = new AccountInactiveException(ACCOUNT_ID);
        doThrowOnRequireActive(inactive);

        InventoryAccountHandle handle = adapter.findByAccountId(ACCOUNT_ID).orElseThrow();
        assertSame(inactive, assertThrows(AccountInactiveException.class, handle::requireActive));
    }

    private void doThrowOnRequireActive(RuntimeException toThrow) {
        doThrow(toThrow).when(account).requireActive();
    }
}
