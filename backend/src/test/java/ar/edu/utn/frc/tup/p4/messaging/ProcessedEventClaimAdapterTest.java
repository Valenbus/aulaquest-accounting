package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Account event claims on real MySQL: first claim wins, rollback releases it. */
class ProcessedEventClaimAdapterTest extends AbstractMessagingIntegrationTest {
    private static final String TYPE = "STUDENT_ENROLLED";
    private static final String SOURCE = "tema-02-cursos-matricula";

    @Autowired
    private AccountEventClaimPort claims;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Test
    @DisplayName("El primer claim de un eventId gana y el repetido devuelve false sin excepcion")
    void firstClaimWinsAndDuplicateIsFalse() {
        String eventId = UUID.randomUUID().toString();

        assertTrue(inTransaction(() -> claims.claim(eventId, TYPE, SOURCE)));
        assertFalse(inTransaction(() -> claims.claim(eventId, TYPE, SOURCE)));
    }

    @Test
    @DisplayName("Si la transaccion del alta hace rollback, el claim se deshace y la reentrega vuelve a procesarse")
    void rollbackReleasesTheClaim() {
        String eventId = UUID.randomUUID().toString();
        TransactionTemplate template = new TransactionTemplate(transactionManager);

        Boolean claimedBeforeRollback = template.execute(status -> {
            boolean claimed = claims.claim(eventId, TYPE, SOURCE);
            status.setRollbackOnly();
            return claimed;
        });

        assertEquals(Boolean.TRUE, claimedBeforeRollback);
        assertTrue(inTransaction(() -> claims.claim(eventId, TYPE, SOURCE)));
    }

    @Test
    @DisplayName("Fuera de una transaccion el claim falla en vez de commitear aparte del cambio de negocio")
    void claimRequiresTransaction() {
        assertThrows(IllegalTransactionStateException.class,
                () -> claims.claim(UUID.randomUUID().toString(), TYPE, SOURCE));
    }

    private boolean inTransaction(BooleanSupplier action) {
        return Boolean.TRUE.equals(new TransactionTemplate(transactionManager).execute(status -> action.getAsBoolean()));
    }
}
