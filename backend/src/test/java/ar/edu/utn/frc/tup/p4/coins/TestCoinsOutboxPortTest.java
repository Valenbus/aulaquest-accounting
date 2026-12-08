package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.CoinsWriteIntegrationConfiguration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The outbox double must behave like the real table for the atomicity tests to mean anything:
 * what a rolled back transaction wrote is gone, and a failing outbox fails append and resend.
 */
@SpringJUnitConfig(CoinsWriteIntegrationConfiguration.class)
class TestCoinsOutboxPortTest {

    private final CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outbox;
    private final TransactionTemplate transaction;

    @Autowired
    TestCoinsOutboxPortTest(CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outboxDouble,
                            PlatformTransactionManager manager) {
        this.outbox = outboxDouble;
        this.transaction = new TransactionTemplate(manager);
    }

    @BeforeEach
    void resetDouble() {
        outbox.reset();
    }

    private static OutboxMessage message(String eventId) {
        return new OutboxMessage(eventId, "COINS_LEDGER", "agg-1", "student-1:cohort-1",
                "MOVEMENT_REVERSED", "{}");
    }

    @Test
    void anAppendedMessageIsVisibleInsideTheTransactionAndKeptAfterTheCommit() {
        transaction.executeWithoutResult(status -> {
            outbox.append(message("evt-1"));
            assertEquals(1, outbox.messages().size());
        });

        assertEquals(1, outbox.messages().size());
    }

    @Test
    void aRolledBackTransactionLeavesNoAppendedMessage() {
        transaction.executeWithoutResult(status -> {
            outbox.append(message("evt-1"));
            status.setRollbackOnly();
        });

        assertTrue(outbox.messages().isEmpty());
    }

    @Test
    void aRolledBackTransactionLeavesNoResentMessageButKeepsTheCommittedOnes() {
        transaction.executeWithoutResult(status -> outbox.resend(message("evt-1")));
        transaction.executeWithoutResult(status -> {
            outbox.resend(message("evt-2"));
            status.setRollbackOnly();
        });

        assertEquals(1, outbox.resent().size());
        assertEquals("evt-1", outbox.resent().get(0).getEventId());
    }

    @Test
    void whenTheOutboxFailsResendFailsLikeAppend() {
        outbox.failOnAppend(true);

        assertThrows(IllegalStateException.class, () -> outbox.append(message("evt-1")));
        assertThrows(IllegalStateException.class, () -> outbox.resend(message("evt-1")));
        assertTrue(outbox.resent().isEmpty());
    }
}
