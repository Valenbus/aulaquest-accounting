package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountResourceUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountReservationsRemainException;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountDeactivationResourcesImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Shared release order and reservation invariant for C2 and C3. */
class AccountDeactivationResourcesTest {
    private static final AccountDeactivationContext CONTEXT =
            AccountDeactivationContext.unenrolled("event-1", "courses");
    private AccountCoinReservationsPort coins;
    private AccountLifeReservationsPort lives;
    private AccountInventoryPort inventory;
    private AccountDeactivationResourcesImpl resources;
    private StudentAccount account;

    @BeforeEach
    void setUp() {
        coins = mock(AccountCoinReservationsPort.class);
        lives = mock(AccountLifeReservationsPort.class);
        inventory = mock(AccountInventoryPort.class);
        resources = new AccountDeactivationResourcesImpl(TestProviders.of(AccountCoinReservationsPort.class, coins),
                TestProviders.of(AccountLifeReservationsPort.class, lives),
                TestProviders.of(AccountInventoryPort.class, inventory));
        account = mock(StudentAccount.class);
    }

    @Test
    void releasesInOrderAndAcceptsZeroReservations() {
        when(account.getReservedBalance()).thenReturn(BigDecimal.ZERO);
        resources.release(account, CONTEXT);
        org.mockito.InOrder order = inOrder(coins, lives, inventory);
        order.verify(coins).releaseForDeactivation(account, CONTEXT);
        order.verify(lives).releaseForDeactivation(account, CONTEXT);
        order.verify(inventory).deactivate(account);
    }

    @Test
    void missingPortFailsBeforeAnyResourceIsTouched() {
        AccountDeactivationResourcesImpl withoutInventory = new AccountDeactivationResourcesImpl(
                TestProviders.of(AccountCoinReservationsPort.class, coins),
                TestProviders.of(AccountLifeReservationsPort.class, lives),
                TestProviders.empty(AccountInventoryPort.class));
        assertThrows(AccountResourceUnavailableException.class, () -> withoutInventory.release(account, CONTEXT));
        verify(coins, never()).releaseForDeactivation(account, CONTEXT);
        verify(lives, never()).releaseForDeactivation(account, CONTEXT);
    }

    @Test
    void failureStopsLaterCollaborators() {
        org.mockito.Mockito.doThrow(new IllegalStateException("hold failure")).when(lives).releaseForDeactivation(account, CONTEXT);
        assertThrows(IllegalStateException.class, () -> resources.release(account, CONTEXT));
        verify(inventory, never()).deactivate(account);
    }

    @Test
    void collaboratorSuccessWithRemainingReservationsIsRejectedWithoutManualReset() {
        when(account.getReservedBalance()).thenReturn(BigDecimal.ONE);
        assertThrows(AccountReservationsRemainException.class, () -> resources.release(account, CONTEXT));
        // The handle has no setter to reset them since #517; nor is a reservation released here.
        verify(account, never()).releaseReservedBalance(org.mockito.ArgumentMatchers.any());
        verify(account, never()).releaseReservedLife();
    }

    @Test
    void remainingReservedLivesAloneAlsoRejectTheDeactivation() {
        when(account.getReservedBalance()).thenReturn(BigDecimal.ZERO);
        when(account.getReservedLives()).thenReturn(1);
        assertThrows(AccountReservationsRemainException.class, () -> resources.release(account, CONTEXT));
        verify(account, never()).releaseReservedLife();
    }
}
