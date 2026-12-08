package ar.edu.utn.frc.tup.p4.support.schema;

import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Harness de migraciones, pieza B: valida la normativa de la cátedra sobre el esquema
 * resultante de correr Flyway contra MySQL real, no sobre el SQL de las migraciones.
 * Un {@code @Test} por regla (R01...R10), más {@link #exceptionsAreStillNeeded()} para
 * que {@link SchemaExceptions} no acumule deuda ya corregida.
 *
 * <p>Las violaciones conocidas y aceptadas están en {@link SchemaExceptions}: si una
 * regla encuentra algo que no es tuyo y no está en ese mapa, no se agrega sin
 * justificarlo en el PR (ver skill {@code migraciones-flyway}).</p>
 */
class SchemaConformanceTest extends AbstractMySqlIntegrationTest {

    /** Tabla técnica de Flyway: nunca una tabla de negocio ni de auditoría. */
    private static final String FLYWAY_TABLE = "flyway_schema_history";

    /** Sufijo que distingue una tabla espejo de auditoría de una tabla base. */
    private static final String AUDIT_SUFFIX = "_audit";

    /** Tablas técnicas: no son de negocio, pero sí son "base" (R03, R04, R06, R09). */
    private static final Set<String> TECHNICAL_TABLES = Set.of("outbox_events", "processed_events");

    /**
     * Tablas append-only por diseño de dominio: solo llevan trigger de INSERT.
     * challenge_settlements es un registro de cierres, revoked_orders uno de ordenes revocadas,
     * audit_entries las lineas de auditoria guardadas e inventory_item_transitions las
     * transiciones de un item por un desafio: ninguna se actualiza.
     */
    private static final Set<String> INSERT_ONLY_TABLES = Set.of("coins_ledgers", "lives_ledgers",
            "outbox_events", "processed_events", "challenge_settlements", "revoked_orders",
            "audit_entries", "inventory_item_transitions", "challenge_result_revisions");

    /** Nombre de tabla o columna válido: minúsculas, dígitos y guion bajo, arranca con letra. */
    private static final Pattern SNAKE_CASE = Pattern.compile("^[a-z][a-z0-9_]*$");

    /** Columnas de auditoría obligatorias en toda tabla base, con su tipo exacto (R04). */
    private static final List<String[]> REQUIRED_AUDIT_COLUMNS = List.of(
            new String[] {"created_datetime", "datetime(6)"},
            new String[] {"created_user", "char(36)"},
            new String[] {"last_updated_datetime", "datetime(6)"},
            new String[] {"last_updated_user", "char(36)"},
            new String[] {"is_active", "tinyint(1)"}
    );

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void r01TableAndColumnNamesAreSnakeCase() {
        assertNoUnexpectedViolations(checkR01());
    }

    @Test
    void r02TablesUseInnoDbAndUtf8mb4() {
        assertNoUnexpectedViolations(checkR02());
    }

    @Test
    void r03BaseTablesHaveCharPrimaryKey() {
        assertNoUnexpectedViolations(checkR03());
    }

    @Test
    void r04BaseTablesHaveAuditColumns() {
        assertNoUnexpectedViolations(checkR04());
    }

    @Test
    void r05DeletedDatetimeIsNullableDatetimeWhenPresent() {
        assertNoUnexpectedViolations(checkR05());
    }

    @Test
    void r06DateColumnsUseTheRightSuffix() {
        assertNoUnexpectedViolations(checkR06());
    }

    @Test
    void r07EveryBaseTableHasItsAuditMirror() {
        assertNoUnexpectedViolations(checkR07());
    }

    @Test
    void r08AuditMirrorsMatchTheirBaseTable() {
        assertNoUnexpectedViolations(checkR08());
    }

    @Test
    void r09AuditTriggersAreCompleteAndConsistent() {
        assertNoUnexpectedViolations(checkR09());
    }

    @Test
    void r10ConstraintAndIndexNamesFollowTheConvention() {
        assertNoUnexpectedViolations(checkR10());
    }

    @Test
    void aLedgerEntryCanOnlyBeReversedOnce() {
        for (String table : List.of("coins_ledgers", "lives_ledgers")) {
            List<String> uniqueColumns = jdbc.queryForList(
                    "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.STATISTICS "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME = ? "
                            + "AND NON_UNIQUE = 0 ORDER BY SEQ_IN_INDEX",
                    String.class, table, "uq_" + table + "_reversion_of");
            assertThat(uniqueColumns).as(table).containsExactly("reversion_of_id");
        }
    }

    @Test
    void exceptionsAreStillNeeded() {
        Set<String> allViolations = new HashSet<>();
        allViolations.addAll(checkR01());
        allViolations.addAll(checkR02());
        allViolations.addAll(checkR03());
        allViolations.addAll(checkR04());
        allViolations.addAll(checkR05());
        allViolations.addAll(checkR06());
        allViolations.addAll(checkR07());
        allViolations.addAll(checkR08());
        allViolations.addAll(checkR09());
        allViolations.addAll(checkR10());

        List<String> obsolete = SchemaExceptions.EXCEPTIONS.keySet().stream()
                .filter(key -> !allViolations.contains(key))
                .map(key -> "Excepcion obsoleta: " + key + ", sacala de SchemaExceptions")
                .collect(Collectors.toList());
        assertThat(obsolete).isEmpty();
    }

    private List<String> checkR01() {
        List<String> violations = new ArrayList<>();
        for (String table : allTables()) {
            if (!SNAKE_CASE.matcher(table).matches()) {
                violations.add("R01:" + table);
            }
        }
        for (String table : allTables()) {
            for (String column : columnTypesByName(table).keySet()) {
                if (!SNAKE_CASE.matcher(column).matches()) {
                    violations.add("R01:" + table + "." + column);
                }
            }
        }
        return violations;
    }

    private List<String> checkR02() {
        List<String> violations = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT TABLE_NAME, ENGINE, TABLE_COLLATION FROM INFORMATION_SCHEMA.TABLES "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE' AND TABLE_NAME <> ?",
                FLYWAY_TABLE)) {
            String table = (String) row.get("TABLE_NAME");
            String engine = (String) row.get("ENGINE");
            String collation = (String) row.get("TABLE_COLLATION");
            boolean ok = "InnoDB".equalsIgnoreCase(engine) && collation != null && collation.startsWith("utf8mb4");
            if (!ok) {
                violations.add("R02:" + table);
            }
        }
        return violations;
    }

    private List<String> checkR03() {
        List<String> violations = new ArrayList<>();
        for (String table : baseTables()) {
            List<String> pkColumns = primaryKeyColumns(table);
            boolean ok = pkColumns.size() == 1 && "id".equals(pkColumns.get(0))
                    && "char(36)".equalsIgnoreCase(columnType(table, "id"));
            if (!ok) {
                violations.add("R03:" + table);
            }
        }
        return violations;
    }

    private List<String> checkR04() {
        List<String> violations = new ArrayList<>();
        for (String table : baseTables()) {
            for (String[] spec : REQUIRED_AUDIT_COLUMNS) {
                String column = spec[0];
                String expectedType = spec[1];
                Map<String, Object> row = columnRow(table, column);
                boolean ok = row != null
                        && expectedType.equalsIgnoreCase((String) row.get("COLUMN_TYPE"))
                        && "NO".equalsIgnoreCase((String) row.get("IS_NULLABLE"));
                if (!ok) {
                    violations.add("R04:" + table + "." + column);
                }
            }
        }
        return violations;
    }

    private List<String> checkR05() {
        List<String> violations = new ArrayList<>();
        for (String table : businessTables()) {
            Map<String, Object> row = columnRow(table, "deleted_datetime");
            // Opcional (CLAUDE.md): solo va en tablas con baja lógica.
            if (row == null) {
                continue;
            }
            boolean ok = "datetime(6)".equalsIgnoreCase((String) row.get("COLUMN_TYPE"))
                    && "YES".equalsIgnoreCase((String) row.get("IS_NULLABLE"));
            if (!ok) {
                violations.add("R05:" + table);
            }
        }
        return violations;
    }

    private List<String> checkR06() {
        List<String> violations = new ArrayList<>();
        for (String table : baseTables()) {
            for (Map<String, Object> row : jdbc.queryForList(
                    "SELECT COLUMN_NAME, DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS "
                            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?", table)) {
                String column = (String) row.get("COLUMN_NAME");
                String dataType = ((String) row.get("DATA_TYPE")).toLowerCase(Locale.ROOT);
                boolean isDateTime = "datetime".equals(dataType) || "timestamp".equals(dataType);
                boolean isDate = "date".equals(dataType);
                if ((isDateTime && !column.endsWith("_datetime")) || (isDate && !column.endsWith("_date"))) {
                    violations.add("R06:" + table + "." + column);
                }
            }
        }
        return violations;
    }

    private List<String> checkR07() {
        List<String> violations = new ArrayList<>();
        Set<String> base = new HashSet<>(baseTables());
        Set<String> audits = new HashSet<>(auditTables());
        for (String table : base) {
            if (!audits.contains(table + AUDIT_SUFFIX)) {
                violations.add("R07:" + table);
            }
        }
        for (String audit : audits) {
            String expectedBase = audit.substring(0, audit.length() - AUDIT_SUFFIX.length());
            if (!base.contains(expectedBase)) {
                violations.add("R07:" + audit);
            }
        }
        return violations;
    }

    private List<String> checkR08() {
        List<String> violations = new ArrayList<>();
        Set<String> audits = new HashSet<>(auditTables());
        for (String table : baseTables()) {
            String audit = table + AUDIT_SUFFIX;
            if (!audits.contains(audit)) {
                continue;
            }
            Map<String, String> baseCols = columnTypesByName(table);
            Map<String, String> auditCols = columnTypesByName(audit);
            for (Map.Entry<String, String> entry : baseCols.entrySet()) {
                String auditType = auditCols.get(entry.getKey());
                if (auditType == null || !auditType.equalsIgnoreCase(entry.getValue())) {
                    violations.add("R08:" + audit + "." + entry.getKey());
                }
            }
            if (!auditVersionColumnIsValid(audit)) {
                violations.add("R08:" + audit + ".version");
            }
        }
        return violations;
    }

    private List<String> checkR09() {
        List<String> violations = new ArrayList<>();
        for (String table : baseTables()) {
            List<String> columns = new ArrayList<>(columnTypesByName(table).keySet());
            violations.addAll(checkTrigger(table, "trg_" + table + "_ai", "INSERT", true, columns));
            boolean shouldHaveUpdateTrigger = !INSERT_ONLY_TABLES.contains(table);
            violations.addAll(checkTrigger(table, "trg_" + table + "_au", "UPDATE", shouldHaveUpdateTrigger, columns));
        }
        return violations;
    }

    private List<String> checkR10() {
        List<String> violations = new ArrayList<>();
        for (String table : allTables()) {
            violations.addAll(checkForeignKeys(table));
            violations.addAll(checkUniqueAndIndexNames(table));
            violations.addAll(checkCheckConstraintNames(table));
        }
        return violations;
    }

    private List<String> checkTrigger(String table, String triggerName, String event, boolean shouldExist,
                                       List<String> columns) {
        Map<String, Object> trigger = triggerRow(table, triggerName, event);
        if (!shouldExist) {
            return trigger == null ? List.of() : List.of("R09:" + table + "." + triggerName);
        }
        if (trigger == null) {
            return List.of("R09:" + table + "." + triggerName);
        }
        String actionStatement = ((String) trigger.get("ACTION_STATEMENT")).toLowerCase(Locale.ROOT);
        if (!mentions(actionStatement, "insert\\s+into\\s+`?" + Pattern.quote(table + AUDIT_SUFFIX) + "`?")) {
            return List.of("R09:" + table + "." + triggerName);
        }
        for (String column : columns) {
            // Con borde de palabra: new.idempotency_key no cuenta como new.id.
            if (!mentions(actionStatement, "new\\.`?" + Pattern.quote(column.toLowerCase(Locale.ROOT)) + "`?")) {
                return List.of("R09:" + table + "." + triggerName);
            }
        }
        return List.of();
    }

    private static boolean mentions(String actionStatement, String regex) {
        return Pattern.compile("\\b" + regex + "(?![a-z0-9_])").matcher(actionStatement).find();
    }

    private List<String> checkForeignKeys(String table) {
        List<String> violations = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT k.CONSTRAINT_NAME AS name, k.COLUMN_NAME AS col, "
                        + "r.UPDATE_RULE AS upd, r.DELETE_RULE AS del "
                        + "FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE k "
                        + "JOIN INFORMATION_SCHEMA.REFERENTIAL_CONSTRAINTS r "
                        + "ON r.CONSTRAINT_SCHEMA = k.TABLE_SCHEMA AND r.CONSTRAINT_NAME = k.CONSTRAINT_NAME "
                        + "AND r.TABLE_NAME = k.TABLE_NAME "
                        + "WHERE k.TABLE_SCHEMA = DATABASE() AND k.TABLE_NAME = ? "
                        + "AND k.REFERENCED_TABLE_NAME IS NOT NULL", table)) {
            String name = (String) row.get("name");
            String column = (String) row.get("col");
            String update = (String) row.get("upd");
            String delete = (String) row.get("del");
            boolean ok = name.startsWith("fk_" + table + "_")
                    && "RESTRICT".equalsIgnoreCase(update)
                    && "RESTRICT".equalsIgnoreCase(delete)
                    && column.endsWith("_id");
            if (!ok) {
                violations.add("R10:" + table + "." + name);
            }
        }
        return violations;
    }

    private List<String> checkUniqueAndIndexNames(String table) {
        List<String> violations = new ArrayList<>();
        Set<String> fkNames = foreignKeyNames(table);
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT INDEX_NAME AS name, MIN(NON_UNIQUE) AS nonUnique FROM INFORMATION_SCHEMA.STATISTICS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND INDEX_NAME <> 'PRIMARY' "
                        + "GROUP BY INDEX_NAME", table)) {
            String name = (String) row.get("name");
            boolean isUnique = ((Number) row.get("nonUnique")).intValue() == 0;
            boolean ok = isUnique ? name.startsWith("uq_" + table + "_")
                    : name.startsWith("idx_" + table + "_") || fkNames.contains(name);
            if (!ok) {
                violations.add("R10:" + table + "." + name);
            }
        }
        return violations;
    }

    private List<String> checkCheckConstraintNames(String table) {
        List<String> violations = new ArrayList<>();
        for (String name : jdbc.queryForList(
                "SELECT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.TABLE_CONSTRAINTS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND CONSTRAINT_TYPE = 'CHECK'",
                String.class, table)) {
            if (!name.startsWith("chk_" + table + "_")) {
                violations.add("R10:" + table + "." + name);
            }
        }
        return violations;
    }

    private List<String> allTables() {
        return jdbc.queryForList(
                "SELECT TABLE_NAME FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_TYPE = 'BASE TABLE' AND TABLE_NAME <> ?", String.class, FLYWAY_TABLE);
    }

    private List<String> baseTables() {
        return allTables().stream().filter(t -> !t.endsWith(AUDIT_SUFFIX)).collect(Collectors.toList());
    }

    private List<String> auditTables() {
        return allTables().stream().filter(t -> t.endsWith(AUDIT_SUFFIX)).collect(Collectors.toList());
    }

    private List<String> businessTables() {
        return baseTables().stream().filter(t -> !TECHNICAL_TABLES.contains(t)).collect(Collectors.toList());
    }

    private List<String> primaryKeyColumns(String table) {
        return jdbc.queryForList(
                "SELECT COLUMN_NAME FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = ? AND CONSTRAINT_NAME = 'PRIMARY' ORDER BY ORDINAL_POSITION",
                String.class, table);
    }

    private Set<String> foreignKeyNames(String table) {
        return new HashSet<>(jdbc.queryForList(
                "SELECT DISTINCT CONSTRAINT_NAME FROM INFORMATION_SCHEMA.KEY_COLUMN_USAGE "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND REFERENCED_TABLE_NAME IS NOT NULL",
                String.class, table));
    }

    private Map<String, String> columnTypesByName(String table) {
        Map<String, String> result = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(
                "SELECT COLUMN_NAME, COLUMN_TYPE FROM INFORMATION_SCHEMA.COLUMNS "
                        + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?", table)) {
            result.put((String) row.get("COLUMN_NAME"), (String) row.get("COLUMN_TYPE"));
        }
        return result;
    }

    private String columnType(String table, String column) {
        Map<String, Object> row = columnRow(table, column);
        return row == null ? null : (String) row.get("COLUMN_TYPE");
    }

    private Map<String, Object> columnRow(String table, String column) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT COLUMN_TYPE, IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = ? AND COLUMN_NAME = ?", table, column);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean auditVersionColumnIsValid(String auditTable) {
        Map<String, Object> row = columnRow(auditTable, "version");
        if (row == null || !"bigint".equalsIgnoreCase((String) row.get("COLUMN_TYPE"))) {
            return false;
        }
        List<String> extra = jdbc.queryForList(
                "SELECT EXTRA FROM INFORMATION_SCHEMA.COLUMNS WHERE TABLE_SCHEMA = DATABASE() "
                        + "AND TABLE_NAME = ? AND COLUMN_NAME = 'version'", String.class, auditTable);
        boolean autoIncrement = !extra.isEmpty() && extra.get(0) != null
                && extra.get(0).toLowerCase(Locale.ROOT).contains("auto_increment");
        List<String> pk = primaryKeyColumns(auditTable);
        boolean onlyPrimaryKey = pk.size() == 1 && "version".equals(pk.get(0));
        return autoIncrement && onlyPrimaryKey;
    }

    private Map<String, Object> triggerRow(String table, String triggerName, String event) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT ACTION_STATEMENT FROM INFORMATION_SCHEMA.TRIGGERS WHERE TRIGGER_SCHEMA = DATABASE() "
                        + "AND EVENT_OBJECT_TABLE = ? AND TRIGGER_NAME = ? AND EVENT_MANIPULATION = ? "
                        + "AND ACTION_TIMING = 'AFTER'", table, triggerName, event);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static void assertNoUnexpectedViolations(List<String> violations) {
        List<String> unexpected = violations.stream()
                .filter(key -> !SchemaExceptions.EXCEPTIONS.containsKey(key))
                .collect(Collectors.toList());
        assertThat(unexpected).isEmpty();
    }
}
