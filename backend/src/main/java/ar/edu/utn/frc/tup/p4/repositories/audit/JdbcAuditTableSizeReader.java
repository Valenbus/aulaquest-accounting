package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTableSize;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Measures the audit tables with plain JDBC. The list of tables comes from
 * information_schema, so a mirror table added by a migration is measured
 * without touching this class. Rows are an exact COUNT(*), a full scan whose
 * cost grows with the table (threshold in docs/observability/audit.md); bytes
 * are DATA_LENGTH + INDEX_LENGTH, which MySQL 8 refreshes at most once every
 * information_schema_stats_expiry (24 h by default): enough to see growth.
 */
@Repository
@ConditionalOnProperty(name = "app.audit.size-metrics.enabled", havingValue = "true")
public class JdbcAuditTableSizeReader implements AuditTableSizeReader {

    /** The mirror tables and audit_entries of the current schema. */
    private static final String AUDIT_TABLES = "SELECT TABLE_NAME FROM information_schema.TABLES "
            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE' "
            + "AND (TABLE_NAME LIKE '%\\_audit' OR TABLE_NAME = 'audit_entries') ORDER BY TABLE_NAME";

    /** Data plus indexes of one table of the current schema. */
    private static final String BYTES = "SELECT DATA_LENGTH + INDEX_LENGTH FROM information_schema.TABLES "
            + "WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?";

    /** A table name that can go into the COUNT(*) as an identifier. */
    private static final Pattern TABLE_NAME = Pattern.compile("[a-z0-9_]{1,64}");

    /** Plain JDBC access. */
    private final JdbcTemplate jdbc;

    /**
     * Builds the reader.
     * @param jdbcTemplate JDBC access
     */
    public JdbcAuditTableSizeReader(JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbcTemplate;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<String> tables() {
        return jdbc.queryForList(AUDIT_TABLES, String.class).stream()
                .filter(name -> TABLE_NAME.matcher(name).matches())
                .toList();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public AuditTableSize measure(String table) {
        if (!TABLE_NAME.matcher(table).matches()) {
            throw new IllegalArgumentException("Not an audit table name");
        }
        Long rows = jdbc.queryForObject("SELECT COUNT(*) FROM `" + table + "`", Long.class);
        Long bytes = jdbc.queryForObject(BYTES, Long.class, table);
        return new AuditTableSize(table, rows == null ? 0L : rows, bytes == null ? 0L : bytes);
    }
}
