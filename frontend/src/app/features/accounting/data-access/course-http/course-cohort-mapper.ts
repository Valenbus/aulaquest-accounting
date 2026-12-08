import { cohortDisplayName } from '../../../courses/data-access/cohort-settings.models';
import { CourseRef } from '../accounting.models';
import { BackendMyCohort } from './course-cohorts-api.service';

/**
 * Whether the economy offers a cohort: only an ACTIVE one. The course list of a student also
 * shows the ARCHIVED ones (`courses/pages/course-list-page`), but Accounting closes the account
 * when a course is archived and `accounts/me` answers 409 `ACCOUNTING_ACCOUNT_INACTIVE`, so the
 * economy of an archived course would only show that error.
 * @param cohort the cohort as Course sends it
 */
export function isOfferedCohort(cohort: BackendMyCohort): boolean {
  return cohort.status === 'ACTIVE';
}

/**
 * One course of the student: `courseId` is the cohort id and the name the one the course list
 * shows, read with the same `cohortDisplayName`. It carries no balance, lives or XP: those are read from Accounting and Roadmap and
 * never assumed. The backpack emblem is derived from the course name, since no service defines
 * it; its color is the accent the user picked, so the course does not set it.
 * @param cohort the cohort as Course sends it
 */
export function cohortToCourseRef(cohort: BackendMyCohort): CourseRef {
  const courseName = cohortDisplayName(cohort);
  return {
    courseId: cohort.id,
    courseName,
    backpack: {
      emblemText: courseName.slice(0, 2).toUpperCase(),
    },
    startDate: cohort.startDate,
    endDate: cohort.endDate,
  };
}

/**
 * The courses the economy offers, in Course order.
 * @param cohorts cohorts as Course sends them
 */
export function offeredCourses(cohorts: readonly BackendMyCohort[]): CourseRef[] {
  return cohorts.filter(isOfferedCohort).map(cohortToCourseRef);
}
