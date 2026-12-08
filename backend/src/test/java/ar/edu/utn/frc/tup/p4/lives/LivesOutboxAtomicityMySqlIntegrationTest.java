package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.lives.LifePurchaseConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * D.40 del plan de Persona 3 con un fallo real del outbox: si la escritura de LIFE_CREDITED
 * falla, la compra entera se revierte (vidas, asiento e idempotencia) y la reentrega del mismo
 * mensaje acredita una sola vez. LivesPurchaseIntegrationTest lo prueba con un fallo posterior
 * dentro de la misma transaccion; aca falla el outbox mismo, en el punto exacto.
 */
@TestPropertySource(properties = {"app.lives.writer.enabled=true", "app.lives.purchase.enabled=true"})
class LivesOutboxAtomicityMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";
    private static final String EVENT_TYPE = "LIFE_PURCHASE_CONFIRMED";
    private static final String PRODUCER = "market-service";

    /** PAR-12 lo responde Cursos por cohorte; aca, mockeado. */
    @MockitoBean
    private LifeParametersProvider lifeParameters;

    @Autowired
    private LifePurchaseConfirmedHandler handler;
    @Autowired
    private InitialLivesPort initialLives;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    /** El outbox real; el spy solo falla donde el test lo pide. */
    @MockitoSpyBean
    private OutboxEventPort outbox;

    private AccountKey key;
    private String eventId;

    @AfterEach
    void deleteCreatedData() {
        // Exclusivo del fixture: la aplicacion nunca borra asientos, cuentas ni PAR-12.
        if (key != null) {
            String id = accounts.findByKey(key).getAccountId().toString();
            jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key = ?",
                    key.studentId() + ":" + key.courseCohortId());
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id);
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id);
        }
        if (eventId != null) {
            jdbcTemplate.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        key = null;
        eventId = null;
    }

    @Test
    @DisplayName("Si falla el outbox al escribir LIFE_CREDITED, se revierte la compra y la reentrega acredita una vez")
    void outboxFailureRollsBackThePurchaseAndTheRedeliveryCreditsOnce() {
        enrollWithOneLife();
        eventId = UUID.randomUUID().toString();
        LifePurchaseConfirmed purchase = new LifePurchaseConfirmed(key.studentId(), key.courseCohortId(), "ord-1",
                BigDecimal.valueOf(2));
        // El outbox exige la transaccion del llamador (MANDATORY) y el spy queda detras de ese
        // interceptor: hasta la llamada que arma el stub necesita una transaccion abierta.
        transactionTemplate.executeWithoutResult(status -> doThrow(new IllegalStateException("outbox caido"))
                .when(outbox).append(argThat(LivesOutboxAtomicityMySqlIntegrationTest::isCredit)));

        assertThrows(IllegalStateException.class, () -> handler.handle(eventId, EVENT_TYPE, PRODUCER, purchase),
                "un fallo tecnico se propaga para que el transporte reintente");

        assertAll(
                () -> assertEquals(1, currentLives(), "sin credito"),
                () -> assertEquals(0, purchaseEntries(), "sin asiento"),
                () -> assertEquals(0, creditedEvents(), "sin evento"),
                () -> assertEquals(0, processed(), "sin idempotencia: la reentrega no se descarta como duplicada"));

        reset(outbox);
        handler.handle(eventId, EVENT_TYPE, PRODUCER, purchase);

        assertAll(
                () -> assertEquals(3, currentLives(), "1 + 2"),
                () -> assertEquals(1, purchaseEntries(), "un solo asiento"),
                () -> assertEquals(1, creditedEvents(), "un solo LIFE_CREDITED de la compra"),
                () -> assertEquals(1, processed(), "ahora si queda registrado"));
    }

    /** Alta con 1 vida (maximo 5), repitiendo la de Persona 1, antes de que el spy falle. */
    private void enrollWithOneLife() {
        CohortLivesStub.answer(lifeParameters, 1, 5);
        key = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.create(key, "enr-1", USER);
            initialLives.initialize(account, new LifeParameters(1, 1, 5), "enr-1");
            accounts.saveLocked(account);
        });
    }

    private int currentLives() {
        return jdbcTemplate.queryForObject("SELECT current_lives FROM student_accounts WHERE student_id = ?"
                + " AND course_cohort_id = ?", Integer.class, key.studentId(), key.courseCohortId());
    }

    private int purchaseEntries() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE movement_type ="
                + " 'LIFE_PURCHASE_CREDIT' AND source_reference_id = 'ord-1' AND account_id = ?", Integer.class,
                accounts.findByKey(key).getAccountId().toString());
    }

    /** Eventos LIFE_CREDITED de la cuenta, sin contar el del alta. */
    private int creditedEvents() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'LIFE_CREDITED'"
                + " AND partition_key = ?", Integer.class, key.studentId() + ":" + key.courseCohortId()) - 1;
    }

    private int processed() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId);
    }

    /** El evento que el escritor de vidas escribe por cada credito. */
    private static boolean isCredit(OutboxMessage message) {
        return "LIFE_CREDITED".equals(message.getEventType());
    }
}
