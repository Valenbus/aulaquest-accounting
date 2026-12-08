package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.ArchivedCohort;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Reads the completed cohort archives with no active account (archived and
 * without participants, decision of 2026-10-23) with plain JDBC. Archiving
 * deactivates every account, so the NOT EXISTS guards against one active again
 * afterwards. The session runs in UTC (MysqlConnectionConfig), so
 * completed_datetime is UTC. A completed archive always has
 * completed_datetime (ck_cohort_archive_fields).
 */
@Repository
@ConditionalOnProperty(name = "app.audit.retention.enabled", havingValue = "true")
public class JdbcArchivedCohortReader implements ArchivedCohortReader {

    /**
     * One row per organization and cohort (the unique key of
     * cohort_archive_jobs; cohort ids are global UUIDs), the oldest archive
     * first. The NOT EXISTS uses idx_student_accounts_course.
     */
    private static final String COMPLETED_ARCHIVES = "SELECT job.organization_id, job.course_cohort_id, job.completed_datetime "
            + "FROM cohort_archive_jobs job WHERE job.status = 'COMPLETED' AND NOT EXISTS (SELECT 1 "
            + "FROM student_accounts account WHERE account.organization_id = job.organization_id "
            + "AND account.course_cohort_id = job.course_cohort_id AND account.is_active = TRUE) "
            + "ORDER BY job.completed_datetime, job.organization_id, job.course_cohort_id";

    /** Plain JDBC access. */
    private final JdbcTemplate jdbc;

    /**
     * Builds the reader.
     * @param jdbcTemplate JDBC access
     */
    public JdbcArchivedCohortReader(JdbcTemplate jdbcTemplate) {
        this.jdbc = jdbcTemplate;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public List<ArchivedCohort> completed() {
        return jdbc.query(COMPLETED_ARCHIVES, (row, index) -> new ArchivedCohort(row.getString("organization_id"),
                row.getString("course_cohort_id"), row.getObject("completed_datetime", LocalDateTime.class)));
    }
}
