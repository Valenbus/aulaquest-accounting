package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import java.util.UUID;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Entrega G de Persona 3 (J.89): LIFE_PURCHASE_CONFIRMED entra por el despacho
 * comun real de market.events, que comparte con ITEM_CONFIRMED de Persona 5.
 * Cada tipo llega solo a su handler. Sin broker: el mensaje se entrega al
 * despacho tal como lo haria el listener comun.
 *
 * <p>PAR-12 lo responde Cursos, mockeado: 3/3 para toda cohorte.</p>
 */
@TestPropertySource(properties = {"app.lives.writer.enabled=true", "app.lives.purchase.enabled=true",
    "app.inventory.writer.enabled=true"})
class LivesPurchaseDispatchIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String TOPIC = "market.events";
    private static final String PRODUCER = "tema-09-market-service";

    /** El inventario no es de este test: solo importa a quien le llega el mensaje. */
    @MockitoBean
    private ItemConfirmedHandler itemConfirmedHandler;

    /** PAR-12 de Cursos (3/3 para toda cohorte), salvo en el test que simula que no se puede leer. */
    @MockitoBean
    private LifeParametersProvider lifeParametersProvider;

    @Autowired
    private InboundEventDispatcher dispatcher;

    @BeforeEach
    void coursesAnswersTheDefaultLives() {
        CohortLivesStub.answer(lifeParametersProvider, CohortLivesStub.DEFAULT_LIVES, CohortLivesStub.DEFAULT_LIVES);
    }

    @Override
    protected void deleteDomainData(UUID accountId) {
        // Exclusivo del fixture: la aplicacion nunca borra asientos.
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", accountId.toString());
        LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", accountId.toString());
    }

    /** Cuenta activa con una vida, sin asiento inicial: este test no concilia. */
    private AccountKey accountWithOneLife() {
        return createAccount(account -> entityOf(account).setCurrentLives(1)).key();
    }

    private static String envelope(String eventId, String eventType, String payload) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + eventType + "\",\"event_version\":1,"
                + "\"timestamp\":\"2026-10-01T12:00:00Z\",\"producer\":\"" + PRODUCER + "\",\"payload\":"
                + payload + "}";
    }

    private static String partitionKey(AccountKey key) {
        return key.studentId() + ":" + key.courseCohortId();
    }

    private String accountId(AccountKey key) {
        return accountAccess.findByKey(key).getAccountId().toString();
    }

    private int currentLives(AccountKey key) {
        return jdbcTemplate.queryForObject("SELECT current_lives FROM student_accounts WHERE id = ?",
                Integer.class, accountId(key));
    }

    private int purchaseEntries(AccountKey key) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ?"
                + " AND movement_type = 'LIFE_PURCHASE_CREDIT'", Integer.class, accountId(key));
    }

    private int processed(String eventId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId);
    }

    @Test
    @DisplayName("LIFE_PURCHASE_CONFIRMED por el despacho comun acredita las vidas y no llega al inventario")
    void purchaseThroughTheDispatcherCreditsLives() {
        AccountKey key = accountWithOneLife();
        String eventId = trackEvent(UUID.randomUUID().toString());

        dispatcher.dispatch(TOPIC, partitionKey(key), envelope(eventId, "LIFE_PURCHASE_CONFIRMED",
                "{\"student_id\":\"" + key.studentId() + "\",\"course_id\":\"" + key.courseCohortId()
                        + "\",\"order_id\":\"ord-1\",\"quantity\":2}"), TestOrganizations.TEST_ORGANIZATION_ID);

        assertAll(
                () -> assertEquals(3, currentLives(key), "1 + 2, hasta el maximo de 3"),
                () -> assertEquals(1, purchaseEntries(key), "un asiento de compra"),
                () -> assertEquals(1, processed(eventId), "mensaje registrado"));
        verify(itemConfirmedHandler, never()).handle(anyString(), anyString(), anyString(), any());
    }

    @Test
    @DisplayName("ITEM_CONFIRMED en el mismo topico llega al inventario y no toca las vidas")
    void itemConfirmedOnTheSameTopicDoesNotTouchLives() {
        AccountKey key = accountWithOneLife();
        String eventId = trackEvent(UUID.randomUUID().toString());

        dispatcher.dispatch(TOPIC, partitionKey(key), envelope(eventId, "ITEM_CONFIRMED",
                "{\"student_id\":\"" + key.studentId() + "\",\"course_id\":\"" + key.courseCohortId()
                        + "\",\"order_id\":\"" + UUID.randomUUID() + "\",\"catalog_item_id\":\"cat-1\","
                        + "\"item_name\":\"Escudo\","
                        + "\"item_type\":\"SHIELD\",\"effect\":\"PROTECT_LIFE\",\"applicable_challenge_scope\":\"ALL\",\"usable_in_exams\":true,\"max_charges\":1}"),
                TestOrganizations.TEST_ORGANIZATION_ID);

        verify(itemConfirmedHandler).handle(eq(eventId), eq("ITEM_CONFIRMED"), eq(PRODUCER), any());
        assertAll(
                () -> assertEquals(1, currentLives(key), "sin cambios"),
                () -> assertEquals(0, purchaseEntries(key), "sin asiento de compra"),
                () -> assertEquals(0, processed(eventId), "la idempotencia del item es del handler mockeado"));
    }

    @Test
    @DisplayName("Una compra mal formada por el despacho comun es MalformedInboundEventException y no deja rastro")
    void malformedPurchaseThroughTheDispatcherLeavesNoTrace() {
        AccountKey key = accountWithOneLife();
        String eventId = trackEvent(UUID.randomUUID().toString());
        String raw = envelope(eventId, "LIFE_PURCHASE_CONFIRMED", "{\"student_id\":\"" + key.studentId()
                + "\",\"course_id\":\"" + key.courseCohortId() + "\",\"order_id\":\"ord-1\",\"quantity\":1.5}");

        assertThrows(MalformedInboundEventException.class,
                () -> dispatcher.dispatch(TOPIC, partitionKey(key), raw, TestOrganizations.TEST_ORGANIZATION_ID));

        assertAll(
                () -> assertEquals(1, currentLives(key), "sin cambios"),
                () -> assertEquals(0, purchaseEntries(key), "sin asiento"),
                () -> assertEquals(0, processed(eventId), "no queda registrado: va al DLT"));
    }

    @Test
    @DisplayName("Un fallo tecnico dentro del intento revierte tambien la idempotencia y no publica rechazo")
    void technicalFailureRollsBackTheWholeAttempt() {
        AccountKey key = accountWithOneLife();
        String eventId = trackEvent(UUID.randomUUID().toString());
        doThrow(new LifeParametersUnavailableException()).when(lifeParametersProvider).prefetched(anyString());
        String raw = envelope(eventId, "LIFE_PURCHASE_CONFIRMED", "{\"student_id\":\"" + key.studentId()
                + "\",\"course_id\":\"" + key.courseCohortId() + "\",\"order_id\":\"ord-1\",\"quantity\":1}");

        assertThrows(LifeParametersUnavailableException.class,
                () -> dispatcher.dispatch(TOPIC, partitionKey(key), raw, TestOrganizations.TEST_ORGANIZATION_ID),
                "se propaga para que el transporte reintente");

        Integer rejections = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events"
                + " WHERE event_type = 'LIFE_PURCHASE_REJECTED' AND partition_key = ?", Integer.class,
                partitionKey(key));
        assertAll(
                () -> assertEquals(1, currentLives(key), "sin cambios"),
                () -> assertEquals(0, purchaseEntries(key), "sin asiento"),
                () -> assertEquals(0, processed(eventId), "la idempotencia se revirtio con el intento"),
                () -> assertEquals(0, rejections, "no es un rechazo de negocio"));
    }
}
