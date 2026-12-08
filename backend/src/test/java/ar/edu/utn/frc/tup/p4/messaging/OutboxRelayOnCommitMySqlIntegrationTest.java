package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.EventPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayTrigger;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El relay sale apenas confirma la transaccion que escribio el outbox
 * (tpi-market#358), contra MySQL real y con el transaction manager real. El
 * scheduler esta apagado, como en toda la suite: si la fila sale, la publico el
 * aviso del commit, no el polling.
 */
@DirtiesContext
class OutboxRelayOnCommitMySqlIntegrationTest extends AbstractMessagingIntegrationTest {

    /** Una respuesta a Mercado tiene que salir en milisegundos; 2 s es margen para una maquina cargada. */
    private static final long PUBLISHED_WITHIN_MILLIS = 2000;

    /** Cuanto se espera para afirmar que algo no se publico. */
    private static final long QUIET_MILLIS = 500;

    private static final String PARTITION_KEY = "stu-8821:crs-14";

    // Otra clave a proposito: una REQUIRES_NEW que escribe la misma clave que
    // su exterior abierta saldria antes que ella (limite documentado en
    // OutboxRelayTrigger). Ese caso no es el comportamiento esperado.
    private static final String INNER_PARTITION_KEY = "stu-8822:crs-14";

    @TestConfiguration
    static class OnCommitRelay {
        /** Transporte de mentira: anota lo publicado. */
        @Bean
        @Primary
        EventPublisher recordingEventPublisher() {
            return new RecordingEventPublisher();
        }

        /** El disparador real; con el scheduler apagado no se registra solo. */
        @Bean
        OutboxRelayTrigger outboxRelayTrigger(OutboxRelay relay, TracePropagation tracing) {
            return new OutboxRelayTrigger(relay, tracing, Duration.ofSeconds(5));
        }
    }

    @Autowired
    private OutboxEventPort outboxEventPort;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private RecordingEventPublisher publisher;

    @Autowired
    private OutboxRelay relay;

    private TransactionTemplate transaction;

    private TransactionTemplate newTransaction;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        newTransaction = new TransactionTemplate(transactionManager);
        newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        // Lo que otros tests dejaron pendiente sale ahora, no durante la medicion.
        relay.publishPending();
        publisher.clear();
    }

    private static OutboxMessage message(String eventId) {
        return message(eventId, PARTITION_KEY);
    }

    private static OutboxMessage message(String eventId, String partitionKey) {
        return new OutboxMessage(eventId, AggregateTopicResolver.AGGREGATE_COIN_HOLD,
                "acc-1", partitionKey, "HOLD_CREATED", "{\"hold_id\": \"h-9f21\"}");
    }

    /** Una fila pendiente escrita por JDBC, sin pasar por el writer: no despierta a nadie. */
    private String insertPendingRow() {
        String eventId = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO outbox_events (event_id, organization_id, aggregate_type, aggregate_id, "
                        + "partition_key, event_type, payload, created_user, last_updated_user, is_active) "
                        + "VALUES (?, ?, ?, 'acc-2', ?, 'HOLD_CREATED', '{\"hold_id\": \"h-1\"}', ?, ?, TRUE)",
                eventId, TestOrganizations.TEST_ORGANIZATION_ID, AggregateTopicResolver.AGGREGATE_COIN_HOLD,
                PARTITION_KEY, SystemActor.SYSTEM_USER_ID, SystemActor.SYSTEM_USER_ID);
        return eventId;
    }

    private boolean isPublished(String eventId) {
        Integer marked = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE event_id = ? AND published_at IS NOT NULL",
                Integer.class, eventId);
        return marked != null && marked == 1;
    }

    private boolean exists(String eventId) {
        Integer rows = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE event_id = ?", Integer.class, eventId);
        return rows != null && rows == 1;
    }

    /** Espera hasta que la fila quede marcada como publicada, o hasta el plazo. */
    private boolean publishedWithin(String eventId, long millis) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMillis(millis).toNanos();
        while (System.nanoTime() < deadline) {
            if (isPublished(eventId)) {
                return true;
            }
            Thread.sleep(20);
        }
        return isPublished(eventId);
    }

    /**
     * Espera hasta que el transporte confirme el envio. Sirve dentro de una
     * transaccion abierta, que en REPEATABLE READ no ve el published_at nuevo.
     */
    private boolean sentWithin(String eventId, long millis) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMillis(millis).toNanos();
        while (System.nanoTime() < deadline) {
            if (publisher.publishedEventIds().contains(eventId)) {
                return true;
            }
            Thread.sleep(20);
        }
        return publisher.publishedEventIds().contains(eventId);
    }

    @Test
    @DisplayName("Una fila confirmada sale al broker y queda marcada sin esperar al scheduler")
    void aCommittedRowIsPublishedRightAway() throws InterruptedException {
        String eventId = UUID.randomUUID().toString();

        transaction.executeWithoutResult(status -> outboxEventPort.append(message(eventId)));

        assertTrue(publishedWithin(eventId, PUBLISHED_WITHIN_MILLIS),
                "the row should be published right after the commit, not on the next scheduled run");
        assertEquals(1, publisher.publishedEventIds().stream().filter(eventId::equals).count());
    }

    @Test
    @DisplayName("Una transaccion revertida no despierta al relay: una fila que ya estaba pendiente sigue "
            + "esperando al scheduler")
    void aRolledBackTransactionDoesNotWakeTheRelay() throws InterruptedException {
        String waiting = insertPendingRow();
        String rolledBack = UUID.randomUUID().toString();

        transaction.executeWithoutResult(status -> {
            outboxEventPort.append(message(rolledBack));
            status.setRollbackOnly();
        });

        assertFalse(publishedWithin(waiting, QUIET_MILLIS),
                "a rolled back write must not wake the relay");
        assertFalse(exists(rolledBack));
        assertTrue(publisher.publishedEventIds().isEmpty(), publisher.publishedEventIds().toString());
    }

    @Test
    @DisplayName("Una transaccion REQUIRES_NEW publica al confirmar ella, sin esperar a la exterior")
    void anInnerNewTransactionPublishesOnItsOwnCommit() {
        String outerEventId = UUID.randomUUID().toString();
        String innerEventId = UUID.randomUUID().toString();
        boolean[] innerOutBeforeOuterCommit = new boolean[1];

        transaction.executeWithoutResult(outer -> {
            outboxEventPort.append(message(outerEventId));
            newTransaction.executeWithoutResult(inner -> outboxEventPort.append(message(innerEventId,
                    INNER_PARTITION_KEY)));
            try {
                innerOutBeforeOuterCommit[0] = sentWithin(innerEventId, PUBLISHED_WITHIN_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });

        assertTrue(innerOutBeforeOuterCommit[0], "the inner transaction has its own wake");
        assertNotNull(jdbcTemplate.queryForObject(
                "SELECT event_id FROM outbox_events WHERE event_id = ?", String.class, outerEventId));
    }
}
