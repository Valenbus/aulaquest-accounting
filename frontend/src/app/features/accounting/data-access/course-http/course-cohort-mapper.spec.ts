import { cohortToCourseRef, isOfferedCohort, offeredCourses } from './course-cohort-mapper';
import { BackendMyCohort } from './course-cohorts-api.service';

const ASO = 'Arquitectura de Sistemas Operativos';

const cohort = (
  id: string,
  settings?: Record<string, unknown> | null,
  status = 'ACTIVE',
): BackendMyCohort => ({
  id,
  courseBaseName: ASO,
  status,
  startDate: '2026-10-26',
  endDate: '2027-02-26',
  settings,
});

describe('isOfferedCohort', () => {
  it('offers only the active cohorts, since Accounting closes the account of an archived one', () => {
    expect(isOfferedCohort(cohort('c', null, 'ACTIVE'))).toBe(true);
    for (const status of ['ARCHIVED', 'DRAFT', 'PUBLISHED', 'FINISHED', '']) {
      expect(isOfferedCohort(cohort('c', null, status))).toBe(false);
    }
  });
});

describe('cohortToCourseRef', () => {
  it('names the course and its emblem after the cohort and keeps its dates', () => {
    expect(cohortToCourseRef(cohort('865d70ba', { displayName: 'Programacion 5' }))).toEqual({
      courseId: '865d70ba',
      courseName: 'Programacion 5',
      backpack: { emblemText: 'PR' },
      startDate: '2026-10-26',
      endDate: '2027-02-26',
    });
  });

  it('keeps the subject name and its emblem for a cohort without a name of its own', () => {
    const course = cohortToCourseRef(cohort('c'));

    expect(course.courseName).toBe(ASO);
    expect(course.backpack).toEqual({ emblemText: 'AR' });
  });
});

describe('offeredCourses', () => {
  it('lists the active cohorts in Course order and leaves the others out', () => {
    const courses = offeredCourses([
      cohort('865d70ba', { displayName: 'Programacion 5' }),
      cohort('old', { displayName: 'Vieja' }, 'ARCHIVED'),
      cohort('42348ac6', { displayName: 'Arquitectura de sistemas operativos' }),
    ]);

    expect(courses.map(c => [c.courseId, c.courseName])).toEqual([
      ['865d70ba', 'Programacion 5'],
      ['42348ac6', 'Arquitectura de sistemas operativos'],
    ]);
  });

  it('names two cohorts of one subject with the same dates after their own names', () => {
    const courses = offeredCourses([
      cohort('b453bf09', { displayName: 'ACC 1' }),
      cohort('67fdba2e', { displayName: 'ACC 2' }),
    ]);

    expect(courses.map(c => [c.courseId, c.courseName, c.startDate, c.endDate])).toEqual([
      ['b453bf09', 'ACC 1', '2026-10-26', '2027-02-26'],
      ['67fdba2e', 'ACC 2', '2026-10-26', '2027-02-26'],
    ]);
  });
});
