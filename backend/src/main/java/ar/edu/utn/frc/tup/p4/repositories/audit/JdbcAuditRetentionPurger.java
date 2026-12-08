package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables.Link;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Deletes the audit rows of an expired cohort with plain JDBC. Each call is a
 * single statement outside any transaction, so each batch commits on its own
 * and a long purge never holds locks for long. Only tables of
 * AuditRetentionTables.COVERED are accepted: the table name comes from that
 * fixed list, never from a caller. The audit tables have no DELETE triggers.
 */
@Repository
@ConditionalOnProperty(name = "app.audit.retention.enabled", havingValue = "true")
public class JdbcAuditRetentionPurger implements AuditRetentionPurger {

    /** Accounts of one cohort of one organization, as a subquery. */
    private static final String COHORT_ACCOUNTS =
            "SELECT id FROM student_accounts WHERE organization_id = ? AND course_cohort_id = ?";

    /** The only tables this class touches, by name. */
    private static final Map<String, AuditRetentionTables.Table> COVERED_BY_NAME = AuditRetentionTables.COVERED.stream()
            .collect(Collectors.toUnmodifiableMap(AuditRetentionTables.Table::name, Function.identity()));

    /** Smallest batch: one row. */
    private static final int MIN_BATCH_SIZE = 1;

    /** Plain JDBC access. */
    private final JdbcTemplate jdbc;

    /**
     * Builds the purger.
     * @param jdbcTemplate JDBC access
     */
    public JdbcAuditRetentionPurger(JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbcTemplate;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public int purgeBatch(AuditRetentionTables.Table table, String organizationId, String courseCohortId,
                          int batchSize) {
        if (batchSize < MIN_BATCH_SIZE) {
            throw new IllegalArgumentException("Batch size must be at least 1");
        }
        return jdbc.update("DELETE FROM `" + covered(table).name() + "` WHERE " + condition(table) + " LIMIT ?",
                organizationId, courseCohortId, batchSize);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public long count(AuditRetentionTables.Table table, String organizationId, String courseCohortId) {
        Long rows = jdbc.queryForObject("SELECT COUNT(*) FROM `" + covered(table).name() + "` WHERE "
                + condition(table), Long.class, organizationId, courseCohortId);
        return rows == null ? 0L : rows;
    }

    private static AuditRetentionTables.Table covered(AuditRetentionTables.Table table) {
        if (table == null || !table.equals(COVERED_BY_NAME.get(table.name()))) {
            throw new IllegalArgumentException("Not an audit table covered by the retention");
        }
        return table;
    }

    // Two bound parameters, the organization and the cohort, whatever the
    // link: a cohort id of another organization never matches.
    private static String condition(AuditRetentionTables.Table table) {
        String column = table.link().column();
        return table.link() == Link.COHORT ? "organization_id = ? AND " + column + " = ?"
                : column + " IN (" + COHORT_ACCOUNTS + ")";
    }
}
