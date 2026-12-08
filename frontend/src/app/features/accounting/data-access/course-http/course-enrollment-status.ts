import { BackendCourseEnrollment } from './course-enrollments-api.service';

/** Enrollment status that makes the student a member of the cohort (tpi-course `EnrollmentStatus`). */
const VALIDATED_ENROLLMENT = 'VALIDATED';

/**
 * Cohorts whose enrollment is not validated yet. Course lists a cohort to its student from the
 * moment they ask to join (`PENDING`), but the services that check the membership (Accounting,
 * Roadmap, Market, the attendance of Course) answer 403 until a professor validates it.
 *
 * A cohort with no enrollment in the list is not pending: only a status Course did send keeps a
 * cohort out, so a missing or failed enrollments read never hides a validated course.
 * @param enrollments enrollments of the student as Course sends them
 */
export function pendingCohortIds(enrollments: readonly BackendCourseEnrollment[]): Set<string> {
  const validated = new Set<string>();
  const pending = new Set<string>();
  for (const enrollment of enrollments) {
    const isValidated = (enrollment.enrollmentStatus ?? '').toUpperCase() === VALIDATED_ENROLLMENT;
    (isValidated ? validated : pending).add(enrollment.cohortId);
  }
  // A validated enrollment wins over an older pending one of the same cohort.
  for (const cohortId of validated) pending.delete(cohortId);
  return pending;
}
