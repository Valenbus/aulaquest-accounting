package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.CourseLifeParametersClient;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Review of PR #333: a credit of lives never calls Courses with the account locked. The real
 * provider (CourseLifeParametersService) runs with the cache off (TTL 0), so nothing can come from
 * the cache: the value has to be the one prefetched before the transaction. Only the HTTP reader
 * of Courses is mocked; it records whether a transaction is open while it answers.
 * Purchase and recovery go through the real common dispatcher, as the Kafka listener does.
 */
@TestPropertySource(properties = {
        "app.lives.writer.enabled=true",
        "app.lives.purchase.enabled=true",
        "app.lifeholds.enabled=true",
        "app.coins.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.challenges.reservations.enabled=true",
        "app.challenges.resolver.enabled=true",
        "app.lives.course-parameters.cache-ttl=PT0S"
})
class CohortLivesOutsideTransactionMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {
    private static final String MARKET = "tema-09-market-service";
    private static final String MOTOR = "tema-03-challenges-service";

    @MockitoBean
    private CourseLifeParametersClient courses;

    @Autowired
    private InboundEventDispatcher dispatcher;

    /** One entry per GET to Courses: whether a transaction was open at that moment. */
    private final List<Boolean> transactionOpenDuringGet = new ArrayList<>();

    @Override
    protected void deleteDomainData(UUID accountId) {
        // Exclusive to the fixture: the application never deletes entries.
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key = (SELECT CONCAT(student_id, ':', "
                + "course_cohort_id) FROM student_accounts WHERE id = ?)", id);
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM challenge_settlements WHERE account_id = ?", id);
    }

    private void coursesAnswersMaximum(int maxLives) {
        when(courses.fetch(anyString())).thenAnswer(invocation -> {
            transactionOpenDuringGet.add(TransactionSynchronizationManager.isActualTransactionActive());
            return new LifeParameters(1, 0, maxLives);
        });
    }

    private AccountKey accountWithLives(int lives) {
        return createAccount(account -> entityOf(account).setCurrentLives(lives)).key();
    }

    private int currentLives(AccountKey key) {
        return jdbcTemplate.queryForObject("SELECT current_lives FROM student_accounts WHERE student_id = ?"
                + " AND course_cohort_id = ?", Integer.class, key.studentId(), key.courseCohortId());
    }

    private static String envelope(String eventId, String eventType, String producer, String payload) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + eventType + "\",\"event_version\":1,"
                + "\"timestamp\":\"2026-10-20T12:00:00Z\",\"producer\":\"" + producer + "\",\"payload\":"
                + payload + "}";
    }

    private void buyLives(AccountKey key, int quantity) {
        String eventId = trackEvent(UUID.randomUUID().toString());
        dispatcher.dispatch("market.events", key.studentId() + ":" + key.courseCohortId(),
                envelope(eventId, "LIFE_PURCHASE_CONFIRMED", MARKET, "{\"student_id\":\"" + key.studentId()
                        + "\",\"course_id\":\"" + key.courseCohortId() + "\",\"order_id\":\"" + UUID.randomUUID()
                        + "\",\"quantity\":" + quantity + "}"), TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private void approveRecovery(AccountKey key) {
        String eventId = trackEvent(UUID.randomUUID().toString());
        dispatcher.dispatch("challenges.events", key.studentId() + ":" + key.courseCohortId(),
                envelope(eventId, "CHALLENGE_COMPLETED", MOTOR, "{\"id_user\":\"" + key.studentId()
                        + "\",\"id_course\":\"" + key.courseCohortId() + "\",\"challenge_id\":\"" + UUID.randomUUID()
                        + "\",\"id_attempt\":\"" + UUID.randomUUID() + "\",\"challenge_type\":\"LIVES\","
                        + "\"result\":{\"status\":\"APPROVED\"}}"), TestOrganizations.TEST_ORGANIZATION_ID);
    }

    @Test
    @DisplayName("Una compra de vidas le pide el tope a Cursos sin transaccion abierta, aun con la cache apagada")
    void aPurchaseAsksCoursesWithoutAnOpenTransaction() {
        coursesAnswersMaximum(4);
        AccountKey key = accountWithLives(1);

        buyLives(key, 5);

        assertAll(
                () -> assertEquals(4, currentLives(key), "1 + 3, truncated at the maximum of Courses"),
                () -> assertEquals(List.of(false), transactionOpenDuringGet, "one GET, before the transaction"));
    }

    @Test
    @DisplayName("Una recuperacion aprobada le pide el tope a Cursos sin transaccion abierta, aun con la cache apagada")
    void anApprovedRecoveryAsksCoursesWithoutAnOpenTransaction() {
        coursesAnswersMaximum(2);
        AccountKey key = accountWithLives(0);

        approveRecovery(key);

        assertAll(
                () -> assertEquals(1, currentLives(key), "one life back"),
                () -> assertEquals(List.of(false), transactionOpenDuringGet, "one GET, before the transaction"));
    }

    @Test
    @DisplayName("Si Cursos falla, la compra no acredita y no se le vuelve a preguntar con la cuenta bloqueada")
    void whenCoursesFailsThePurchaseIsNotCreditedAndCoursesIsNotAskedUnderTheLock() {
        when(courses.fetch(anyString())).thenAnswer(invocation -> {
            transactionOpenDuringGet.add(TransactionSynchronizationManager.isActualTransactionActive());
            throw new GatewayCallException(new GatewayCallException.Details(GatewayCallException.Reason.UNAVAILABLE,
                    "Courses", "GET PAR-12", 503, "test"), null);
        });
        AccountKey key = accountWithLives(1);

        assertThrows(LifeParametersUnavailableException.class, () -> buyLives(key, 1));

        assertAll(
                () -> assertEquals(1, currentLives(key), "nothing credited"),
                () -> assertEquals(List.of(false), transactionOpenDuringGet, "only the GET before the transaction"));
    }
}
