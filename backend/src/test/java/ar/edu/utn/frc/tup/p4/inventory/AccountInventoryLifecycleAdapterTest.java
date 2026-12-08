package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.AccountInventoryLifecycleAdapter;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** The adapter that answers Persona 1's port: it hands the account id over and lets failures through. */
class AccountInventoryLifecycleAdapterTest {

    private static final UUID ACCOUNT_ID = UUID.randomUUID();

    private final InventoryAccountLifecycleService lifecycle = mock(InventoryAccountLifecycleService.class);
    private final AccountInventoryLifecycleAdapter adapter = new AccountInventoryLifecycleAdapter(lifecycle);
    private final StudentAccount account = mock(StudentAccount.class);

    @Test
    void deactivateHandsTheAccountIdentifierToTheLifecycleService() {
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);

        adapter.deactivate(account);

        verify(lifecycle).deactivateInventoryForAccount(ACCOUNT_ID);
        verify(lifecycle, never()).reactivateInventoryForAccount(ACCOUNT_ID);
    }

    @Test
    void reactivateHandsTheAccountIdentifierToTheLifecycleService() {
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);

        adapter.reactivate(account);

        verify(lifecycle).reactivateInventoryForAccount(ACCOUNT_ID);
        verify(lifecycle, never()).deactivateInventoryForAccount(ACCOUNT_ID);
    }

    @Test
    void theAccountItselfIsNeverChanged() {
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);

        adapter.deactivate(account);
        adapter.reactivate(account);

        verify(account, times(2)).getAccountId();
        verifyNoMoreInteractions(account);
    }

    @Test
    void aFailureOfTheLifecycleServiceReachesTheCallerUnchangedSoItCanRollBack() {
        when(account.getAccountId()).thenReturn(ACCOUNT_ID);
        IllegalStateException failure = new IllegalStateException("An existing writable transaction is required");
        doThrow(failure).when(lifecycle).deactivateInventoryForAccount(ACCOUNT_ID);
        doThrow(failure).when(lifecycle).reactivateInventoryForAccount(ACCOUNT_ID);

        assertSame(failure, assertThrows(IllegalStateException.class, () -> adapter.deactivate(account)));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> adapter.reactivate(account)));
    }

    @Test
    void aMissingAccountIsRejectedWithoutTouchingTheInventory() {
        assertThrows(IllegalArgumentException.class, () -> adapter.deactivate(null));
        assertThrows(IllegalArgumentException.class, () -> adapter.reactivate(null));
        verifyNoInteractions(lifecycle);
    }

    // ---- when the adapter exists ------------------------------------------------------------------

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(InventoryAccountLifecycleService.class, () -> lifecycle)
            .withUserConfiguration(AccountInventoryLifecycleAdapter.class);

    @Test
    void itExistsAsTheAccountInventoryPortWhenTheAccountsLifecycleIsEnabled() {
        runner.withPropertyValues("app.accounts.lifecycle-enabled=true").run(context -> {
            assertEquals(1, context.getBeansOfType(AccountInventoryPort.class).size());
            assertTrue(context.getBean(AccountInventoryPort.class) instanceof AccountInventoryLifecycleAdapter);
        });
    }

    @Test
    void itDoesNotExistWhileTheAccountsLifecycleIsOffOrUnset() {
        runner.run(context -> assertTrue(context.getBeansOfType(AccountInventoryPort.class).isEmpty()));
        runner.withPropertyValues("app.accounts.lifecycle-enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(AccountInventoryPort.class).isEmpty()));
    }

    @Test
    void itDoesNotDependOnAnyInventoryFlag() {
        runner.withPropertyValues("app.accounts.lifecycle-enabled=true", "app.inventory.writer.enabled=false",
                "app.inventory.queries.enabled=false")
                .run(context -> assertEquals(1, context.getBeansOfType(AccountInventoryPort.class).size()));
    }
}
