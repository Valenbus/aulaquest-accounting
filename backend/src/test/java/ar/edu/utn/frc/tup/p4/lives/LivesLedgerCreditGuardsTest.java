package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesLedgerEntryException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesLedgerWriteServiceImpl;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Las reglas de un credito de vidas que se validan antes de escribir nada.
 * LivesLedgerWriteIntegrationTest cubre la escritura contra MySQL; aca se
 * prueba que un pedido mal armado no llega ni al ledger ni al outbox.
 */
class LivesLedgerCreditGuardsTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000077");

    private final LivesLedgerRepository ledger = mock(LivesLedgerRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final AccountAccessService accounts = mock(AccountAccessService.class);
    private final LivesLedgerWriteServiceImpl writer = new LivesLedgerWriteServiceImpl(ledger,
            mock(LivesMetrics.class), accounts, outbox, new MappersConfig().objectMapper());

    @Test
    @DisplayName("Un credito sin tipo de movimiento se rechaza sin escribir asiento ni evento")
    void creditWithoutMovementTypeWritesNothing() {
        InvalidLivesLedgerEntryException failure = assertThrows(InvalidLivesLedgerEntryException.class,
                () -> writer.recordCreditEntry(ACCOUNT, 1, 3, null, "order-1", "system"));

        assertEquals("A credit movement type is required", failure.getMessage());
        verifyNoInteractions(ledger, outbox, accounts);
    }

    @Test
    @DisplayName("Un INITIAL_CREDIT parte de cero: si el delta no coincide con las vidas finales, se rechaza")
    void initialCreditMustStartFromZero() {
        InvalidLivesLedgerEntryException failure = assertThrows(InvalidLivesLedgerEntryException.class,
                () -> writer.recordCreditEntry(ACCOUNT, 2, 3, LifeMovementType.INITIAL_CREDIT, "enrollment-1",
                        "system"));

        assertEquals("An initial credit starts from zero: the delta must equal lives after", failure.getMessage());
        verifyNoInteractions(ledger, outbox, accounts);
    }
}
