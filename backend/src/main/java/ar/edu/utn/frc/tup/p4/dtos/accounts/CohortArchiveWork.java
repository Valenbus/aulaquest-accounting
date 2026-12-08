package ar.edu.utn.frc.tup.p4.dtos.accounts;

import java.time.Instant;

/**
 * Durable pending work to archive one cohort.
 * @param organizationId organization of the cohort, saved when the job was opened
 * @param courseCohortId cohort to archive
 * @param archivedAt when Courses archived it
 */
public record CohortArchiveWork(String organizationId, String courseCohortId, Instant archivedAt) {
}
