import { pendingCohortIds } from './course-enrollment-status';
import { BackendCourseEnrollment } from './course-enrollments-api.service';

const ASO = 'Arquitectura de Sistemas Operativos';

const enrollment = (cohortId: string, enrollmentStatus: string): BackendCourseEnrollment => ({
  enrollmentId: `e-${cohortId}-${enrollmentStatus}`,
  cohortId,
  courseBaseName: ASO,
  courseBaseDescription: null,
  cohortStatus: 'ACTIVE',
  startDate: '2026-10-26',
  endDate: '2027-02-26',
  enrollmentStatus,
  enrolledDatetime: '2026-10-20T12:00:00Z',
});

describe('pendingCohortIds', () => {
  it('takes as pending the cohorts whose enrollment is not validated', () => {
    const pending = pendingCohortIds([
      enrollment('c-1', 'VALIDATED'),
      enrollment('c-2', 'PENDING'),
      enrollment('c-3', 'validated'),
    ]);

    expect([...pending]).toEqual(['c-2']);
  });

  it('lets a validated enrollment win over a pending one of the same cohort', () => {
    const pending = pendingCohortIds([
      enrollment('c-1', 'PENDING'),
      enrollment('c-1', 'VALIDATED'),
    ]);

    expect(pending.size).toBe(0);
  });

  it('takes no cohort as pending when Course sends no enrollments', () => {
    expect(pendingCohortIds([]).size).toBe(0);
  });
});
