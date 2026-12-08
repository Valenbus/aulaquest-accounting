package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeLedgerEventType;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesLedgerEntryException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.LivesAlreadyInitializedException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Entrega C de Persona 3 contra MySQL real: el escritor del ledger de vidas, su
 * evento en el outbox comun y la inicializacion dentro del alta de Persona 1.
 *
 * <p>Se usan los beans reales de cuentas (AccountAccessService) y de outbox
 * (OutboxEventWriter): la atomicidad entre asiento, contador y evento solo se
 * demuestra con la base y la transaccion reales. El alta de Persona 1 se simula
 * con un llamador de prueba que repite sus pasos: create, initialize, saveLocked.</p>
 */
@TestPropertySource(properties = "app.lives.writer.enabled=true")
class LivesLedgerWriteIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";

    @Autowired
    private LivesLedgerWriteService writer;
    @Autowired
    private LivesLedgerRepository ledgerRepository;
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

    // ------------------------------------------------------------------ fixtures

    @AfterEach
    void deleteCreatedData() {
        // Exclusivo del fixture: la aplicacion nunca borra asientos ni cuentas.
        for (AccountKey key : createdKeys) {
            List<String> ids = jdbcTemplate.queryForList("SELECT id FROM student_accounts WHERE student_id = ?"
                    + " AND course_cohort_id = ?", String.class, key.studentId(), key.courseCohortId());
            for (String id : ids) {
                jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
                // Las reversiones primero: fk_lives_ledgers_reversion apunta al original.
                LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL", id);
                LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id);
                jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id);
            }
        }
        createdKeys.clear();
    }

    private AccountKey newKey() {
        AccountKey key = new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        createdKeys.add(key);
        return key;
    }

    /** Repite el alta de Persona 1: create, initialize y saveLocked en una transaccion. */
    private UUID enroll(AccountKey key, LifeParameters parameters, String enrollmentId) {
        return transactionTemplate.execute(status -> {
            StudentAccount account = accounts.create(key, enrollmentId, USER);
            initialLives.initialize(account, parameters, enrollmentId);
            accounts.saveLocked(account);
            return account.getAccountId();
        });
    }

    /** Fija contadores como si otro modulo ya los hubiera aplicado. */
    private void setCounters(UUID accountId, int currentLives, int reservedLives, int totalLivesLost) {
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = ?, reserved_lives = ?,"
                + " total_lives_lost = ? WHERE id = ?", currentLives, reservedLives, totalLivesLost,
                accountId.toString());
    }

    private Map<String, Object> accountRow(UUID accountId) {
        return jdbcTemplate.queryForMap("SELECT current_lives, reserved_lives, total_lives_lost"
                + " FROM student_accounts WHERE id = ?", accountId.toString());
    }

    private List<Map<String, Object>> ledgerRows(UUID accountId) {
        return jdbcTemplate.queryForList("SELECT quantity, lives_after, movement_type, source_reference_id,"
                + " created_user FROM lives_ledgers WHERE account_id = ? ORDER BY created_datetime, id",
                accountId.toString());
    }

    private List<Map<String, Object>> outboxRows(UUID accountId) {
        return jdbcTemplate.queryForList("SELECT event_id, aggregate_type, partition_key, event_type, payload,"
                + " published_at FROM outbox_events WHERE aggregate_id = ? ORDER BY id", accountId.toString());
    }

    private JsonNode payload(Map<String, Object> outboxRow) throws Exception {
        return objectMapper.readTree(outboxRow.get("payload").toString());
    }

    private static int intValue(Object value) {
        return ((Number) value).intValue();
    }

    // ------------------------------------------------------------------ inicializacion

    @Test
    @DisplayName("El alta inicializa las vidas una vez, con un INITIAL_CREDIT y un LIFE_CREDITED")
    void enrollmentInitializesLivesOnce() throws Exception {
        AccountKey key = newKey();

        UUID accountId = enroll(key, new LifeParameters(1, 3, 5), "enr-1");

        List<Map<String, Object>> ledger = ledgerRows(accountId);
        List<Map<String, Object>> outbox = outboxRows(accountId);
        JsonNode event = payload(outbox.get(0));
        assertAll(
                () -> assertEquals(3, intValue(accountRow(accountId).get("current_lives")),
                        "initialLives, no maxLives, y aplicado una sola vez"),
                () -> assertEquals(0, intValue(accountRow(accountId).get("total_lives_lost")), "sin perdidas"),
                () -> assertEquals(1, ledger.size(), "un solo asiento"),
                () -> assertEquals("INITIAL_CREDIT", ledger.get(0).get("movement_type"), "tipo"),
                () -> assertEquals(3, intValue(ledger.get(0).get("quantity")), "quantity"),
                () -> assertEquals(3, intValue(ledger.get(0).get("lives_after")), "livesAfter"),
                () -> assertEquals("enr-1", ledger.get(0).get("source_reference_id"), "referencia de matricula"),
                () -> assertEquals(SystemActor.systemUserId(), ledger.get(0).get("created_user"), "actor sistema"),
                () -> assertEquals(1, outbox.size(), "un solo evento por asiento"),
                () -> assertEquals("LIVES_LEDGER", outbox.get(0).get("aggregate_type"), "ruta ledger"),
                () -> assertEquals("LIFE_CREDITED", outbox.get(0).get("event_type"), "evento"),
                () -> assertEquals(key.studentId() + ":" + key.courseCohortId(), outbox.get(0).get("partition_key"),
                        "partition key studentId:courseId"),
                () -> assertEquals(null, outbox.get(0).get("published_at"), "lo publica el relay, no el escritor"),
                () -> assertEquals(key.studentId(), event.get("student_id").asText(), "studentId"),
                () -> assertEquals(key.courseCohortId(), event.get("course_id").asText(), "courseId"),
                () -> assertEquals(3, event.get("lives_awarded").asInt(), "livesAwarded"),
                () -> assertEquals(3, event.get("current_lives").asInt(), "currentLives"),
                () -> assertEquals("INITIAL_CREDIT", event.get("movement_type").asText(), "movementType"),
                () -> assertEquals("enr-1", event.get("source_reference_id").asText(), "sourceReferenceId"));
    }

    @Test
    @DisplayName("initialLives = 0 genera igual el asiento inicial en cero")
    void zeroInitialLivesIsStillRecorded() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 0, 3), "enr-0");

        List<Map<String, Object>> ledger = ledgerRows(accountId);
        assertAll(
                () -> assertEquals(1, ledger.size(), "el asiento inicial existe aunque sea cero"),
                () -> assertEquals(0, intValue(ledger.get(0).get("quantity")), "quantity cero"),
                () -> assertEquals(1, outboxRows(accountId).size(), "y su evento"));
    }

    @Test
    @DisplayName("Una cuenta ya inicializada, aunque haya vuelto a cero, no recibe otro INITIAL_CREDIT")
    void rejectsSecondInitialization() {
        AccountKey key = newKey();
        UUID accountId = enroll(key, new LifeParameters(1, 0, 3), "enr-1");

        assertThrows(LivesAlreadyInitializedException.class, () -> transactionTemplate.executeWithoutResult(
                status -> initialLives.initialize(accounts.lockById(accountId), new LifeParameters(1, 3, 3),
                        "enr-2")), "la rematriculacion no reinicializa");
        assertEquals(1, ledgerRows(accountId).size(), "sigue habiendo un solo asiento inicial");
    }

    @Test
    @DisplayName("Una cuenta con vidas no es una cuenta nueva")
    void rejectsInitializationOfAccountWithLives() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 2, 3), "enr-1");
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", accountId.toString());

        assertThrows(LivesAlreadyInitializedException.class, () -> transactionTemplate.executeWithoutResult(
                status -> initialLives.initialize(accounts.lockById(accountId), new LifeParameters(1, 2, 3),
                        "enr-1")), "currentLives distinto de cero");
        assertEquals(0, outboxRows(accountId).size(), "sin evento nuevo");
    }

    @Test
    @DisplayName("Si el alta falla despues de inicializar, se revierten cuenta, asiento y evento")
    void enrollmentFailureRollsBackEverything() {
        AccountKey key = newKey();

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.create(key, "enr-1", USER);
            initialLives.initialize(account, new LifeParameters(1, 3, 5), "enr-1");
            accounts.saveLocked(account);
            throw new IllegalStateException("fallo posterior del alta");
        }), "el llamador de prueba falla");

        Integer accountsLeft = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM student_accounts"
                + " WHERE student_id = ? AND course_cohort_id = ?", Integer.class, key.studentId(),
                key.courseCohortId());
        Integer entriesLeft = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lives_ledgers l"
                + " JOIN student_accounts a ON a.id = l.account_id WHERE a.student_id = ?", Integer.class,
                key.studentId());
        Integer eventsLeft = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events"
                + " WHERE partition_key = ?", Integer.class, key.studentId() + ":" + key.courseCohortId());
        assertAll(
                () -> assertEquals(0, accountsLeft, "sin cuenta"),
                () -> assertEquals(0, entriesLeft, "sin asiento"),
                () -> assertEquals(0, eventsLeft, "sin evento"));
    }

    @Test
    @DisplayName("Dos altas concurrentes de la misma cuenta dejan una sola cuenta y un solo INITIAL_CREDIT")
    void concurrentEnrollmentsInitializeOnce() throws Exception {
        AccountKey key = newKey();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        List<Future<UUID>> results = new ArrayList<>();
        try {
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return enroll(key, new LifeParameters(1, 3, 5), "enr-1");
                }));
            }
            start.countDown();
        } finally {
            pool.shutdown();
        }
        int created = 0;
        List<Throwable> failures = new ArrayList<>();
        for (Future<UUID> result : results) {
            try {
                result.get(30, TimeUnit.SECONDS);
                created++;
            } catch (ExecutionException failure) {
                failures.add(failure.getCause());
            }
        }

        Integer accountsLeft = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM student_accounts"
                + " WHERE student_id = ? AND course_cohort_id = ?", Integer.class, key.studentId(),
                key.courseCohortId());
        Integer initialCredits = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM lives_ledgers l"
                + " JOIN student_accounts a ON a.id = l.account_id WHERE a.student_id = ?"
                + " AND l.movement_type = 'INITIAL_CREDIT'", Integer.class, key.studentId());
        Integer events = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events"
                + " WHERE partition_key = ? AND event_type = 'LIFE_CREDITED'", Integer.class,
                key.studentId() + ":" + key.courseCohortId());
        int createdAccounts = created;
        assertAll(
                () -> assertEquals(1, createdAccounts, "solo un alta confirma"),
                () -> assertEquals(1, failures.size(), "la otra falla"),
                () -> assertInstanceOf(DataIntegrityViolationException.class, failures.get(0),
                        "por la unicidad de la cuenta, no por un error inesperado"),
                () -> assertEquals(1, accountsLeft, "una sola cuenta"),
                () -> assertEquals(1, initialCredits, "un solo INITIAL_CREDIT"),
                () -> assertEquals(1, events, "un solo LIFE_CREDITED"));
    }

    // ------------------------------------------------------------------ creditos y debito

    @Test
    @DisplayName("Una compra con la cuenta al maximo registra cero y publica cero vidas acreditadas")
    void purchaseAtMaximumRecordsZero() throws Exception {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");

        transactionTemplate.executeWithoutResult(status -> writer.recordCreditEntry(accountId, 0, 3,
                LifeMovementType.LIFE_PURCHASE_CREDIT, "ord-1", SystemActor.systemUserId()));

        Map<String, Object> entry = ledgerRows(accountId).get(1);
        List<Map<String, Object>> outbox = outboxRows(accountId);
        JsonNode event = payload(outbox.get(1));
        assertAll(
                () -> assertEquals("LIFE_PURCHASE_CREDIT", entry.get("movement_type"), "tipo"),
                () -> assertEquals(0, intValue(entry.get("quantity")), "delta aplicado cero"),
                () -> assertEquals("ord-1", entry.get("source_reference_id"), "orderId"),
                () -> assertEquals("LIFE_CREDITED", outbox.get(1).get("event_type"), "evento"),
                () -> assertEquals(0, event.get("lives_awarded").asInt(), "no publica lo pedido"),
                () -> assertEquals(3, event.get("current_lives").asInt(), "currentLives"));
    }

    @Test
    @DisplayName("Un credito por recuperacion registra +1 con el challengeId real")
    void recoveryCreditRecordsOneLife() throws Exception {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 0, 3), "enr-1");

        transactionTemplate.executeWithoutResult(status -> writer.recordCreditEntry(accountId, 1, 1,
                LifeMovementType.CHALLENGE_RECOVERY_CREDIT, "chl-9", SystemActor.systemUserId()));

        Map<String, Object> entry = ledgerRows(accountId).get(1);
        JsonNode event = payload(outboxRows(accountId).get(1));
        assertAll(
                () -> assertEquals(1, intValue(entry.get("quantity")), "+1"),
                () -> assertEquals("chl-9", entry.get("source_reference_id"), "challengeId"),
                () -> assertEquals(1, event.get("lives_awarded").asInt(), "livesAwarded"),
                () -> assertEquals("CHALLENGE_RECOVERY_CREDIT", event.get("movement_type").asText(), "tipo"));
    }

    @Test
    @DisplayName("Una recuperacion con delta distinto de 1 se rechaza sin asiento ni evento")
    void recoveryCreditRejectsOtherDeltas() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 0, 3), "enr-1");

        assertThrows(InvalidLivesLedgerEntryException.class, () -> transactionTemplate.executeWithoutResult(
                status -> writer.recordCreditEntry(accountId, 0, 0, LifeMovementType.CHALLENGE_RECOVERY_CREDIT,
                        "chl-9", SystemActor.systemUserId())), "el credito de recuperacion es siempre +1");
        assertAll(
                () -> assertEquals(1, ledgerRows(accountId).size(), "solo el asiento inicial"),
                () -> assertEquals(1, outboxRows(accountId).size(), "solo el evento inicial"));
    }

    @Test
    @DisplayName("recordCreditEntry no acepta debitos ni reversiones")
    void creditWriterRejectsNonCredits() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");

        assertAll(
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> transactionTemplate.executeWithoutResult(status -> writer.recordCreditEntry(
                                accountId, -1, 2, LifeMovementType.CHALLENGE_DEDUCT, "chl-1", USER)), "debito"),
                () -> assertThrows(InvalidLivesLedgerEntryException.class,
                        () -> transactionTemplate.executeWithoutResult(status -> writer.recordCreditEntry(
                                accountId, 1, 3, LifeMovementType.LIFE_REVERSAL, "chl-1", USER)), "reversion"));
    }

    @Test
    @DisplayName("El debito registra -1 y LIFE_DEBITED con quantity 1 sin volver a tocar los contadores")
    void challengeDeductOnlyRecords() throws Exception {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");
        // Persona 6 ya aplico la perdida: 3 -> 2 vidas, reserva liberada, una perdida mas.
        setCounters(accountId, 2, 0, 1);

        List<String> auditLines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            transactionTemplate.executeWithoutResult(status -> {
                accounts.lockById(accountId);
                writer.recordChallengeDeduct(accountId, 2, "chl-7", SystemActor.systemUserId());
            });
            auditLines = audit.lines("LIFE_CHALLENGE_DEDUCTED");
        }

        assertTrue(auditLines.isEmpty(),
                "el escritor no audita: la linea la escribe el orquestador, que conoce el producer y el eventId");
        Map<String, Object> account = accountRow(accountId);
        Map<String, Object> entry = ledgerRows(accountId).get(1);
        Map<String, Object> outboxRow = outboxRows(accountId).get(1);
        JsonNode event = payload(outboxRow);
        assertAll(
                () -> assertEquals(2, intValue(account.get("current_lives")), "no vuelve a descontar"),
                () -> assertEquals(0, intValue(account.get("reserved_lives")), "no toca reservas"),
                () -> assertEquals(1, intValue(account.get("total_lives_lost")), "no vuelve a sumar la perdida"),
                () -> assertEquals("CHALLENGE_DEDUCT", entry.get("movement_type"), "tipo"),
                () -> assertEquals(-1, intValue(entry.get("quantity")), "-1"),
                () -> assertEquals(2, intValue(entry.get("lives_after")), "livesAfter ya aplicado"),
                () -> assertEquals("chl-7", entry.get("source_reference_id"), "challengeId"),
                () -> assertEquals("LIFE_DEBITED", outboxRow.get("event_type"), "evento"),
                () -> assertEquals(1, event.get("quantity").asInt(), "quantity del evento, sin signo"),
                () -> assertEquals(2, event.get("current_lives").asInt(), "currentLives"));
    }

    @Test
    @DisplayName("Si la liquidacion falla despues del debito, el asiento y el evento se revierten")
    void settlementFailureRollsBackTheDeduct() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {
            writer.recordChallengeDeduct(accountId, 2, "chl-7", SystemActor.systemUserId());
            throw new IllegalStateException("fallo posterior de la liquidacion");
        }), "el llamador de prueba falla");

        assertAll(
                () -> assertEquals(1, ledgerRows(accountId).size(), "solo el asiento inicial"),
                () -> assertEquals(1, outboxRows(accountId).size(), "solo el evento inicial"));
    }

    // La auditoria de la perdida y de la recuperacion la escribe el orquestador, con el
    // producer de Motor y el eventId: la prueban LivesAuditSettlementMySqlIntegrationTest
    // por el camino real de la liquidacion.

    // ------------------------------------------------------------------ idempotencia (I.83)

    @Test
    @DisplayName("El alta de vidas no registra idempotencia propia: la del mensaje la registra quien lo consume")
    void initializationRegistersNoIdempotency() {
        long before = processedEventsCount();

        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");

        assertAll(
                () -> assertEquals(1, ledgerRows(accountId).size(), "el alta escribio su asiento"),
                () -> assertEquals(before, processedEventsCount(), "sin fila nueva en processed_events"));
    }

    @Test
    @DisplayName("El debito por desafio no registra idempotencia propia: la registra la liquidacion")
    void challengeDeductRegistersNoIdempotency() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");
        setCounters(accountId, 2, 0, 1);
        long before = processedEventsCount();

        transactionTemplate.executeWithoutResult(status -> {
            accounts.lockById(accountId);
            writer.recordChallengeDeduct(accountId, 2, "chl-7", SystemActor.systemUserId());
        });

        assertAll(
                () -> assertEquals(2, ledgerRows(accountId).size(), "el debito escribio su asiento"),
                () -> assertEquals(before, processedEventsCount(), "sin fila nueva en processed_events"));
    }

    /**
     * Filas de toda la tabla de idempotencia. Solo es confiable mientras los tests corren de a
     * uno y nada mas escribe en la tabla, como el mismo contador del flujo de desafios.
     */
    private long processedEventsCount() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM processed_events", Long.class);
    }

    @Test
    @DisplayName("Sin transaccion del llamador, el escritor falla sin escribir")
    void writerRequiresCallerTransaction() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");
        LivesLedgerEntryEntity loss = loseLife(accountId, "chl-6");

        assertAll(
                () -> assertThrows(IllegalTransactionStateException.class,
                        () -> writer.recordChallengeDeduct(accountId, 2, "chl-7", USER), "debito"),
                () -> assertThrows(IllegalTransactionStateException.class,
                        () -> writer.recordCreditEntry(accountId, 0, 3, LifeMovementType.LIFE_PURCHASE_CREDIT,
                                "ord-1", USER), "credito"),
                () -> assertThrows(IllegalTransactionStateException.class,
                        () -> writer.recordReversal(loss, 1, 3, ADMIN, ActorRole.ADMIN, "Apelacion"), "reversion"),
                () -> assertEquals(2, ledgerRows(accountId).size(), "solo el inicial y la perdida"));
    }

    @Test
    @DisplayName("Cada tipo de movimiento resuelve su evento contable")
    void resolvesEventTypePerMovement() {
        assertAll(
                () -> assertEquals(LifeLedgerEventType.LIFE_CREDITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.INITIAL_CREDIT), "inicial"),
                () -> assertEquals(LifeLedgerEventType.LIFE_CREDITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.CHALLENGE_RECOVERY_CREDIT), "recuperacion"),
                () -> assertEquals(LifeLedgerEventType.LIFE_CREDITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.LIFE_PURCHASE_CREDIT), "compra"),
                () -> assertEquals(LifeLedgerEventType.LIFE_DEBITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.CHALLENGE_DEDUCT), "perdida"),
                () -> assertEquals(LifeLedgerEventType.LIFE_MOVEMENT_REVERSED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.LIFE_REVERSAL), "reversion"),
                () -> assertEquals(LifeLedgerEventType.LIFE_DEBITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_DEBIT),
                        "perdida por rectificacion"),
                () -> assertEquals(LifeLedgerEventType.LIFE_CREDITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.CHALLENGE_LOSS_ADJUSTMENT_CREDIT),
                        "devolucion por rectificacion"),
                () -> assertEquals(LifeLedgerEventType.LIFE_DEBITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT),
                        "recuperacion quitada por rectificacion"),
                () -> assertEquals(LifeLedgerEventType.LIFE_CREDITED,
                        LifeLedgerEventType.resolveFrom(LifeMovementType.CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT),
                        "recuperacion acreditada por rectificacion"));
    }

    // ------------------------------------------------------------------ metricas (G12-HU83 T03)

    @Test
    @DisplayName("Cada asiento confirmado suma en accounting.lives.movements por su tipo; uno revertido no suma")
    void committedEntriesAreCountedByMovementType() {
        double initial = movements("initial_credit");
        double deducts = movements("challenge_deduct");

        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");
        setCounters(accountId, 2, 0, 1);
        transactionTemplate.executeWithoutResult(status ->
                writer.recordChallengeDeduct(accountId, 2, "chl-7", SystemActor.systemUserId()));
        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {
            writer.recordChallengeDeduct(accountId, 1, "chl-8", SystemActor.systemUserId());
            throw new IllegalStateException("fallo posterior de la liquidacion");
        }), "el llamador de prueba falla");

        assertAll(
                () -> assertEquals(1, movements("initial_credit") - initial, "el alta"),
                () -> assertEquals(1, movements("challenge_deduct") - deducts,
                        "solo el debito confirmado: el revertido no suma"),
                () -> assertEquals(2, ledgerRows(accountId).size(), "y el ledger dice lo mismo"));
    }

    /** El registro de la aplicacion es compartido entre tests: se mide la diferencia. */
    private double movements(String movementType) {
        return meterRegistry.get(LivesMetrics.MOVEMENTS).tag("movement_type", movementType).counter().count();
    }

    // ------------------------------------------------------------------ reversion

    private static final UUID ADMIN = UUID.fromString("7c9e6679-7425-40de-944b-e07fc1f90ae7");

    /** Pierde una vida como el cierre de un desafio: contadores primero, despues el asiento. */
    private LivesLedgerEntryEntity loseLife(UUID accountId, String challengeId) {
        setCounters(accountId, 2, 0, 1);
        return transactionTemplate.execute(status -> writer.recordChallengeDeduct(accountId, 2, challengeId,
                SystemActor.systemUserId()));
    }

    @Test
    @DisplayName("Una reversion se guarda enlazada al original, con su actor y su evento, y cumple los CHECK de la tabla")
    void reversalIsStoredWithItsActorAndEvent() throws Exception {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");
        LivesLedgerEntryEntity loss = loseLife(accountId, "chl-7");

        LivesLedgerEntryEntity reversal = transactionTemplate.execute(status -> writer.recordReversal(loss, 1, 3,
                ADMIN, ActorRole.ADMIN, "Apelacion aceptada"));

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT quantity, lives_after, movement_type,"
                + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                + " description, created_user FROM lives_ledgers WHERE id = ?", reversal.getId().toString());
        JsonNode event = payload(outboxRows(accountId).get(2));
        assertAll(
                () -> assertEquals(1, intValue(row.get("quantity")), "devuelve la vida"),
                () -> assertEquals(3, intValue(row.get("lives_after")), "livesAfter"),
                () -> assertEquals("LIFE_REVERSAL", row.get("movement_type"), "tipo"),
                () -> assertEquals("chl-7", row.get("source_reference_id"), "referencia del original"),
                () -> assertEquals(loss.getId().toString(), row.get("reversion_of_id"), "apunta al original"),
                () -> assertEquals(ADMIN.toString(), row.get("performed_by_actor_id"), "quien la pidio"),
                () -> assertEquals("ADMIN", row.get("performed_by_actor_role"), "con que rol"),
                () -> assertEquals("Apelacion aceptada", row.get("description"), "el motivo queda en el ledger"),
                () -> assertEquals(ADMIN.toString(), row.get("created_user"), "created_user"),
                () -> assertEquals(LifeLedgerEventType.LIFE_MOVEMENT_REVERSED.name(),
                        outboxRows(accountId).get(2).get("event_type"), "evento en la misma transaccion"),
                () -> assertEquals(loss.getId().toString(), event.get("reversion_of_id").asText(), "evento enlazado"),
                () -> assertEquals(1, event.get("quantity").asInt(), "quantity con signo"));
    }

    @Test
    @DisplayName("La reversion de un asiento se encuentra con lock, y una segunda reversion la frena el UNIQUE")
    void aSecondReversalOfTheSameEntryIsRejectedByTheDatabase() {
        UUID accountId = enroll(newKey(), new LifeParameters(1, 3, 3), "enr-1");
        LivesLedgerEntryEntity loss = loseLife(accountId, "chl-8");
        transactionTemplate.executeWithoutResult(status -> writer.recordReversal(loss, 1, 3, ADMIN, ActorRole.ADMIN,
                "Apelacion aceptada"));

        UUID found = transactionTemplate.execute(status -> ledgerRepository.findReversalOfForUpdate(loss.getId())
                .map(LivesLedgerEntryEntity::getReversionOfId).orElseThrow());

        assertEquals(loss.getId(), found);
        assertThrows(IllegalTransactionStateException.class, () -> ledgerRepository.findReversalOfForUpdate(loss.getId()),
                "the locking read needs a write transaction");
        assertThrows(InvalidDataAccessApiUsageException.class, () -> transactionTemplate.executeWithoutResult(status ->
                ledgerRepository.findReversalOfForUpdate(null)), "a missing original id is rejected, not read as empty");
        assertThrows(DataIntegrityViolationException.class, () -> transactionTemplate.executeWithoutResult(status ->
                writer.recordReversal(loss, 1, 3, ADMIN, ActorRole.ADMIN, "Otra vez")),
                "uq_lives_ledgers_reversion_of is the last line of defense");
        assertEquals(3, ledgerRows(accountId).size(), "initial credit, loss and a single reversal");
    }
}
