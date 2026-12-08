package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReconciliationSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesCohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerSums;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationJob;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.function.Function;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Entrega F de Persona 3 (solo conciliacion) contra MySQL real: reconstruye
 * currentLives y totalLivesLost desde el ledger y los compara con la cuenta,
 * sin corregir nada.
 *
 * <p>La perdida por desafio se simula como la hace Persona 6: los contadores se
 * fijan por SQL y el escritor solo registra el asiento. Las reversiones se
 * insertan con SQL nativo porque la reversion de vidas es Fase 2.</p>
 */
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@TestPropertySource(properties = {"app.lives.writer.enabled=true", "app.lives.reconciliation.enabled=true",
        "app.lives.reconciliation.job-enabled=true", "app.lives.reconciliation.batch-size=2",
        "app.lives.reconciliation.cron=0 30 4 * * *"})
class LivesReconciliationIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";
    private static final String REPORT_ROUTE = "/api/accounting/courses/{courseId}/lives-reconciliation";

    @Autowired
    private LivesReconciliationService reconciliation;
    @Autowired
    private LivesReconciliationJob job;
    @Autowired
    private LivesLedgerWriteService writer;
    @Autowired
    private InitialLivesPort initialLives;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private LifeHoldRepository lifeHolds;
    @Autowired
    private LivesLedgerRepository ledgerRepository;
    @Autowired
    private MockMvc mockMvc;
    /** Registro de la aplicacion: es compartido entre tests, asi que se mide la diferencia. */
    @Autowired
    private MeterRegistry meterRegistry;

    private final List<UUID> createdAccounts = new ArrayList<>();

    // ------------------------------------------------------------------ fixtures

    @AfterEach
    void deleteCreatedData() {
        // Exclusivo del fixture: la aplicacion nunca borra asientos ni cuentas.
        for (UUID id : createdAccounts) {
            jdbcTemplate.update("DELETE FROM life_holds WHERE account_id = ?", id.toString());
            jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id.toString());
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL",
                    id.toString());
            LedgerCleanup.delete(jdbcTemplate, "DELETE FROM lives_ledgers WHERE account_id = ?", id.toString());
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id.toString());
        }
        createdAccounts.clear();
    }

    private UUID enroll(AccountKey key, int initial, int max) {
        UUID accountId = transactionTemplate.execute(status -> {
            String enrollmentId = UUID.randomUUID().toString();
            StudentAccount account = accounts.create(key, enrollmentId, USER);
            initialLives.initialize(account, new LifeParameters(1, initial, max), enrollmentId);
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
        return accountId;
    }

    private static AccountKey newKey(String cohort) {
        return new AccountKey(UUID.randomUUID().toString(), cohort);
    }

    /** Pierde una vida como Persona 6: contadores primero, despues el asiento. */
    private LivesLedgerEntryEntity loseLife(UUID accountId, String challengeId) {
        return transactionTemplate.execute(status -> {
            StudentAccount account = accounts.lockById(accountId);
            int livesAfter = account.getCurrentLives() - 1;
            entityOf(account).setCurrentLives(livesAfter);
            entityOf(account).setTotalLivesLost(account.getTotalLivesLost() + 1);
            accounts.saveLocked(account);
            return writer.recordChallengeDeduct(accountId, livesAfter, challengeId, SystemActor.systemUserId());
        });
    }

    /** Reversion por SQL nativo (Fase 2): +1 enlazada a la perdida original. */
    private void insertReversal(UUID accountId, LivesLedgerEntryEntity original, int livesAfter) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbcTemplate.update("INSERT INTO lives_ledgers (id, account_id, quantity, lives_after, movement_type,"
                        + " source_reference_id, reversion_of_id, performed_by_actor_id, performed_by_actor_role,"
                        + " created_datetime, created_user, last_updated_datetime, last_updated_user)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), accountId.toString(), -original.getQuantity(), livesAfter,
                LifeMovementType.LIFE_REVERSAL.name(), original.getSourceReferenceId(), original.getId().toString(),
                USER, "ADMIN", now, USER, now, USER);
    }

    /** Compra de una vida como la acredita Persona 3: contador primero, despues el asiento. */
    private void buyLife(UUID accountId, String orderId) {
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.lockById(accountId);
            int livesAfter = account.getCurrentLives() + 1;
            entityOf(account).setCurrentLives(livesAfter);
            accounts.saveLocked(account);
            writer.recordCreditEntry(accountId, 1, livesAfter, LifeMovementType.LIFE_PURCHASE_CREDIT, orderId,
                    SystemActor.systemUserId());
        });
    }

    /** Reserva de una vida al empezar un desafio: hold PENDING y reservedLives en la misma transaccion. */
    private void reserveLife(UUID accountId, AccountKey key, String challengeId) {
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.lockById(accountId);
            lifeHolds.insert(LifeHoldEntity.open(UUID.randomUUID(), accountId, key.studentId(),
                    key.courseCohortId(), challengeId, USER));
            entityOf(account).setReservedLives(account.getReservedLives() + 1);
            accounts.saveLocked(account);
        });
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String role) {
        return request.header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", USER).header("X-User-Roles", role);
    }

    private void setCounters(UUID accountId, int currentLives, int totalLivesLost) {
        jdbcTemplate.update("UPDATE student_accounts SET current_lives = ?, total_lives_lost = ? WHERE id = ?",
                currentLives, totalLivesLost, accountId.toString());
    }

    private Map<String, Object> counters(UUID accountId) {
        return jdbcTemplate.queryForMap("SELECT current_lives, total_lives_lost FROM student_accounts WHERE id = ?",
                accountId.toString());
    }

    // ------------------------------------------------------------------ tests

    @Test
    @DisplayName("Alta, compra de cero y perdidas reconstruyen los dos contadores")
    void consistentAccount() {
        UUID accountId = enroll(newKey(UUID.randomUUID().toString()), 3, 3);
        transactionTemplate.executeWithoutResult(status -> writer.recordCreditEntry(accountId, 0, 3,
                LifeMovementType.LIFE_PURCHASE_CREDIT, "ord-1", SystemActor.systemUserId()));
        loseLife(accountId, "chl-1");
        loseLife(accountId, "chl-2");

        LivesReconciliationResult result = reconciliation.reconcileAccount(accountId);

        assertAll(
                () -> assertEquals(LivesReconciliationStatus.CONSISTENT, result.status(), "estado"),
                () -> assertEquals(1, result.observedCurrentLives(), "observado"),
                () -> assertEquals(1L, result.reconstructedCurrentLives(), "3 + 0 - 1 - 1"),
                () -> assertEquals(2, result.observedTotalLivesLost(), "dos perdidas guardadas"),
                () -> assertEquals(2L, result.reconstructedTotalLivesLost(), "dos perdidas"));
    }

    @Test
    @DisplayName("Una perdida revertida se compensa en currentLives y en totalLivesLost")
    void revertedLossIsCompensated() {
        UUID accountId = enroll(newKey(UUID.randomUUID().toString()), 3, 3);
        LivesLedgerEntryEntity first = loseLife(accountId, "chl-1");
        loseLife(accountId, "chl-2");
        loseLife(accountId, "chl-3");
        insertReversal(accountId, first, 1);
        setCounters(accountId, 1, 2);

        LivesReconciliationResult result = reconciliation.reconcileAccount(accountId);

        assertAll(
                () -> assertEquals(LivesReconciliationStatus.CONSISTENT, result.status(), "estado"),
                () -> assertEquals(1L, result.reconstructedCurrentLives(), "3 - 3 + 1"),
                () -> assertEquals(2L, result.reconstructedTotalLivesLost(), "tres perdidas, una revertida"));
    }

    @Test
    @DisplayName("La lectura por lote reconstruye lo mismo que la lectura por cuenta, con reversiones y sin asientos")
    void batchReadMatchesTheOneByOneRead() {
        String cohort = UUID.randomUUID().toString();
        UUID bought = enroll(newKey(cohort), 3, 5);
        buyLife(bought, UUID.randomUUID().toString());
        UUID reverted = enroll(newKey(cohort), 3, 3);
        LivesLedgerEntryEntity first = loseLife(reverted, "chl-1");
        loseLife(reverted, "chl-2");
        insertReversal(reverted, first, 2);
        setCounters(reverted, 2, 1);
        UUID unknown = UUID.randomUUID();
        List<UUID> ids = List.of(bought, reverted, unknown);

        Map<UUID, LivesLedgerSums> sums = ledgerRepository.reconciliationSums(ids);
        Map<UUID, AccountReconciliationSnapshot> snapshots = accounts.findReconciliationSnapshots(ids).stream()
                .collect(Collectors.toMap(AccountReconciliationSnapshot::accountId, Function.identity()));

        for (UUID id : List.of(bought, reverted)) {
            assertEquals(new LivesLedgerSums(ledgerRepository.sumQuantity(id), ledgerRepository.sumNetLivesLost(id),
                    ledgerRepository.existsInitialCredit(id)), sums.get(id), "same rule as the one-by-one read");
        }
        assertAll(
                () -> assertEquals(new LivesLedgerSums(4, 0, true), sums.get(bought), "3 + 1"),
                () -> assertEquals(new LivesLedgerSums(2, 1, true), sums.get(reverted), "3 - 2 + 1, one loss reverted"),
                () -> assertFalse(sums.containsKey(unknown), "an account without entries is not in the sums"),
                () -> assertEquals(Set.of(bought, reverted), snapshots.keySet(), "only existing accounts"),
                () -> assertEquals(4, snapshots.get(bought).currentLives(), "stored lives"),
                () -> assertEquals(1, snapshots.get(reverted).totalLivesLost(), "stored lives lost"));
    }

    @Test
    @DisplayName("Detecta una diferencia de currentLives y no la corrige")
    void detectsCurrentLivesDiscrepancy() {
        UUID accountId = enroll(newKey(UUID.randomUUID().toString()), 3, 3);
        setCounters(accountId, 2, 0);

        LivesReconciliationResult result = reconciliation.reconcileAccount(accountId);

        assertAll(
                () -> assertEquals(LivesReconciliationStatus.DISCREPANCY, result.status(), "estado"),
                () -> assertEquals(2, result.observedCurrentLives(), "2 vidas guardadas"),
                () -> assertEquals(3L, result.reconstructedCurrentLives(), "contra 3 en el ledger"),
                () -> assertEquals(0L, result.reconstructedTotalLivesLost(), "perdidas coinciden"),
                () -> assertEquals(2, ((Number) counters(accountId).get("current_lives")).intValue(),
                        "la conciliacion nunca corrige"));
    }

    @Test
    @DisplayName("Detecta una diferencia de totalLivesLost aunque currentLives coincida")
    void detectsLostDiscrepancyAlone() {
        UUID accountId = enroll(newKey(UUID.randomUUID().toString()), 3, 3);
        setCounters(accountId, 3, 4);

        LivesReconciliationResult result = reconciliation.reconcileAccount(accountId);

        assertAll(
                () -> assertEquals(LivesReconciliationStatus.DISCREPANCY, result.status(), "estado"),
                () -> assertEquals(3L, result.reconstructedCurrentLives(), "vidas coinciden"),
                () -> assertEquals(4, result.observedTotalLivesLost(), "4 perdidas guardadas"),
                () -> assertEquals(0L, result.reconstructedTotalLivesLost(), "contra ninguna en el ledger"),
                () -> assertEquals(4, ((Number) counters(accountId).get("total_lives_lost")).intValue(),
                        "la conciliacion nunca corrige"));
    }

    @Test
    @DisplayName("Sin INITIAL_CREDIT el historial es incompleto: no concluyente, no discrepancia")
    void missingInitialCreditIsInconclusive() {
        UUID accountId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " current_lives, created_user, last_updated_user) VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', "
                            + "?, ?, ?, ?, ?, ?)",
                accountId.toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), 3, USER, USER);
        createdAccounts.add(accountId);

        LivesReconciliationResult result = reconciliation.reconcileAccount(accountId);

        assertEquals(LivesReconciliationStatus.INCONCLUSIVE, result.status(), "no se inventa una diferencia");
    }

    @Test
    @DisplayName("La cohorte se recorre en lotes, con cuentas inactivas y sin mezclar otras cohortes")
    void reconcilesWholeCohortInBatches() {
        String cohort = UUID.randomUUID().toString();
        UUID first = enroll(newKey(cohort), 3, 3);
        UUID second = enroll(newKey(cohort), 2, 3);
        UUID third = enroll(newKey(cohort), 1, 3);
        UUID otherCohort = enroll(newKey(UUID.randomUUID().toString()), 3, 3);
        jdbcTemplate.update("UPDATE student_accounts SET is_active = false WHERE id = ?", third.toString());
        setCounters(second, 0, 0);

        LivesCohortReconciliationReport report = reconciliation.reconcileCohort(cohort, 2);

        List<UUID> reconciled = report.results().stream().map(LivesReconciliationResult::accountId).toList();
        assertAll(
                () -> assertEquals(3, reconciled.size(), "las tres cuentas de la cohorte"),
                () -> assertTrue(reconciled.containsAll(List.of(first, second, third)), "incluye la inactiva"),
                () -> assertTrue(!reconciled.contains(otherCohort), "no mezcla cohortes"),
                () -> assertEquals(1, report.results().stream()
                        .filter(r -> r.status() == LivesReconciliationStatus.DISCREPANCY).count(),
                        "solo la cuenta alterada"));
    }

    @Test
    @DisplayName("El job recorre todas las cohortes en lotes, marca las discrepancias y no corrige nada")
    void reconcilesEveryCohortInBatches() {
        UUID consistent = enroll(newKey(UUID.randomUUID().toString()), 3, 3);
        UUID otherCohort = enroll(newKey(UUID.randomUUID().toString()), 2, 3);
        UUID inactive = enroll(newKey(UUID.randomUUID().toString()), 1, 3);
        UUID altered = enroll(newKey(UUID.randomUUID().toString()), 3, 3);
        jdbcTemplate.update("UPDATE student_accounts SET is_active = false WHERE id = ?", inactive.toString());
        setCounters(altered, 1, 0);

        LivesReconciliationRunSummary summary = job.run();

        // La base es compartida con otras pruebas: se verifican las cuentas propias, no totales exactos.
        assertAll(
                () -> assertEquals(summary.checkedAccounts(), summary.consistentAccounts()
                        + summary.discrepancyAccounts() + summary.inconclusiveAccounts(), "cada cuenta una vez"),
                () -> assertTrue(summary.checkedAccounts() >= 4, "lotes de 2: recorre mas de un lote"),
                () -> assertTrue(summary.discrepancyAccounts() >= 1),
                () -> assertTrue(summary.flaggedAccountIds().contains(altered), "marca la cuenta alterada"),
                () -> assertFalse(summary.flaggedAccountIds().contains(consistent)),
                () -> assertFalse(summary.flaggedAccountIds().contains(otherCohort)),
                () -> assertFalse(summary.flaggedAccountIds().contains(inactive), "la inactiva tambien se concilia"),
                () -> assertEquals(1, counters(altered).get("current_lives"), "no corrige el contador"),
                () -> assertFalse(summary.finishedAt().isBefore(summary.startedAt())));
    }

    // ------------------------------------------------------------------ T03: alerta visible solo para ADMIN

    @Test
    @DisplayName("Una discrepancia deja una alerta WARN con ambos valores de cada contador y la cuenta intacta")
    void discrepancyLogsAnAlertWithBothValues(CapturedOutput output) {
        AccountKey key = newKey(UUID.randomUUID().toString());
        UUID accountId = enroll(key, 3, 3);
        setCounters(accountId, 1, 4);

        reconciliation.reconcileAccount(accountId);

        String alert = output.getOut().lines()
                .filter(line -> line.contains("LIVES_RECONCILIATION_DISCREPANCY account=" + accountId))
                .findFirst().orElseThrow(() -> new AssertionError("sin linea de alerta para " + accountId));
        assertAll(
                () -> assertTrue(alert.contains("WARN")),
                () -> assertTrue(alert.contains("student=" + key.studentId())),
                () -> assertTrue(alert.contains("course=" + key.courseCohortId())),
                () -> assertTrue(alert.contains("currentLives observed=1 reconstructed=3")),
                () -> assertTrue(alert.contains("totalLivesLost observed=4 reconstructed=0")),
                () -> assertEquals(1, counters(accountId).get("current_lives"), "no corrige el contador"));
    }

    @Test
    @DisplayName("ADMIN recibe el reporte de la cohorte con la discrepancia y sus valores, sin corregir nada")
    void adminReadsCohortReport() throws Exception {
        String cohort = UUID.randomUUID().toString();
        enroll(newKey(cohort), 3, 3);
        AccountKey alteredKey = newKey(cohort);
        UUID altered = enroll(alteredKey, 3, 3);
        setCounters(altered, 1, 0);

        List<String> auditLines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            mockMvc.perform(as(get(REPORT_ROUTE, cohort), "ADMIN"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.courseCohortId").doesNotExist())
                    .andExpect(jsonPath("$.course_cohort_id").value(cohort))
                    .andExpect(jsonPath("$.results.length()").value(2))
                    .andExpect(jsonPath("$.results[?(@.status == 'DISCREPANCY')].account_id")
                            .value(altered.toString()))
                    .andExpect(jsonPath("$.results[?(@.status == 'DISCREPANCY')].student_id")
                            .value(alteredKey.studentId()))
                    .andExpect(jsonPath("$.results[?(@.status == 'DISCREPANCY')].observed_current_lives").value(1))
                    .andExpect(jsonPath("$.results[?(@.status == 'DISCREPANCY')].reconstructed_current_lives")
                            .value(3))
                    .andExpect(jsonPath("$.results[?(@.status == 'CONSISTENT')].account_id").isNotEmpty());
            auditLines = audit.lines("LIVES_RECONCILIATION_REQUESTED");
        }
        assertEquals(1, counters(altered).get("current_lives"), "el reporte no corrige el contador");
        assertEquals(1, auditLines.size(), "una linea de auditoria por pedido");
        Map<String, String> fields = AuditLogCapture.fields(auditLines.get(0));
        assertAll(
                () -> assertEquals("USER", fields.get("actorType")),
                () -> assertEquals(USER, fields.get("actor"), "el X-User-Id del ADMIN"),
                () -> assertEquals("ADMIN", fields.get("role")),
                () -> assertEquals(cohort, fields.get("reference"), "la cohorte conciliada"),
                () -> assertEquals("SUCCESS", fields.get("result")),
                () -> assertEquals("200", fields.get("batchSize")),
                () -> assertEquals("2", fields.get("accounts")),
                () -> assertEquals("1", fields.get("discrepancies")),
                () -> assertEquals("0", fields.get("inconclusive")));
    }

    @Test
    @DisplayName("La corrida del job, sin un ADMIN detras, no deja la linea del reporte")
    void theJobLeavesNoReportLine() {
        String cohort = UUID.randomUUID().toString();
        enroll(newKey(cohort), 3, 3);

        List<String> auditLines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            job.run();
            auditLines = audit.lines("LIVES_RECONCILIATION_REQUESTED");
        }

        assertTrue(auditLines.isEmpty(), "el job llama a reconcileAll, que no pasa por requestCohortReport");
    }

    @Test
    @DisplayName("El reporte es solo para ADMIN: ALUMNO y PROFESOR reciben 403 y sin identidad 401")
    void reportIsAdminOnly() throws Exception {
        String cohort = UUID.randomUUID().toString();

        mockMvc.perform(as(get(REPORT_ROUTE, cohort), "ALUMNO")).andExpect(status().isForbidden());
        mockMvc.perform(as(get(REPORT_ROUTE, cohort), "PROFESOR")).andExpect(status().isForbidden());
        mockMvc.perform(get(REPORT_ROUTE, cohort)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Un lote fuera de 1..500 responde 400 y una cohorte sin cuentas, un reporte vacio")
    void rejectsInvalidBatchAndReportsEmptyCohort() throws Exception {
        String cohort = UUID.randomUUID().toString();

        mockMvc.perform(as(get(REPORT_ROUTE, cohort).param("batchSize", "0"), "ADMIN"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("batchSize"))
                .andExpect(jsonPath("$.errors[0].params.max").value(500));
        mockMvc.perform(as(get(REPORT_ROUTE, cohort).param("batchSize", "501"), "ADMIN"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(as(get(REPORT_ROUTE, cohort), "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results.length()").value(0));
    }

    // ------------------------------------------------------------------ T06: sin bloquear las operaciones de vidas

    @Test
    @DisplayName("La conciliacion en paralelo no bloquea ni rechaza perdidas, compras ni reservas, sin falsos positivos")
    void reconciliationDoesNotBlockLifeOperations() throws Exception {
        String cohort = UUID.randomUUID().toString();
        List<AccountKey> keys = new ArrayList<>();
        List<UUID> ids = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            AccountKey key = newKey(cohort);
            keys.add(key);
            ids.add(enroll(key, 3, 3));
        }
        Queue<LivesReconciliationResult> seen = new ConcurrentLinkedQueue<>();
        AtomicBoolean operationsDone = new AtomicBoolean();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(ids.size() + 1, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            Future<?> reconciler = pool.submit(() -> {
                start.await();
                while (!operationsDone.get()) {
                    seen.addAll(reconciliation.reconcileCohort(cohort, 2).results());
                }
                return null;
            });
            List<Future<?>> operations = new ArrayList<>();
            for (int index = 0; index < ids.size(); index++) {
                UUID accountId = ids.get(index);
                AccountKey key = keys.get(index);
                int accountIndex = index;
                operations.add(pool.submit(() -> {
                    start.await();
                    for (int round = 0; round < 3; round++) {
                        loseLife(accountId, "chl-" + round);
                        // En Mercado el orderId es unico en todo el sistema (indice unico por orden).
                        buyLife(accountId, "ord-" + accountIndex + "-" + round);
                    }
                    reserveLife(accountId, key, "chl-reserved");
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> operation : operations) {
                operation.get(60, TimeUnit.SECONDS);
            }
            operationsDone.set(true);
            reconciler.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        LivesCohortReconciliationReport finalReport = reconciliation.reconcileCohort(cohort, 2);
        assertAll(
                () -> assertFalse(seen.isEmpty(), "la conciliacion corrio mientras habia operaciones"),
                () -> assertTrue(seen.stream().allMatch(r -> r.status() == LivesReconciliationStatus.CONSISTENT),
                        "ninguna foto inconsistente produjo una falsa discrepancia"),
                () -> assertTrue(finalReport.results().stream()
                        .allMatch(r -> r.status() == LivesReconciliationStatus.CONSISTENT)),
                () -> ids.forEach(id -> {
                    Map<String, Object> values = jdbcTemplate.queryForMap("SELECT current_lives, total_lives_lost,"
                            + " reserved_lives FROM student_accounts WHERE id = ?", id.toString());
                    assertEquals(3, values.get("current_lives"), "tres perdidas y tres compras");
                    assertEquals(3, values.get("total_lives_lost"));
                    assertEquals(1, values.get("reserved_lives"), "la reserva no fue rechazada");
                }));
    }

    // ------------------------------------------------------------------ G12-HU83 T05: metricas

    @Test
    @DisplayName("Un descuadre suma en accounting.lives.reconciliation.discrepancies sin corregir ninguna cuenta")
    void discrepancyIsCountedAndNothingIsCorrected() {
        String cohort = UUID.randomUUID().toString();
        enroll(newKey(cohort), 3, 3);
        UUID altered = enroll(newKey(cohort), 3, 3);
        setCounters(altered, 1, 0);
        double discrepancies = discrepancies("discrepancy");
        double inconclusive = discrepancies("inconclusive");

        LivesCohortReconciliationReport report = reconciliation.reconcileCohort(cohort, 200);

        assertAll(
                () -> assertEquals(1, report.results().stream()
                        .filter(r -> r.status() == LivesReconciliationStatus.DISCREPANCY).count()),
                () -> assertEquals(1, discrepancies("discrepancy") - discrepancies,
                        "una alerta, una suma: la misma cuenta que deja su linea LIVES_RECONCILIATION_DISCREPANCY"),
                () -> assertEquals(0, discrepancies("inconclusive") - inconclusive),
                () -> assertEquals(1, counters(altered).get("current_lives"), "no corrige: sigue en 1"),
                () -> assertEquals(0, counters(altered).get("total_lives_lost")));
    }

    private double discrepancies(String status) {
        return meterRegistry.get(LivesReconciliationMetrics.DISCREPANCIES).tag("result", status).counter().count();
    }
}
