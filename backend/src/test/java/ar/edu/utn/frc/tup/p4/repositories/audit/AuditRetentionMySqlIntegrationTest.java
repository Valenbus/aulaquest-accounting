package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.dtos.audit.ArchivedCohort;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionSchedule;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables;
import ar.edu.utn.frc.tup.p4.services.impl.audit.AuditRetentionJob;
import ar.edu.utn.frc.tup.p4.services.impl.audit.RetentionParametersClient;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * La retencion de auditoria contra el esquema real (B2): toda tabla de auditoria esta
 * vinculada a su cohorte o excluida con motivo, cada vinculo existe como columna, el lector
 * solo devuelve los archivados COMPLETED, y el borrado vacia en tandas la auditoria de una
 * cohorte sin tocar la de otra ni las tablas de negocio.
 */
@TestPropertySource(properties = "app.audit.retention.enabled=true")
class AuditRetentionMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String SYSTEM = "00000000-0000-0000-0000-000000000000";

    // Corto: student_accounts.course_cohort_id es CHAR(36).
    private final String prefix = "ret-" + UUID.randomUUID().toString().substring(0, 8) + "-";

    private final List<String> accounts = new ArrayList<>();

    @Autowired
    private ArchivedCohortReader reader;

    @Autowired
    private AuditRetentionPurger purger;

    @Autowired
    private AuditLogger auditLogger;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext context;

    @AfterEach
    void cleanUp() {
        for (String account : accounts) {
            for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
                if (table.link() == AuditRetentionTables.Link.ACCOUNT_ID) {
                    jdbc.update("DELETE FROM `" + table.name() + "` WHERE account_id = ?", account);
                }
            }
            jdbc.update("DELETE FROM audit_entries WHERE account_id = ?", account);
            jdbc.update("DELETE FROM student_accounts_audit WHERE id = ?", account);
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account);
        }
        jdbc.update("DELETE FROM cohort_archive_jobs_audit WHERE course_cohort_id LIKE ?", prefix + "%");
        jdbc.update("DELETE FROM cohort_archive_jobs WHERE course_cohort_id LIKE ?", prefix + "%");
    }

    @Test
    @DisplayName("Toda tabla de auditoria del esquema esta vinculada a su cohorte o excluida con motivo")
    void everyAuditTableIsCoveredOrExcluded() {
        List<String> schema = jdbc.queryForList("SELECT TABLE_NAME FROM information_schema.TABLES "
                + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE' "
                + "AND (TABLE_NAME LIKE '%\\_audit' OR TABLE_NAME = 'audit_entries')", String.class);
        List<String> known = Stream.concat(AuditRetentionTables.COVERED.stream().map(AuditRetentionTables.Table::name),
                AuditRetentionTables.EXCLUDED.keySet().stream()).toList();

        assertThat(known).as("add a new audit table to AuditRetentionTables, covered or excluded")
                .containsExactlyInAnyOrderElementsOf(schema);
        assertThat(AuditRetentionTables.COVERED).extracting(AuditRetentionTables.Table::name)
                .doesNotContainAnyElementsOf(AuditRetentionTables.EXCLUDED.keySet());
    }

    @Test
    @DisplayName("Cada tabla vinculada tiene la columna de su vinculo")
    void everyLinkColumnExists() {
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            Integer columns = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.COLUMNS "
                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?", Integer.class,
                    table.name(), table.link().column());

            assertThat(columns).as("%s.%s", table.name(), table.link().column()).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("Cada tabla vinculada tiene exactamente un indice que empieza por la columna de su vinculo")
    void everyLinkColumnIsIndexed() {
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            // Exactly one: a second index on the same column is redundant and costs every insert of the trigger.
            Integer indexes = jdbc.queryForObject("SELECT COUNT(DISTINCT INDEX_NAME) FROM information_schema.STATISTICS "
                    + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ? AND SEQ_IN_INDEX = 1",
                    Integer.class, table.name(), table.link().column());

            assertThat(indexes).as("the purge filters %s by %s: index it once", table.name(), table.link().column())
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("El lector devuelve solo los archivados COMPLETED, con su fecha de fin y del mas viejo al mas nuevo")
    void readsOnlyCompletedArchivesOldestFirst() {
        LocalDateTime older = LocalDateTime.of(2021, 3, 1, 10, 30, 15);
        LocalDateTime newer = LocalDateTime.of(2024, 11, 5, 8, 0, 0);
        insert(prefix + "open", "OPEN", null);
        insert(prefix + "pending", "PENDING", null);
        insert(prefix + "newer", "COMPLETED", newer);
        insert(prefix + "older", "COMPLETED", older);

        List<ArchivedCohort> mine = reader.completed().stream()
                .filter(cohort -> cohort.courseCohortId().startsWith(prefix)).toList();

        assertThat(mine).containsExactly(new ArchivedCohort(TestOrganizations.TEST_ORGANIZATION_ID, prefix + "older", older),
                new ArchivedCohort(TestOrganizations.TEST_ORGANIZATION_ID, prefix + "newer", newer));
    }

    @Test
    @DisplayName("El lector deja afuera una cohorte archivada que todavia tiene alguna cuenta activa")
    void skipsArchivedCohortsWithActiveAccounts() {
        LocalDateTime archived = LocalDateTime.of(2020, 3, 1, 0, 0);
        insert(prefix + "empty", "COMPLETED", archived);
        account(prefix + "empty", false);
        insert(prefix + "busy", "COMPLETED", archived);
        account(prefix + "busy", false);
        account(prefix + "busy", true);

        List<String> mine = reader.completed().stream().map(ArchivedCohort::courseCohortId)
                .filter(cohort -> cohort.startsWith(prefix)).toList();

        assertThat(mine).containsExactly(prefix + "empty");
    }

    @Test
    @DisplayName("El borrado vacia en tandas las tablas de auditoria de la cohorte y nada mas")
    void purgesOnlyTheAuditRowsOfTheCohortInBatches() {
        String expired = prefix + "expired";
        String other = prefix + "other";
        insert(expired, "COMPLETED", LocalDateTime.of(2020, 3, 1, 0, 0));
        insert(other, "COMPLETED", LocalDateTime.of(2020, 3, 1, 0, 0));
        String expiredAccount = account(expired);
        String otherAccount = account(other);
        for (int line = 0; line < 3; line++) {
            audit(expiredAccount);
        }
        audit(otherAccount);
        long otherBefore = auditRowsOf(other);

        long deleted = 0;
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            int batch;
            do {
                batch = purger.purgeBatch(table, TestOrganizations.TEST_ORGANIZATION_ID, expired, 2);
                deleted += batch;
            } while (batch == 2);
        }

        // 3 audit_entries, 3 audit_entries_audit, 1 student_accounts_audit y 1 cohort_archive_jobs_audit.
        assertThat(deleted).isEqualTo(8);
        assertThat(auditRowsOf(expired)).isZero();
        assertThat(auditRowsOf(other)).isEqualTo(otherBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM student_accounts WHERE id = ?", Long.class,
                expiredAccount)).as("business table untouched").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cohort_archive_jobs WHERE course_cohort_id = ?",
                Long.class, expired)).as("business table untouched").isEqualTo(1);
    }

    @Test
    @DisplayName("Cada tabla vinculada por account_id se vacia de verdad para la cohorte, y solo para ella")
    void everyAccountLinkedTableIsReallyPurged() {
        String expired = prefix + "each";
        String other = prefix + "keep";
        String expiredAccount = account(expired);
        String otherAccount = account(other);
        List<AuditRetentionTables.Table> byAccount = AuditRetentionTables.COVERED.stream()
                .filter(table -> table.link() == AuditRetentionTables.Link.ACCOUNT_ID).toList();
        for (AuditRetentionTables.Table table : byAccount) {
            insertAuditRow(table.name(), expiredAccount);
            insertAuditRow(table.name(), otherAccount);
        }

        // audit_entries tiene trigger: su fila suma otra en audit_entries_audit. Se compara con el antes.
        Map<String, Long> otherBefore = new java.util.HashMap<>();
        for (AuditRetentionTables.Table table : byAccount) {
            assertThat(rowsOfAccount(table.name(), expiredAccount)).as("%s seeded", table.name()).isPositive();
            otherBefore.put(table.name(), rowsOfAccount(table.name(), otherAccount));
        }

        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            purger.purgeBatch(table, TestOrganizations.TEST_ORGANIZATION_ID, expired, 100);
        }

        for (AuditRetentionTables.Table table : byAccount) {
            assertThat(rowsOfAccount(table.name(), expiredAccount)).as("%s, expired cohort", table.name()).isZero();
            assertThat(rowsOfAccount(table.name(), otherAccount)).as("%s, other cohort", table.name())
                    .isEqualTo(otherBefore.get(table.name()));
        }
    }

    @Test
    @DisplayName("count cuenta las filas de la cohorte sin borrar, y una tabla fuera de la lista se rechaza")
    void countsWithoutDeletingAndRejectsATableOutsideTheList() {
        String cohort = prefix + "counted";
        audit(account(cohort));
        AuditRetentionTables.Table auditEntries = AuditRetentionTables.COVERED.get(0);

        assertThat(purger.count(auditEntries, TestOrganizations.TEST_ORGANIZATION_ID, cohort)).isEqualTo(1);
        assertThat(purger.count(auditEntries, TestOrganizations.TEST_ORGANIZATION_ID, cohort)).isEqualTo(1);
        // @Repository traduce el IllegalArgumentException, como cualquier falla de un repositorio.
        assertThatThrownBy(() -> purger.purgeBatch(new AuditRetentionTables.Table("student_accounts",
                AuditRetentionTables.Link.ACCOUNT), TestOrganizations.TEST_ORGANIZATION_ID, cohort, 10))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasRootCauseInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> purger.purgeBatch(auditEntries, TestOrganizations.TEST_ORGANIZATION_ID, cohort, 0))
                .isInstanceOf(InvalidDataAccessApiUsageException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM student_accounts WHERE course_cohort_id = ?",
                Long.class, cohort)).as("the rejected call deleted nothing").isEqualTo(1);
    }

    @Test
    @DisplayName("El borrado y el conteo solo ven filas de la organizacion pedida: la cohorte de otra no se toca")
    void aPurgeOfAnotherOrganizationDeletesNothing() {
        String cohort = prefix + "foreign";
        audit(account(cohort));
        AuditRetentionTables.Table auditEntries = AuditRetentionTables.COVERED.get(0);
        String anotherOrganization = TestOrganizations.OTHER;

        assertThat(purger.count(auditEntries, anotherOrganization, cohort)).isZero();
        assertThat(purger.purgeBatch(auditEntries, anotherOrganization, cohort, 100)).isZero();
        assertThat(purger.count(auditEntries, TestOrganizations.TEST_ORGANIZATION_ID, cohort)).isEqualTo(1);
    }

    @Test
    @DisplayName("Con el flag prendido estan el cliente, el lector, el calendario, el borrado y el job")
    void theRetentionBeansExistWhenEnabled() {
        assertThat(context.getBeansOfType(RetentionParametersClient.class)).hasSize(1);
        assertThat(context.getBeansOfType(ArchivedCohortReader.class)).hasSize(1);
        assertThat(context.getBeansOfType(AuditRetentionSchedule.class)).hasSize(1);
        assertThat(context.getBeansOfType(AuditRetentionPurger.class)).hasSize(1);
        assertThat(context.getBeansOfType(AuditRetentionJob.class)).hasSize(1);
    }

    private long auditRowsOf(String cohort) {
        long rows = 0;
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            rows += purger.count(table, TestOrganizations.TEST_ORGANIZATION_ID, cohort);
        }
        return rows;
    }

    private long rowsOfAccount(String table, String account) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM `" + table + "` WHERE account_id = ?", Long.class, account);
    }

    // Una fila de auditoria minima, armada desde el esquema: cada columna obligatoria sin default
    // recibe un valor de su tipo, y account_id la cuenta. Asi el test sigue la tabla aunque cambie.
    private void insertAuditRow(String table, String account) {
        List<Map<String, Object>> columns = jdbc.queryForList("SELECT COLUMN_NAME, DATA_TYPE, COLUMN_TYPE, "
                + "CHARACTER_MAXIMUM_LENGTH FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                + "AND TABLE_NAME = ? AND (COLUMN_NAME IN ('account_id', 'organization_id') OR (IS_NULLABLE = 'NO' "
                + "AND COLUMN_DEFAULT IS NULL AND EXTRA NOT LIKE '%auto_increment%'))", table);
        List<String> names = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        for (Map<String, Object> column : columns) {
            String name = (String) column.get("COLUMN_NAME");
            names.add("`" + name + "`");
            values.add("account_id".equals(name) ? account
                    : "organization_id".equals(name) ? TestOrganizations.TEST_ORGANIZATION_ID : sample(column));
        }
        jdbc.update("INSERT INTO `" + table + "` (" + String.join(", ", names) + ") VALUES ("
                + String.join(", ", java.util.Collections.nCopies(names.size(), "?")) + ")", values.toArray());
    }

    private static Object sample(Map<String, Object> column) {
        String type = ((String) column.get("DATA_TYPE")).toLowerCase(java.util.Locale.ROOT);
        return switch (type) {
            case "char", "varchar" -> {
                Number length = (Number) column.get("CHARACTER_MAXIMUM_LENGTH");
                String text = UUID.randomUUID().toString();
                yield text.substring(0, Math.min(text.length(), length.intValue()));
            }
            case "enum" -> {
                String definition = (String) column.get("COLUMN_TYPE");
                int start = definition.indexOf('\'') + 1;
                yield definition.substring(start, definition.indexOf('\'', start));
            }
            case "datetime", "timestamp" -> LocalDateTime.of(2020, 3, 1, 0, 0);
            case "date" -> java.time.LocalDate.of(2020, 3, 1);
            case "json" -> "{}";
            case "text", "mediumtext", "longtext", "tinytext" -> "x";
            default -> 0;
        };
    }

    private String account(String cohortId) {
        return account(cohortId, true);
    }

    private String account(String cohortId, boolean active) {
        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, "
                + "enrollment_id, total_balance, reserved_balance, current_lives, reserved_lives, "
                + "total_lives_lost, is_active, created_datetime, last_updated_datetime, created_user, "
                + "last_updated_user) "
                + "VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, ?, ?, 0, 0, 3, 0, 0, ?, "
                + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, ?, ?)",
                id, UUID.randomUUID().toString(), cohortId, UUID.randomUUID().toString(), active, SYSTEM, SYSTEM);
        accounts.add(id);
        return id;
    }

    private void audit(String accountId) {
        auditLogger.recordNow(AuditEvent.of("AUDIT_RETENTION_PROBE", AuditActor.system(), AuditResult.SUCCESS)
                .accountId(UUID.fromString(accountId)).build());
    }

    private void insert(String cohortId, String status, LocalDateTime completed) {
        boolean started = !"OPEN".equals(status);
        jdbc.update("INSERT INTO cohort_archive_jobs (id, organization_id, course_cohort_id, status, "
                        + "archive_event_id, requested_datetime, completed_datetime, created_user, last_updated_user) "
                        + "VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, ?, ?, ?, ?, ?, ?)",
                UUID.randomUUID().toString(), cohortId, status, started ? UUID.randomUUID().toString() : null,
                started ? LocalDateTime.of(2020, 1, 1, 0, 0) : null, completed, SYSTEM, SYSTEM);
    }
}
