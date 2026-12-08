import { I18nPort } from '../../../../core/i18n';
import type { RegionalFormatService } from '../../../../core/format';
import type { SwitchableCourse } from '../../../../shared/ui/course-switcher/course-switcher.component';
import { CourseRef } from '../../data-access/accounting.models';

/**
 * The courses of the switcher, named after their cohort (or their subject, for a cohort without
 * a name of its own). Two cohorts can still read alike (two unnamed cohorts of one subject), so
 * those get their dates too ("Gestión de Desarrollo de Software · 13/10/2026 – 11/12/2026"), written
 * with the date format of SYS-03; a name used once, or a course without dates, stays as it is.
 * @param i18n translation port, read in the active language and locale
 * @param format regional formatter for calendar days
 * @param courses the student's courses, in Course order
 * @returns one entry per course, in the same order
 */
export function courseSwitcherNames(
  i18n: I18nPort,
  format: Pick<RegionalFormatService, 'date'>,
  courses: readonly Pick<CourseRef, 'courseId' | 'courseName' | 'startDate' | 'endDate'>[],
): SwitchableCourse[] {
  const uses = new Map<string, number>();
  for (const { courseName } of courses) {
    uses.set(courseName, (uses.get(courseName) ?? 0) + 1);
  }
  return courses.map(({ courseId, courseName, startDate, endDate }) => {
    if ((uses.get(courseName) ?? 0) < 2 || !startDate || !endDate) {
      return { id: courseId, name: courseName };
    }
    return {
      id: courseId,
      name: i18n.t('accounting.page.courseWithDates', {
        name: courseName,
        from: format.date(startDate, 'UTC'),
        to: format.date(endDate, 'UTC'),
      }),
    };
  });
}
