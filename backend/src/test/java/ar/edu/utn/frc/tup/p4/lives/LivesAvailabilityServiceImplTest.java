package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesAvailabilityResponse;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesAvailabilityServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Lo que el Gate de Roadmap lee: los dos valores guardados de la cuenta, sin tocar nada mas. */
class LivesAvailabilityServiceImplTest {

    private static final AccountKey KEY = new AccountKey("student-1", "cohort-1");

    private AccountAccessService accounts;
    private StudentAccount account;
    private LivesAvailabilityServiceImpl service;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountAccessService.class);
        account = mock(StudentAccount.class);
        service = new LivesAvailabilityServiceImpl(accounts);
    }

    @Test
    void itAnswersTheStoredLivesWithoutALock() {
        when(accounts.findByKey(KEY)).thenReturn(account);
        when(account.getCurrentLives()).thenReturn(2);
        when(account.getReservedLives()).thenReturn(1);

        assertEquals(new LivesAvailabilityResponse(2, 1), service.getAvailability(KEY));

        verify(accounts).findByKey(KEY);
        // Sin lock: es una lectura, y la del Gate ocurre en cada inicio de desafio.
        verifyNoMoreInteractions(accounts);
    }

    @Test
    void anInactiveAccountIsAnsweredLikeAnyOther() {
        // La baja deja reservedLives en 0 y conserva currentLives: se informan tal cual.
        // Si el alumno sigue matriculado no lo decide Accounting.
        when(accounts.findByKey(KEY)).thenReturn(account);
        when(account.isActive()).thenReturn(false);
        when(account.getCurrentLives()).thenReturn(3);
        when(account.getReservedLives()).thenReturn(0);

        assertEquals(new LivesAvailabilityResponse(3, 0), service.getAvailability(KEY));
    }

    @Test
    void aMissingAccountPropagatesTheCanonicalNotFound() {
        when(accounts.findByKey(KEY)).thenThrow(new AccountNotFoundException("student-1", "cohort-1"));

        assertThrows(AccountNotFoundException.class, () -> service.getAvailability(KEY));
    }

    @Test
    void aNullKeyIsAProgrammingError() {
        assertThrows(NullPointerException.class, () -> service.getAvailability(null));
    }
}
