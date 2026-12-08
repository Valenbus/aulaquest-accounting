import { HttpErrorResponse, provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { vi } from 'vitest';

import { AuthService } from '../../../core/auth/auth.service';
import { SKIP_ERROR_TOAST } from '../../../core/interceptors/auth.interceptor';
import { LoggerService } from '../../../core/logger/logger.service';
import { User } from '../../auth/data-access/auth.models';
import {
  BackendAccountState,
  BackendEquipmentRow,
  BackendInventory,
  BackendItemStatus,
} from './accounting-http/backend-accounting.dto';
import {
  CourseAccountingRef,
  CourseAccountingService,
  withEquipped,
} from './course-accounting.service';
import { BackendMyCohort } from './course-http/course-cohorts-api.service';

const STUDENT: User = { id: 's-1', email: 'a@b.c', firstName: 'A', lastName: 'B', role: 'student' };

const COHORTS_URL = '/api/course/course-cohorts/me?page=0&size=100';
const ACCOUNT_URL = '/api/accounting/courses/c-1/accounts/me';
/** The inventory asks only for what the student still has. */
const OWNED = '?status=AVAILABLE&status=EQUIPPED&status=RESERVED';
const ITEMS_URL = `/api/accounting/courses/c-1/accounts/me/items${OWNED}`;
/** Roadmap resolves the level and the XP of the course against PAR-09; the front never does. */
const XP_URL = '/api/roadmap/courses/c-1/students/me/level';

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

const ACCOUNT: BackendAccountState = {
  availableBalance: 70,
  totalBalance: 70,
  reservedBalance: 0,
  currentLives: 2,
  maxLives: 3,
  reservedLives: 0,
  totalLivesLost: 1,
  isActive: true,
};

const INVENTORY: BackendInventory = {
  items: [
    {
      itemInstanceId: 'i-1',
      itemName: 'Escudo',
      itemType: 'SHIELD',
      applicableChallengeScope: 'ALL',
      usableInExams: true,
      status: 'AVAILABLE',
      createdDatetime: '2026-09-26T00:00:00Z',
    },
  ],
};

/**
 * Level as the code sees it: Roadmap sends snake_case and the case interceptor, which this spec
 * does not install, hands it over in camelCase.
 */
const XP = {
  data: {
    level: 3,
    totalXp: 1250,
    currentLevelXp: 1200,
    nextLevelXp: 2200,
    xpToNextLevel: 950,
    maxLevel: false,
  },
  success: true,
};

const NOT_FOUND = {
  status: 404,
  statusText: 'Not Found',
};

describe('CourseAccountingService', () => {
  let http: HttpTestingController;
  const currentUser = signal<User | null>(null);
  const logger = { warn: vi.fn<(message: string, data?: unknown) => void>() };

  const settle = async (): Promise<void> => {
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));
    TestBed.tick();
  };

  const service = (): CourseAccountingService => TestBed.inject(CourseAccountingService);

  /** Signs the student in and answers Course with the given cohorts. */
  const enrolled = async (cohorts: BackendMyCohort[]): Promise<void> => {
    currentUser.set(STUDENT);
    service();
    await settle();
    http.expectOne(COHORTS_URL).flush({ content: cohorts });
    await settle();
  };

  const openCourse = (courseId: string): CourseAccountingRef =>
    TestBed.runInInjectionContext(() => service().courseAccounting(() => courseId));

  beforeEach(() => {
    currentUser.set(null);
    logger.warn.mockClear();
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        { provide: AuthService, useValue: { currentUser } },
        { provide: LoggerService, useValue: logger },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('asks nothing while nobody is signed in', async () => {
    service();
    await settle();

    http.expectNone(() => true);
    expect(service().courses()).toEqual([]);
  });

  it('lists the active cohorts, in Course order', async () => {
    await enrolled([cohort('c-1', 'MSI'), cohort('c-2', 'Java')]);

    expect(
      service()
        .courses()
        .map(c => [c.courseId, c.courseName]),
    ).toEqual([
      ['c-1', 'MSI'],
      ['c-2', 'Java'],
    ]);
  });

  it('names each course after its cohort, like the course list', async () => {
    const aso = 'Arquitectura de Sistemas Operativos';
    await enrolled([
      cohort('865d70ba', aso, { displayName: 'Programacion 5' }),
      cohort('42348ac6', aso, { displayName: 'Arquitectura de sistemas operativos' }),
    ]);

    expect(
      service()
        .courses()
        .map(c => [c.courseId, c.courseName, c.backpack.emblemText]),
    ).toEqual([
      ['865d70ba', 'Programacion 5', 'PR'],
      ['42348ac6', 'Arquitectura de sistemas operativos', 'AR'],
    ]);
  });

  it('offers neither an archived cohort nor one Course does not list', async () => {
    // Alumno 4 on the mesh: "Programacion IV" is missing from course-cohorts/me.
    await enrolled([cohort('c-1', 'MSI'), cohort('c-old', 'Java', {}, 'ARCHIVED')]);

    expect(
      service()
        .courses()
        .map(c => c.courseId),
    ).toEqual(['c-1']);
  });

  it('exposes the Course error instead of falling back to sample courses', async () => {
    currentUser.set(STUDENT);
    service();
    await settle();
    const request = http.expectOne(COHORTS_URL);
    expect(request.request.context.get(SKIP_ERROR_TOAST)).toBe(true);
    request.flush(null, { status: 503, statusText: 'Unavailable' });
    await settle();

    expect(service().cohorts.error()).toBeInstanceOf(HttpErrorResponse);
    expect(service().courses()).toEqual([]);
  });

  describe('courseAccounting', () => {
    it('reports the cohorts lookup as loading while it resolves the active course', async () => {
      currentUser.set(STUDENT);
      service();
      const course = openCourse('c-1');
      await settle();

      const loadingDuringCohortsLookup = course.isLoading();
      const errorDuringCohortsLookup = course.error();
      http.expectOne(COHORTS_URL).flush({ content: [cohort('c-1', 'MSI')] });
      await settle();
      const loadingDuringAccountingReads = course.isLoading();
      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      http.expectOne(XP_URL).flush(XP);
      await settle();
      expect(loadingDuringCohortsLookup).toBe(true);
      expect(errorDuringCohortsLookup).toBeUndefined();
      expect(loadingDuringAccountingReads).toBe(true);
      expect(course.isLoading()).toBe(false);
    });

    it('exposes and retries a failed cohorts lookup for the active course', async () => {
      currentUser.set(STUDENT);
      service();
      const course = openCourse('c-1');
      await settle();

      http.expectOne(COHORTS_URL).flush(null, { status: 503, statusText: 'Unavailable' });
      await settle();
      const surfacedError = course.error() instanceof HttpErrorResponse;
      const stoppedLoading = !course.isLoading();

      course.reload();
      await settle();
      // The retry goes to Course first; Accounting is not asked until it lists the course.
      http.expectNone(ACCOUNT_URL);
      const retry = http.match(COHORTS_URL);
      expect(retry.length).toBe(1);
      retry[0].flush({ content: [cohort('c-1', 'MSI')] });
      await settle();
      const account = http.match(ACCOUNT_URL);
      const items = http.match(ITEMS_URL);
      const xp = http.match(XP_URL);
      account.forEach(request => request.flush(ACCOUNT));
      items.forEach(request => request.flush(INVENTORY));
      xp.forEach(request => request.flush(XP));
      await settle();
      expect(surfacedError).toBe(true);
      expect(stoppedLoading).toBe(true);
      expect(course.value()?.courseName).toBe('MSI');
    });

    it('reports when the active course is absent from the resolved cohorts', async () => {
      await enrolled([]);
      const course = openCourse('c-1');
      await settle();

      expect(course.noCourse()).toBe(true);
      expect(course.value()).toBeUndefined();
      expect(course.error()).toBeUndefined();
      expect(course.isLoading()).toBe(false);
      http.expectNone(() => true);
    });

    it('reports an archived cohort as no course, without asking Accounting', async () => {
      await enrolled([cohort('c-1', 'MSI', {}, 'ARCHIVED')]);
      const course = openCourse('c-1');
      await settle();

      expect(course.noCourse()).toBe(true);
      expect(course.error()).toBeUndefined();
      http.expectNone(() => true);
    });

    it('keeps Course failures separate from course accounting failures', async () => {
      currentUser.set(STUDENT);
      service();
      const course = openCourse('c-1');
      await settle();
      http.expectOne(COHORTS_URL).flush(null, { status: 503, statusText: 'Unavailable' });
      await settle();

      expect(course.error()).toBeInstanceOf(HttpErrorResponse);
      expect(course.accountingError()).toBeUndefined();
    });

    it('builds the course from Accounting and Roadmap', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('c-1');
      await settle();

      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      http.expectOne(XP_URL).flush(XP);
      await settle();

      expect(course.error()).toBeUndefined();
      expect(course.isLoading()).toBe(false);
      expect(course.value()?.courseName).toBe('MSI');
      expect(course.value()?.coins).toBe(70);
      expect(course.value()?.lives).toBe(2);
      expect(course.value()?.totalXp).toBe(1250);
      expect(course.value()?.unlockedItems.map(i => i.name)).toEqual(['Escudo']);
      expect(logger.warn).not.toHaveBeenCalled();
    });

    it('leaves out an item with an unknown scope and warns which scope, nothing personal', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('c-1');
      await settle();
      const odd = { ...INVENTORY.items[0], itemInstanceId: 'i-2', itemName: 'Raro' };

      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http
        .expectOne(ITEMS_URL)
        .flush({ items: [...INVENTORY.items, { ...odd, applicableChallengeScope: 'EXAMS_ONLY' }] });
      http.expectOne(XP_URL).flush(XP);
      await settle();

      expect(course.value()?.unlockedItems.map(i => i.name)).toEqual(['Escudo']);
      expect(logger.warn).toHaveBeenCalledTimes(1);
      expect(logger.warn.mock.calls[0][1]).toEqual({ scopes: ['EXAMS_ONLY'] });
    });

    it('exposes the Accounting error and no course when the account is missing', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('c-1');
      await settle();

      http.expectOne(ACCOUNT_URL).flush({ error: 'ACCOUNT_NOT_FOUND' }, NOT_FOUND);
      http.expectOne(ITEMS_URL).flush({ error: 'ACCOUNT_NOT_FOUND' }, NOT_FOUND);
      http.expectOne(XP_URL).flush(XP);
      await settle();

      expect((course.error() as HttpErrorResponse).status).toBe(404);
      expect(course.value()).toBeUndefined();
    });

    it('keeps the course when only Roadmap fails, marking the XP unavailable', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('c-1');
      await settle();

      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      http.expectOne(XP_URL).flush(null, { status: 503, statusText: 'Unavailable' });
      await settle();

      expect(course.error()).toBeUndefined();
      expect(course.value()?.coins).toBe(70);
      expect(course.value()?.xpUnavailable).toBe(true);
    });

    it('explains a 404 of Roadmap on the page only, without a global toast', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('c-1');
      await settle();

      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      const progress = http.expectOne(XP_URL);
      expect(progress.request.context.get(SKIP_ERROR_TOAST)).toBe(true);
      progress.flush(null, NOT_FOUND);
      await settle();

      expect(course.error()).toBeUndefined();
      expect(course.value()?.xpUnavailable).toBe(true);
    });

    it('never mixes the new course with the previous course data while switching', async () => {
      await enrolled([cohort('c-1', 'MSI'), cohort('c-2', 'Java')]);
      const picked = signal('c-1');
      const course = TestBed.runInInjectionContext(() =>
        service().courseAccounting(() => picked()),
      );
      await settle();
      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      http.expectOne(XP_URL).flush(XP);
      await settle();
      expect(course.value()?.courseName).toBe('MSI');

      picked.set('c-2');
      await settle();
      // Roadmap answers first; Accounting is still loading the new course.
      http.expectOne('/api/roadmap/courses/c-2/students/me/level').flush({
        data: {
          level: 1,
          totalXp: 10,
          currentLevelXp: 0,
          nextLevelXp: 500,
          xpToNextLevel: 490,
          maxLevel: false,
        },
        success: true,
      });
      await settle();

      expect(course.value()).toBeUndefined();

      http
        .expectOne('/api/accounting/courses/c-2/accounts/me')
        .flush({ ...ACCOUNT, availableBalance: 5 });
      http.expectOne(`/api/accounting/courses/c-2/accounts/me/items${OWNED}`).flush({ items: [] });
      await settle();
      expect(course.value()?.courseName).toBe('Java');
      expect(course.value()?.coins).toBe(5);
    });

    it('asks nothing for a course the student is not enrolled in', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('other');
      await settle();

      http.expectNone(() => true);
      expect(course.value()).toBeUndefined();
    });

    it('asks again for every source on reload', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('c-1');
      await settle();
      http.expectOne(ACCOUNT_URL).flush({ error: 'ACCOUNT_NOT_FOUND' }, NOT_FOUND);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      http.expectOne(XP_URL).flush(XP);
      await settle();

      course.reload();
      await settle();

      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      http.expectOne(XP_URL).flush(XP);
      await settle();
      expect(course.value()?.coins).toBe(70);
    });

    it('rereads only the inventory after an equipment change, keeping the course', async () => {
      await enrolled([cohort('c-1', 'MSI')]);
      const course = openCourse('c-1');
      await settle();
      http.expectOne(ACCOUNT_URL).flush(ACCOUNT);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      http.expectOne(XP_URL).flush(XP);
      await settle();

      course.reloadItems();
      await settle();

      expect(course.value()).toBeDefined();
      http.expectNone(ACCOUNT_URL);
      http.expectNone(XP_URL);
      http.expectOne(ITEMS_URL).flush(INVENTORY);
      await settle();
      expect(course.value()?.coins).toBe(70);
    });
  });
});

describe('withEquipped', () => {
  interface Unit {
    itemInstanceId: string;
    status: BackendItemStatus;
    equippedRow?: BackendEquipmentRow | null;
  }
  const unit = (
    itemInstanceId: string,
    status: BackendItemStatus,
    equippedRow?: BackendEquipmentRow | null,
  ): Unit => ({ itemInstanceId, status, ...(equippedRow !== undefined ? { equippedRow } : {}) });

  it('equips the listed instances in their row and frees the equipped ones left out', () => {
    const items = [
      unit('a', 'AVAILABLE'),
      unit('b', 'EQUIPPED', 'PRACTICAL'),
      unit('c', 'EQUIPPED', 'THEORETICAL'),
      unit('r', 'RESERVED'),
    ];

    expect(
      withEquipped(items, [
        { itemInstanceId: 'a', row: 'PRACTICAL' },
        { itemInstanceId: 'c', row: 'THEORETICAL' },
        { itemInstanceId: 'r', row: 'PRACTICAL' },
      ]),
    ).toEqual([
      unit('a', 'EQUIPPED', 'PRACTICAL'),
      unit('b', 'AVAILABLE', null),
      unit('c', 'EQUIPPED', 'THEORETICAL'),
      unit('r', 'RESERVED'),
    ]);
  });

  it('moves an equipped instance to the row Accounting answered', () => {
    const items = [unit('g', 'EQUIPPED', 'PRACTICAL')];

    expect(withEquipped(items, [{ itemInstanceId: 'g', row: 'THEORETICAL' }])).toEqual([
      unit('g', 'EQUIPPED', 'THEORETICAL'),
    ]);
  });

  it('keeps the same object when nothing changed, so nothing is drawn again', () => {
    const items = [unit('g', 'EQUIPPED', 'PRACTICAL')];

    expect(withEquipped(items, [{ itemInstanceId: 'g', row: 'PRACTICAL' }])[0]).toBe(items[0]);
  });
});
