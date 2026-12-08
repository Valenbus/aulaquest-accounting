package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.lives.LifePurchaseConfirmedHandler;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Dos LIFE_PURCHASE_CONFIRMED de la misma orden, con distinto eventId, a la vez: el segundo tiene
 * que salir por LIFE_PURCHASE_DUPLICATE_ORDER sin un fallo tecnico que el transporte reintente.
 * Es una carrera: el test garantiza el resultado final y que ninguna entrega falle, y el nivel de
 * aislamiento exacto lo fija LifePurchaseConfirmedHandlerImplTest.
 */
@TestPropertySource(properties = {"app.lives.writer.enabled=true", "app.lives.purchase.enabled=true"})
class LivesPurchaseConcurrentOrderMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";
    private static final String EVENT_TYPE = "LIFE_PURCHASE_CONFIRMED";
    private static final String PRODUCER = "market-service";
    private static final String ORDER = "ord-concurrent";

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

    private AccountKey key;
    private final List<String> eventIds = new ArrayList<>();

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
        eventIds.forEach(id -> jdbcTemplate.update("DELETE FROM processed_events WHERE event_id = ?", id));
        key = null;
        eventIds.clear();
    }

    @Test
    @DisplayName("Dos compras concurrentes de la misma orden: acredita una vez y ninguna entrega falla")
    void twoDeliveriesOfTheSameOrderCreditOnceAndNeitherFails() throws Exception {
        enrollWithOneLife();
        LifePurchaseConfirmed purchase = new LifePurchaseConfirmed(key.studentId(), key.courseCohortId(), ORDER,
                BigDecimal.ONE);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            List<Future<?>> deliveries = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                String eventId = UUID.randomUUID().toString();
                eventIds.add(eventId);
                deliveries.add(pool.submit(() -> {
                    start.await();
                    handler.handle(eventId, EVENT_TYPE, PRODUCER, purchase);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> delivery : deliveries) {
                // get() relanza cualquier fallo de la entrega: un fallo tecnico romperia el test
                delivery.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertAll(
                () -> assertEquals(2, currentLives(), "1 + 1, una sola vez"),
                () -> assertEquals(1, purchaseEntries(), "un solo asiento para la orden"));
    }

    /** Alta con 1 vida (maximo 5). */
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
                + " 'LIFE_PURCHASE_CREDIT' AND source_reference_id = ? AND account_id = ?", Integer.class, ORDER,
                accounts.findByKey(key).getAccountId().toString());
    }
}
