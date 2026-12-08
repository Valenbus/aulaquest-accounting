import { HttpErrorResponse } from '@angular/common/http';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { Observable, Subject, of, throwError } from 'rxjs';
import { vi } from 'vitest';

import { AuthService } from '../../../core/auth/auth.service';
import { LoggerService } from '../../../core/logger/logger.service';
import { User } from '../../auth/data-access/auth.models';
import { AccountingApiService } from './accounting-http/accounting-api.service';
import { BackendAccountState } from './accounting-http/backend-accounting.dto';
import { AccountingService } from './accounting.service';
import { BackendMyCohort, CourseCohortsApiService } from './course-http/course-cohorts-api.service';
import {
  BackendCourseEnrollment,
  CourseEnrollmentsApiService,
} from './course-http/course-enrollments-api.service';

const STUDENT: User = { id: 's-1', email: 'a@b.c', firstName: 'A', lastName: 'B', role: 'student' };

const unavailable = (): Observable<never> =>
  throwError(() => new HttpErrorResponse({ status: 503 }));

const cohort = (
  id: string,
  courseBaseName: string,
  settings: Record<string, unknown> = {},
  status = 'ACTIVE',
): BackendMyCohort => ({
  id,
  courseBaseName,
  status,
  startDate: '2026-03-01',
  endDate: '2026-07-31',
  settings,
});

const enrollment = (cohortId: string, enrollmentStatus: string): BackendCourseEnrollment => ({
  enrollmentId: `e-${cohortId}`,
  cohortId,
  courseBaseName: 'MSI',
  courseBaseDescription: null,
  cohortStatus: 'ACTIVE',
  startDate: '2026-03-01',
  endDate: '2026-07-31',
  enrollmentStatus,
  enrolledDatetime: '2026-02-20T12:00:00Z',
});

/** Only `c-1` has an account; any other course answers 404. */
const account = (courseId: string): Observable<BackendAccountState> =>
  courseId === 'c-1'
    ? of({
        availableBalance: 70,
        totalBalance: 70,
        reservedBalance: 0,
        currentLives: 2,
        maxLives: 3,
        reservedLives: 0,
        totalLivesLost: 1,
        isActive: true,
      })
    : throwError(() => new HttpErrorResponse({ status: 404 }));

describe('AccountingService', () => {
  const currentUser = signal<User | null>(null);
  const getMyAccount = vi.fn(account);
  const logger = { warn: vi.fn() };
  const getMyEnrollments = vi.fn<() => Observable<BackendCourseEnrollment[]>>();

  const load = async (
    getMyCohorts: () => Observable<BackendMyCohort[]>,
  ): Promise<AccountingService> => {
    TestBed.configureTestingModule({
      providers: [
        { provide: AccountingApiService, useValue: { getMyAccount } },
        { provide: AuthService, useValue: { currentUser } },
        { provide: LoggerService, useValue: logger },
        { provide: CourseCohortsApiService, useValue: { getMyCohorts } },
        { provide: CourseEnrollmentsApiService, useValue: { getMyEnrollments } },
      ],
    });
    const service = TestBed.inject(AccountingService);
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));
    return service;
  };

  beforeEach(() => {
    currentUser.set(STUDENT);
    getMyAccount.mockClear();
    logger.warn.mockClear();
    getMyEnrollments.mockReset();
    getMyEnrollments.mockReturnValue(of([enrollment('c-1', 'VALIDATED')]));
  });

  it('stays idle while nobody is signed in', async () => {
    currentUser.set(null);
    const getMyCohorts = vi.fn(() => of([cohort('c-1', 'MSI')]));
    const service = await load(getMyCohorts);

    expect(getMyCohorts).not.toHaveBeenCalled();
    expect(service.userAccounting.value()).toBeUndefined();
    expect(service.userAccounting.error()).toBeUndefined();
  });

  it('stays idle when the signed in user is not a student', async () => {
    currentUser.set({
      id: 'p-1',
      email: 'p@b.c',
      firstName: 'Prof',
      lastName: 'Docente',
      role: 'teacher',
    });
    const getMyCohorts = vi.fn(() => of([cohort('c-1', 'MSI')]));
    const service = await load(getMyCohorts);

    expect(getMyCohorts).not.toHaveBeenCalled();
    expect(service.userAccounting.value()).toBeUndefined();
  });

  it('reads the balances again on refresh, so a screen mounted after playing shows the new lives', async () => {
    const getMyCohorts = vi.fn(() => of([cohort('c-1', 'MSI')]));
    const service = await load(getMyCohorts);
    expect(getMyCohorts).toHaveBeenCalledTimes(1);

    service.refresh();
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));

    expect(getMyCohorts).toHaveBeenCalledTimes(2);
  });

  it('does not ask again on refresh while nothing is loaded', async () => {
    currentUser.set(null);
    const getMyCohorts = vi.fn(() => of([cohort('c-1', 'MSI')]));
    const service = await load(getMyCohorts);

    service.refresh();
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));

    expect(getMyCohorts).not.toHaveBeenCalled();
  });

  it('reads the balances again on refresh after a failed read, so one failure does not last the session', async () => {
    const getMyCohorts = vi
      .fn<() => Observable<BackendMyCohort[]>>()
      .mockReturnValueOnce(unavailable())
      .mockReturnValue(of([cohort('c-1', 'MSI')]));
    const service = await load(getMyCohorts);
    expect(service.userAccounting.error()).toBeDefined();

    service.refresh();
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));

    expect(getMyCohorts).toHaveBeenCalledTimes(2);
    expect(service.userAccounting.hasValue()).toBe(true);
    expect(service.userAccounting.error()).toBeUndefined();
  });

  it('does not start a second request on refresh while a retry is on its way', async () => {
    const retry = new Subject<BackendMyCohort[]>();
    const getMyCohorts = vi
      .fn<() => Observable<BackendMyCohort[]>>()
      .mockReturnValueOnce(unavailable())
      .mockReturnValue(retry);
    const service = await load(getMyCohorts);
    service.refresh();
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));
    expect(getMyCohorts).toHaveBeenCalledTimes(2);

    service.refresh();
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));

    expect(getMyCohorts).toHaveBeenCalledTimes(2);
    expect(service.userAccounting.isLoading()).toBe(true);
  });

  it('reads the balance of every active cohort', async () => {
    const service = await load(() => of([cohort('c-1', 'MSI')]));

    expect(service.userAccounting.value()).toEqual({
      userId: 's-1',
      courses: [
        { courseId: 'c-1', courseName: 'MSI', coins: 70, lives: 2, maxLives: 3, reservedLives: 0 },
      ],
      failedCourseIds: [],
      pendingCourseIds: [],
    });
  });

  it('knows the pending courses while the accounts are still on their way', async () => {
    getMyEnrollments.mockReturnValue(
      of([enrollment('c-1', 'VALIDATED'), enrollment('c-2', 'PENDING')]),
    );
    getMyAccount.mockReturnValueOnce(new Subject<BackendAccountState>());
    const service = await load(() => of([cohort('c-1', 'MSI'), cohort('c-2', 'Java')]));

    expect(service.userAccounting.isLoading()).toBe(true);
    expect([...(service.pendingCourseIds() ?? [])]).toEqual(['c-2']);
  });

  it('does not lend the pending courses of one user to the next one', async () => {
    getMyEnrollments.mockReturnValue(of([enrollment('c-1', 'PENDING')]));
    const service = await load(() => of([cohort('c-1', 'MSI')]));
    expect([...(service.pendingCourseIds() ?? [])]).toEqual(['c-1']);

    getMyEnrollments.mockReturnValue(new Subject<BackendCourseEnrollment[]>());
    currentUser.set({ ...STUDENT, id: 's-2' });
    TestBed.tick();

    expect(service.pendingCourseIds()).toBeUndefined();
  });

  it('never asks Accounting for a course whose enrollment is still pending', async () => {
    getMyEnrollments.mockReturnValue(
      of([enrollment('c-1', 'VALIDATED'), enrollment('c-2', 'PENDING')]),
    );
    const service = await load(() => of([cohort('c-1', 'MSI'), cohort('c-2', 'Java')]));

    expect(getMyAccount).toHaveBeenCalledTimes(1);
    expect(getMyAccount).toHaveBeenCalledWith('c-1');
    expect(service.userAccounting.value()?.courses.map(c => c.courseId)).toEqual(['c-1']);
    expect(service.userAccounting.value()?.failedCourseIds).toEqual([]);
    expect(service.userAccounting.value()?.pendingCourseIds).toEqual(['c-2']);
    expect(logger.warn).not.toHaveBeenCalled();
  });

  it('reads no account when every course is pending, and still lists them as pending', async () => {
    getMyEnrollments.mockReturnValue(of([enrollment('c-1', 'PENDING')]));
    const service = await load(() => of([cohort('c-1', 'MSI')]));

    expect(getMyAccount).not.toHaveBeenCalled();
    expect(service.userAccounting.value()).toEqual({
      userId: 's-1',
      courses: [],
      failedCourseIds: [],
      pendingCourseIds: ['c-1'],
    });
  });

  it('does not list as pending a cohort the economy does not offer', async () => {
    getMyEnrollments.mockReturnValue(
      of([enrollment('c-1', 'VALIDATED'), enrollment('c-2', 'PENDING')]),
    );
    const service = await load(() =>
      of([cohort('c-1', 'MSI'), cohort('c-2', 'Java', {}, 'ARCHIVED')]),
    );

    expect(service.userAccounting.value()?.pendingCourseIds).toEqual([]);
  });

  it('keeps reading every course when the enrollments cannot be read', async () => {
    getMyEnrollments.mockReturnValue(unavailable());
    const service = await load(() => of([cohort('c-1', 'MSI')]));

    expect(getMyAccount).toHaveBeenCalledWith('c-1');
    expect(service.userAccounting.value()?.courses.map(c => c.courseId)).toEqual(['c-1']);
    expect(service.userAccounting.value()?.pendingCourseIds).toEqual([]);
    expect(logger.warn).toHaveBeenCalledWith(
      'Enrollments unavailable, no course taken as pending',
      { status: 503 },
    );
  });

  it('takes one course fresh account in place, so lives released by an attempt show without a reload', async () => {
    const service = await load(() => of([cohort('c-1', 'MSI')]));
    getMyAccount.mockClear();

    service.applyAccount('c-1', {
      availableBalance: 40,
      totalBalance: 40,
      reservedBalance: 0,
      currentLives: 3,
      maxLives: 3,
      reservedLives: 0,
      totalLivesLost: 1,
      isActive: true,
    });
    service.applyAccount('unknown', {
      availableBalance: 1,
      totalBalance: 1,
      reservedBalance: 0,
      currentLives: 1,
      maxLives: 3,
      reservedLives: 1,
      totalLivesLost: 0,
      isActive: true,
    });

    expect(service.userAccounting.value()?.courses).toEqual([
      { courseId: 'c-1', courseName: 'MSI', coins: 40, lives: 3, maxLives: 3, reservedLives: 0 },
    ]);
    expect(getMyAccount).not.toHaveBeenCalled();
  });

  it('names each balance after its cohort', async () => {
    const service = await load(() =>
      of([cohort('c-1', 'Arquitectura de Sistemas Operativos', { displayName: 'Programacion 5' })]),
    );

    expect(service.userAccounting.value()?.courses.map(c => c.courseName)).toEqual([
      'Programacion 5',
    ]);
  });

  it('never asks Accounting for an archived cohort, whose account it closed', async () => {
    const service = await load(() =>
      of([cohort('c-1', 'MSI'), cohort('c-2', 'Java', {}, 'ARCHIVED')]),
    );

    expect(getMyAccount).toHaveBeenCalledTimes(1);
    expect(getMyAccount).toHaveBeenCalledWith('c-1');
    expect(service.userAccounting.value()?.courses.map(c => c.courseId)).toEqual(['c-1']);
  });

  it('leaves out a course whose account cannot be read, never inventing its balance', async () => {
    const service = await load(() => of([cohort('c-1', 'MSI'), cohort('c-2', 'Java')]));

    expect(service.userAccounting.value()?.courses.map(c => c.courseId)).toEqual(['c-1']);
    expect(service.userAccounting.value()?.failedCourseIds).toEqual(['c-2']);
    expect(logger.warn).toHaveBeenCalledWith('Accounting account unavailable, course left out', {
      courseId: 'c-2',
      status: 404,
    });
  });

  it('has no failed course when every account could be read', async () => {
    const service = await load(() => of([cohort('c-1', 'MSI')]));

    expect(service.userAccounting.value()?.failedCourseIds).toEqual([]);
  });

  it('reads again when the signed in user changes', async () => {
    const getMyCohorts = vi.fn(() => of([cohort('c-1', 'MSI')]));
    const service = await load(getMyCohorts);
    expect(service.userAccounting.value()?.userId).toBe('s-1');

    currentUser.set({ ...STUDENT, id: 's-2' });
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));

    expect(getMyCohorts).toHaveBeenCalledTimes(2);
    expect(service.userAccounting.value()?.userId).toBe('s-2');
  });

  it('reads again on reload', async () => {
    const getMyCohorts = vi.fn(() => of([cohort('c-1', 'MSI')]));
    const service = await load(getMyCohorts);

    service.userAccounting.reload();
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));

    expect(getMyCohorts).toHaveBeenCalledTimes(2);
    expect(service.userAccounting.hasValue()).toBe(true);
  });

  it('shows no courses when the student has no cohorts', async () => {
    const service = await load(() => of([]));

    expect(service.userAccounting.value()?.courses).toEqual([]);
    expect(getMyAccount).not.toHaveBeenCalled();
  });

  it('fails when Course is not reachable instead of using sample courses', async () => {
    const service = await load(unavailable);

    expect(service.userAccounting.error()).toBeDefined();
    expect(service.userAccounting.hasValue()).toBe(false);
  });
});
