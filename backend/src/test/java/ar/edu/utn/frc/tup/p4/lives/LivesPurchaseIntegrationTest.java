package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivePurchaseException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.lives.LifePurchaseConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesPurchaseService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.support.CohortLivesStub;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Entrega D de Persona 3 contra MySQL real: credito por compra de vidas
 * (LIFE_PURCHASE_CONFIRMED) con cuentas, idempotencia y outbox reales.
 *
 * <p>PAR-12 lo responde Cursos, mockeado (CohortLivesStub), en lugar del proveedor real de
 * Persona 1. La compra entra por el handler, igual que la invocara el despacho
 * comun de Persona 8.</p>
 */
@TestPropertySource(properties = {"app.lives.writer.enabled=true", "app.lives.purchase.enabled=true"})
class LivesPurchaseIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";
    private static final String EVENT_TYPE = "LIFE_PURCHASE_CONFIRMED";
    private static final String PRODUCER = "tema-09-mercado";

    /** PAR-12 lo responde Cursos por cohorte; aca, mockeado. */
    @MockitoBean
    private LifeParametersProvider lifeParameters;

    @Autowired
    private LifePurchaseConfirmedHandler handler;
    @Autowired
    private LivesPurchaseService purchaseService;
    @Autowired
    private LivesLedgerWriteService livesLedgerWriteService;
    @Autowired
    private InitialLivesPort initialLives;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private MeterRegistry meterRegistry;

    private final List<AccountKey> createdKeys = new ArrayList<>();
    private final List<String> eventIds = new ArrayList<>();
    private final List<AccountKey> rejectionKeys = new ArrayList<>();

    // ------------------------------------------------------------------ fixtures

    @AfterEach
    void deleteCreatedData() {
        // Exclusivo del fixture: la aplicacion nunca borra asientos ni cuentas.
        for (AccountKey key : createdKeys) {
            List<String> ids = jdbcTemplate.queryForList("SELECT id FROM student_accounts WHERE student_id = ?"
                    + " AND course_cohort_id = ?", String.class, key.studentId(), key.courseCohortId());
            for (String id : ids) {
                jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
                LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id);
                jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id);
            }
        }
        for (AccountKey key : rejectionKeys) {
            // El rechazo usa el orderId como aggregate_id: se borra por su key.
            jdbcTemplate.update("DELETE FROM outbox_events WHERE event_type = 'LIFE_PURCHASE_REJECTED'"
                    + " AND partition_key = ?", partitionKey(key));
        }
        for (String eventId : eventIds) {
            jdbcTemplate.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        createdKeys.clear();
        rejectionKeys.clear();
        eventIds.clear();
    }

    /** Cursos responde ese PAR-12 para toda cohorte. */
    private void par12(int initial, int max) {
        CohortLivesStub.answer(lifeParameters, initial, max);
    }

    /** Cuenta nueva inicializada con initialLives, repitiendo el alta de Persona 1. */
    private AccountKey enroll(int initial, int max) {
        par12(initial, max);
        AccountKey key = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        createdKeys.add(key);
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.create(key, "enr-1", USER);
            initialLives.initialize(account, new LifeParameters(1, initial, max), "enr-1");
            accounts.saveLocked(account);
        });
        return key;
    }

    private String newEventId() {
        String eventId = UUID.randomUUID().toString();
        eventIds.add(eventId);
        return eventId;
    }

    private void buy(String eventId, AccountKey key, String orderId, BigDecimal quantity) {
        handler.handle(eventId, EVENT_TYPE, PRODUCER,
                new LifePurchaseConfirmed(key.studentId(), key.courseCohortId(), orderId, quantity));
    }

    private void buy(AccountKey key, String orderId, int quantity) {
        buy(newEventId(), key, orderId, BigDecimal.valueOf(quantity));
    }

    private String accountId(AccountKey key) {
        return accounts.findByKey(key).getAccountId().toString();
    }

    private Map<String, Object> accountRow(AccountKey key) {
        return jdbcTemplate.queryForMap("SELECT current_lives, reserved_lives, total_lives_lost, total_balance,"
                + " reserved_balance FROM student_accounts WHERE id = ?", accountId(key));
    }

    private List<Map<String, Object>> purchaseRows(AccountKey key) {
        return jdbcTemplate.queryForList("SELECT quantity, lives_after, source_reference_id, created_user"
                + " FROM lives_ledgers WHERE account_id = ? AND movement_type = 'LIFE_PURCHASE_CREDIT'"
                + " ORDER BY created_datetime, id", accountId(key));
    }

    private List<JsonNode> purchaseEvents(AccountKey key) throws Exception {
        List<JsonNode> events = new ArrayList<>();
        for (String payload : jdbcTemplate.queryForList("SELECT payload FROM outbox_events WHERE aggregate_id = ?"
                + " AND event_type = 'LIFE_CREDITED' ORDER BY id", String.class, accountId(key))) {
            JsonNode event = objectMapper.readTree(payload);
            if ("LIFE_PURCHASE_CREDIT".equals(event.get("movement_type").asText())) {
                events.add(event);
            }
        }
        return events;
    }

    private static String partitionKey(AccountKey key) {
        return key.studentId() + ":" + key.courseCohortId();
    }

    private List<JsonNode> rejections(AccountKey key) throws Exception {
        List<JsonNode> rejections = new ArrayList<>();
        for (Map<String, Object> row : jdbcTemplate.queryForList("SELECT aggregate_type, aggregate_id, payload"
                + " FROM outbox_events WHERE event_type = 'LIFE_PURCHASE_REJECTED' AND partition_key = ?"
                + " ORDER BY id", partitionKey(key))) {
            assertEquals("LIVES_LEDGER", row.get("aggregate_type"), "se rutea a accounting.events");
            JsonNode payload = objectMapper.readTree(row.get("payload").toString());
            assertEquals(payload.get("order_id").asText(), row.get("aggregate_id"), "aggregate_id es el orderId");
            rejections.add(payload);
        }
        return rejections;
    }

    private static void assertRejection(JsonNode rejection, String eventId, AccountKey key, String reason) {
        assertAll(
                () -> assertEquals(eventId, rejection.get("correlation_id").asText(), "correlationId"),
                () -> assertEquals("ord-1", rejection.get("order_id").asText(), "orderId"),
                () -> assertEquals(key.studentId(), rejection.get("student_id").asText(), "studentId"),
                () -> assertEquals(key.courseCohortId(), rejection.get("course_id").asText(), "courseId"),
                () -> assertEquals(2, rejection.get("quantity").asInt(), "cantidad pedida"),
                () -> assertEquals(reason, rejection.get("reason").asText(), "motivo"));
    }

    private int processed(String eventId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId);
    }

    private static int intValue(Object value) {
        return ((Number) value).intValue();
    }

    private double purchases(String result) {
        Counter counter = meterRegistry.find(LivesMetrics.PURCHASE).tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    // ------------------------------------------------------------------ credito

    @Test
    @DisplayName("Una compra dentro de la capacidad acredita toda la cantidad con orderId como referencia")
    void purchaseWithinCapacityCreditsEverything() throws Exception {
        AccountKey key = enroll(1, 5);
        String eventId = newEventId();

        buy(eventId, key, "ord-1", BigDecimal.valueOf(2));

        Map<String, Object> account = accountRow(key);
        List<Map<String, Object>> entries = purchaseRows(key);
        JsonNode event = purchaseEvents(key).get(0);
        assertAll(
                () -> assertEquals(3, intValue(account.get("current_lives")), "1 + 2"),
                () -> assertEquals(0, intValue(account.get("total_lives_lost")), "totalLivesLost no cambia"),
                () -> assertEquals(0, intValue(account.get("reserved_lives")), "no toca reservas"),
                () -> assertEquals(0, new BigDecimal("0.00").compareTo((BigDecimal) account.get("total_balance")),
                        "no toca monedas"),
                () -> assertEquals(1, entries.size(), "un asiento de compra"),
                () -> assertEquals(2, intValue(entries.get(0).get("quantity")), "delta aplicado"),
                () -> assertEquals(3, intValue(entries.get(0).get("lives_after")), "livesAfter"),
                () -> assertEquals("ord-1", entries.get(0).get("source_reference_id"), "orderId, nunca challengeId"),
                () -> assertEquals(SystemActor.systemUserId(), entries.get(0).get("created_user"), "actor sistema"),
                () -> assertEquals(2, event.get("lives_awarded").asInt(), "livesAwarded"),
                () -> assertEquals(3, event.get("current_lives").asInt(), "currentLives"),
                () -> assertEquals("ord-1", event.get("source_reference_id").asText(), "sourceReferenceId"),
                () -> assertEquals(1, processed(eventId), "mensaje registrado"));
    }

    @Test
    @DisplayName("Una compra que excede la capacidad acredita y registra solo el delta real")
    void purchaseAboveCapacityCreditsOnlyTheDelta() throws Exception {
        AccountKey key = enroll(2, 3);

        buy(key, "ord-1", 5);

        Map<String, Object> entry = purchaseRows(key).get(0);
        assertAll(
                () -> assertEquals(3, intValue(accountRow(key).get("current_lives")), "truncado al maximo"),
                () -> assertEquals(1, intValue(entry.get("quantity")), "asienta +1, no +5"),
                () -> assertEquals(3, intValue(entry.get("lives_after")), "livesAfter"),
                () -> assertEquals(1, purchaseEvents(key).get(0).get("lives_awarded").asInt(), "evento con +1"));
    }

    @Test
    @DisplayName("Cada compra deja una linea de auditoria con el delta realmente aplicado, tambien si es cero")
    void purchaseLeavesAnAuditLineWithTheAppliedDelta() {
        AccountKey key = enroll(1, 3);

        List<String> lines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            buy(key, "ord-1", 2);
            buy(key, "ord-2", 1);
            lines = audit.lines("LIFE_PURCHASE_CREDITED");
        }

        assertEquals(2, lines.size(), "una linea por compra");
        Map<String, String> first = AuditLogCapture.fields(lines.get(0));
        Map<String, String> second = AuditLogCapture.fields(lines.get(1));
        assertAll(
                () -> assertEquals("SERVICE", first.get("actorType")),
                () -> assertEquals(PRODUCER, first.get("actor"), "Mercado, no el sistema"),
                () -> assertEquals(accountId(key), first.get("accountId")),
                () -> assertEquals("ord-1", first.get("reference")),
                () -> assertEquals("SUCCESS", first.get("result")),
                () -> assertEquals("2", first.get("purchased")),
                () -> assertEquals("2", first.get("applied")),
                () -> assertEquals("3", first.get("livesAfter")),
                () -> assertEquals("3", first.get("maxLives")),
                () -> assertEquals("ord-2", second.get("reference")),
                () -> assertEquals("1", second.get("purchased")),
                () -> assertEquals("0", second.get("applied"), "el delta real, no la cantidad pedida"));
    }

    @Test
    @DisplayName("Una compra con la cuenta al maximo registra cero y publica cero vidas acreditadas")
    void purchaseAtMaximumRecordsZero() throws Exception {
        AccountKey key = enroll(3, 3);

        buy(key, "ord-1", 1);

        Map<String, Object> entry = purchaseRows(key).get(0);
        JsonNode event = purchaseEvents(key).get(0);
        assertAll(
                () -> assertEquals(3, intValue(accountRow(key).get("current_lives")), "sin cambios"),
                () -> assertEquals(0, intValue(entry.get("quantity")), "asiento cero, no se descarta"),
                () -> assertEquals(3, intValue(entry.get("lives_after")), "livesAfter"),
                () -> assertEquals(0, event.get("lives_awarded").asInt(), "no publica lo pedido"),
                () -> assertEquals(3, event.get("current_lives").asInt(), "currentLives"));
    }

    @Test
    @DisplayName("Cada compra suma una vez en accounting.lives.purchase con su resultado")
    void eachPurchaseCountsItsResult() {
        AccountKey key = enroll(1, 3);
        AccountKey missing = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        rejectionKeys.add(missing);
        String redelivered = newEventId();
        // El registro es del contexto compartido: se mide la diferencia.
        double credited = purchases("credited");
        double truncated = purchases("truncated");
        double capped = purchases("capped");
        double duplicate = purchases("duplicate_order");
        double notFound = purchases("account_not_found");

        buy(redelivered, key, "ord-1", BigDecimal.ONE);
        buy(redelivered, key, "ord-1", BigDecimal.ONE);
        buy(key, "ord-2", 3);
        buy(key, "ord-3", 1);
        buy(key, "ord-1", 1);
        buy(missing, "ord-4", 1);

        assertAll(
                () -> assertEquals(1, purchases("credited") - credited, "1 de 1; la reentrega no suma"),
                () -> assertEquals(1, purchases("truncated") - truncated, "1 de 3"),
                () -> assertEquals(1, purchases("capped") - capped, "0 de 1"),
                () -> assertEquals(1, purchases("duplicate_order") - duplicate, "ord-1 con otro eventId"),
                () -> assertEquals(1, purchases("account_not_found") - notFound, "rechazo"));
    }

    @Test
    @DisplayName("La reentrega del mismo mensaje no duplica el credito")
    void redeliveryDoesNotDuplicate() throws Exception {
        AccountKey key = enroll(1, 5);
        String eventId = newEventId();

        buy(eventId, key, "ord-1", BigDecimal.ONE);
        buy(eventId, key, "ord-1", BigDecimal.ONE);

        assertAll(
                () -> assertEquals(2, intValue(accountRow(key).get("current_lives")), "una sola vida"),
                () -> assertEquals(1, purchaseRows(key).size(), "un solo asiento"),
                () -> assertEquals(1, purchaseEvents(key).size(), "un solo evento"));
    }

    @Test
    @DisplayName("La misma orden con otro eventId acredita una sola vez y queda en la auditoria")
    void sameOrderWithAnotherEventIdCreditsOnce() throws Exception {
        AccountKey key = enroll(1, 5);
        String firstEventId = newEventId();
        String secondEventId = newEventId();

        List<String> duplicates;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            buy(firstEventId, key, "ord-1", BigDecimal.ONE);
            buy(secondEventId, key, "ord-1", BigDecimal.ONE);
            duplicates = audit.lines("LIFE_PURCHASE_DUPLICATE_ORDER");
        }

        assertAll(
                () -> assertEquals(2, intValue(accountRow(key).get("current_lives")), "una sola vida"),
                () -> assertEquals(1, purchaseRows(key).size(), "un solo asiento"),
                () -> assertEquals(1, purchaseEvents(key).size(), "un solo LIFE_CREDITED"),
                () -> assertEquals(1, processed(secondEventId), "el segundo mensaje queda procesado"),
                () -> assertEquals(1, duplicates.size(), "una linea por la orden repetida"),
                () -> assertEquals("DUPLICATE", AuditLogCapture.fields(duplicates.get(0)).get("result")),
                () -> assertEquals("ORDER_ALREADY_CREDITED", AuditLogCapture.fields(duplicates.get(0)).get("reason")),
                () -> assertEquals("ord-1", AuditLogCapture.fields(duplicates.get(0)).get("reference")),
                () -> assertEquals(secondEventId, AuditLogCapture.fields(duplicates.get(0)).get("eventId")),
                () -> assertEquals(PRODUCER, AuditLogCapture.fields(duplicates.get(0)).get("actor")));
    }

    @Test
    @DisplayName("El indice unico impide un segundo LIFE_PURCHASE_CREDIT para la misma orden")
    void uniqueIndexRejectsASecondCreditForTheSameOrder() {
        AccountKey key = enroll(1, 5);
        buy(key, "ord-1", 1);

        assertThrows(DataIntegrityViolationException.class, () -> transactionTemplate.executeWithoutResult(
                status -> livesLedgerWriteService.recordCreditEntry(accounts.findByKey(key).getAccountId(), 1, 3,
                        LifeMovementType.LIFE_PURCHASE_CREDIT, "ord-1", SystemActor.systemUserId())),
                "red de seguridad en la base, aunque se saltee la guarda");
        assertEquals(1, purchaseRows(key).size(), "sigue habiendo un solo asiento");
    }

    @Test
    @DisplayName("Dos compras concurrentes no superan el maximo y cada asiento refleja su delta real")
    void concurrentPurchasesRespectTheMaximum() throws Exception {
        AccountKey key = enroll(2, 3);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (String orderId : List.of("ord-a", "ord-b")) {
                String eventId = newEventId();
                results.add(pool.submit(() -> {
                    start.await();
                    buy(eventId, key, orderId, BigDecimal.ONE);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> result : results) {
                result.get(30, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        List<Map<String, Object>> entries = purchaseRows(key);
        int credited = entries.stream().mapToInt(row -> intValue(row.get("quantity"))).sum();
        assertAll(
                () -> assertEquals(3, intValue(accountRow(key).get("current_lives")), "nunca pasa el maximo"),
                () -> assertEquals(2, entries.size(), "las dos compras quedan registradas"),
                () -> assertEquals(1, credited, "entre las dos acreditan una sola vida"));
    }

    // ------------------------------------------------------------------ rechazos

    @Test
    @DisplayName("Una cantidad no positiva, fraccionaria o ausente se rechaza sin tocar nada")
    void rejectsInvalidQuantities() {
        AccountKey key = enroll(1, 5);
        List<BigDecimal> invalid = new ArrayList<>(List.of(BigDecimal.ZERO, BigDecimal.valueOf(-1),
                new BigDecimal("1.5")));
        invalid.add(null);

        for (BigDecimal quantity : invalid) {
            String eventId = newEventId();
            assertThrows(InvalidLivePurchaseException.class, () -> buy(eventId, key, "ord-1", quantity),
                    "cantidad " + quantity);
            assertEquals(0, processed(eventId), "sin idempotencia para " + quantity);
        }
        assertThrows(InvalidLivePurchaseException.class, () -> buy(newEventId(), key, " ", BigDecimal.ONE),
                "orderId vacio");
        assertAll(
                () -> assertEquals(1, intValue(accountRow(key).get("current_lives")), "sin cambios"),
                () -> assertEquals(0, purchaseRows(key).size(), "sin asientos"));
    }

    @Test
    @DisplayName("Por encima del maximo (Backoffice lo bajo) la compra acredita cero sin recortar las vidas")
    void accountAboveMaximumIsNotClamped() throws Exception {
        AccountKey key = enroll(3, 5);
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = 5 WHERE id = ?", accountId(key));
        par12(3, 3);
        String eventId = newEventId();

        buy(eventId, key, "ord-1", BigDecimal.ONE);

        List<Map<String, Object>> entries = purchaseRows(key);
        JsonNode event = purchaseEvents(key).get(0);
        assertAll(
                () -> assertEquals(5, intValue(accountRow(key).get("current_lives")), "conserva sus vidas"),
                () -> assertEquals(1, entries.size(), "la compra queda registrada"),
                () -> assertEquals(0, intValue(entries.get(0).get("quantity")), "asiento cero, nunca un debito"),
                () -> assertEquals(5, intValue(entries.get(0).get("lives_after")), "livesAfter"),
                () -> assertEquals(0, event.get("lives_awarded").asInt(), "evento con cero"),
                () -> assertEquals(1, processed(eventId), "queda como procesado"));
    }

    @Test
    @DisplayName("Una compra para una cuenta inexistente publica LIFE_PURCHASE_REJECTED y queda procesada")
    void missingAccountIsRejected() throws Exception {
        par12(3, 5);
        String eventId = newEventId();
        AccountKey missing = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        rejectionKeys.add(missing);

        List<String> auditLines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            buy(eventId, missing, "ord-1", BigDecimal.valueOf(2));
            auditLines = audit.lines("LIFE_PURCHASE_REJECTED");
        }

        List<JsonNode> rejections = rejections(missing);
        assertAll(
                () -> assertEquals(1, rejections.size(), "un rechazo"),
                () -> assertRejection(rejections.get(0), eventId, missing, "ACCOUNT_NOT_FOUND"),
                () -> assertEquals(1, processed(eventId), "no se reintenta"),
                () -> assertEquals(1, auditLines.size(), "una linea, despues del commit del rechazo"),
                () -> assertEquals("REJECTED", AuditLogCapture.fields(auditLines.get(0)).get("result")),
                () -> assertEquals("ACCOUNT_NOT_FOUND", AuditLogCapture.fields(auditLines.get(0)).get("reason")),
                () -> assertEquals(eventId, AuditLogCapture.fields(auditLines.get(0)).get("eventId")));
    }

    @Test
    @DisplayName("Una compra para una cuenta inactiva publica LIFE_PURCHASE_REJECTED sin acreditar")
    void inactiveAccountIsRejected() throws Exception {
        AccountKey key = enroll(1, 5);
        jdbcTemplate.update("UPDATE student_accounts SET is_active = 0, deletion_reason = 'STUDENT_UNENROLLED',"
                + " deleted_datetime = CURRENT_TIMESTAMP(6) WHERE id = ?", accountId(key));
        rejectionKeys.add(key);
        String eventId = newEventId();
        double inactive = purchases("account_inactive");

        buy(eventId, key, "ord-1", BigDecimal.valueOf(2));

        List<JsonNode> rejections = rejections(key);
        assertAll(
                () -> assertEquals(1, intValue(accountRow(key).get("current_lives")), "sin credito"),
                () -> assertEquals(0, purchaseRows(key).size(), "sin asiento"),
                () -> assertEquals(0, purchaseEvents(key).size(), "sin LIFE_CREDITED"),
                () -> assertEquals(1, rejections.size(), "un rechazo"),
                () -> assertRejection(rejections.get(0), eventId, key, "ACCOUNT_INACTIVE"),
                () -> assertEquals(1, processed(eventId), "no se reintenta"),
                () -> assertEquals(1, purchases("account_inactive") - inactive,
                        "cuenta en la metrica despues del commit del rechazo"));
    }

    @Test
    @DisplayName("Reentregar una compra rechazada no publica un segundo rechazo")
    void redeliveredRejectionIsNotPublishedTwice() throws Exception {
        par12(3, 5);
        String eventId = newEventId();
        AccountKey missing = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        rejectionKeys.add(missing);

        buy(eventId, missing, "ord-1", BigDecimal.ONE);
        buy(eventId, missing, "ord-1", BigDecimal.ONE);

        assertAll(
                () -> assertEquals(1, rejections(missing).size(), "un solo rechazo"),
                () -> assertEquals(1, processed(eventId), "registrado una vez"));
    }

    // ------------------------------------------------------------------ atomicidad

    @Test
    @DisplayName("Si algo falla despues del credito, se revierten vidas, asiento, evento e idempotencia")
    void laterFailureRollsBackTheCredit() throws Exception {
        AccountKey key = enroll(1, 5);
        String eventId = newEventId();
        double credited = purchases("credited");

        List<String> auditLines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {
                buy(eventId, key, "ord-1", BigDecimal.ONE);
                throw new IllegalStateException("fallo posterior");
            }), "el llamador de prueba falla");
            auditLines = audit.lines("LIFE_PURCHASE_CREDITED");
        }

        assertAll(
                () -> assertEquals(1, intValue(accountRow(key).get("current_lives")), "sin credito"),
                () -> assertEquals(0, purchaseRows(key).size(), "sin asiento"),
                () -> assertEquals(0, purchaseEvents(key).size(), "sin evento"),
                () -> assertEquals(0, processed(eventId), "sin idempotencia"),
                () -> assertTrue(auditLines.isEmpty(), "sin auditoria: la linea sale despues del commit"),
                () -> assertEquals(credited, purchases("credited"), "sin metrica: se cuenta despues del commit"));
    }

    @Test
    @DisplayName("El servicio de compra exige la transaccion del handler")
    void purchaseServiceRequiresTransaction() {
        AccountKey key = enroll(1, 5);

        assertThrows(IllegalTransactionStateException.class, () -> purchaseService.applyPurchaseCredit(
                newEventId(), PRODUCER, key.studentId(), key.courseCohortId(), "ord-1", 1), "MANDATORY");
        assertEquals(0, purchaseRows(key).size(), "sin asiento");
    }
}
