import {
  COURSE_LAST_ACCESS_KEY,
  recordCourseAccess,
} from '../../../courses/data-access/course-access.util';
import { HttpErrorResponse, HttpResourceRef, provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  type TestRequest,
} from '@angular/common/http/testing';
import { DebugElement, computed, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { Observable, of, throwError } from 'rxjs';
import { afterEach, expect, vi } from 'vitest';

import { GenericSelect } from '@2026-p4-fe/ui';

import { ACCOUNTING_ROUTES, COURSE_INVENTORY_ROUTES } from '../../accounting.routes';
import { AccountingApiService } from '../../data-access/accounting-http/accounting-api.service';
import type {
  AccountingHistoryQuery,
  OwnMovementsQuery,
} from '../../data-access/accounting-http/accounting-api.service';
import type {
  BackendCoinsMovement,
  BackendEquipSelection,
  BackendEquipSelectionItem,
  BackendHistoryPage,
  BackendLivesMovement,
  BackendOwnMovement,
  BackendRejectedItem,
  BackendStudentEconomySummary,
} from '../../data-access/accounting-http/backend-accounting.dto';
import { COURSES_FIXTURE } from '../../data-access/accounting.fixtures';
import type { CourseAccounting } from '../../data-access/accounting.models';
import {
  CourseAccountingRef,
  CourseAccountingService,
} from '../../data-access/course-accounting.service';
import type {
  BackendMyCohort,
  BackendMyCohortsPage,
} from '../../data-access/course-http/course-cohorts-api.service';
import { RoadmapXpApiService } from '../../data-access/roadmap-http/roadmap-xp-api.service';
import type {
  BackendXpHistoryPage,
  BackendXpMovement,
  XpHistoryQuery,
} from '../../data-access/roadmap-http/roadmap-xp-api.service';
import { EconomyInventoryComponent } from '../../ui/economy-inventory/economy-inventory.component';
import { AccountingPageComponent, richestCourseId } from './accounting-page.component';
import { AccountingService } from '../../data-access/accounting.service';
import { CourseAiCreditsService } from '../../../courses/data-access/course-ai-credits.service';
import type { StudentCreditSummary } from '../../../../shared/ai-credits/data-access/ai-credit.models';
import { BreadcrumbService } from '../../../../core/layout/breadcrumb/breadcrumb.service';
import { todayDateValue } from '../../../../core/format';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import { LoggerService } from '../../../../core/logger/logger.service';
import { SystemSettingsService } from '../../../../core/config/system-settings';
import {
  createSystemSettingsStub,
  type SystemSettingsStub,
} from '../../../../core/config/system-settings/system-settings.testing';

interface State {
  loading?: boolean;
  error?: boolean;
  /** What the failed request threw; a generic error when not set. */
  failure?: unknown;
}

const failureOf = (state: State | undefined): unknown =>
  state?.error ? (state.failure ?? new Error('boom')) : undefined;

/** An Accounting `ErrorApi` answer, already in camelCase as the interceptor leaves it. */
const apiError = (status: number, error: string, requestId?: string): HttpErrorResponse =>
  new HttpErrorResponse({ status, error: { status, error, requestId } });

/**
 * Like the real `httpResource`, `value()` throws while the resource is in error, so a test of a
 * failure proves the page reads it with `hasValue()` (or `valueOr`) and does not break.
 */
const stubResource = <T>(value: T | undefined, state: State = {}): HttpResourceRef<T | undefined> =>
  ({
    value: () => {
      if (state.error) {
        throw new Error('Resource is currently in an error state', { cause: failureOf(state) });
      }
      return value;
    },
    hasValue: () => !state.error && value !== undefined,
    isLoading: () => state.loading ?? false,
    error: () => failureOf(state),
    reload: vi.fn<() => void>(),
  }) as unknown as HttpResourceRef<T | undefined>;

const movementsPage = <T>(content: T[], totalElements: number): BackendHistoryPage<T> => ({
  content,
  page: 0,
  size: 200,
  totalElements,
  totalPages: 1,
});

const coin = (id: string): BackendCoinsMovement => ({
  id,
  amount: 20,
  balanceAfter: 0,
  movementType: 'CHALLENGE_CREDIT',
  sourceReferenceId: null,
  description: 'Quiz',
  createdDatetime: '2026-10-07T10:00:00',
  reversionOfId: null,
  reversedByEntryId: null,
});

/** Coins paid for an auction won, a minute older than `coin` so it sorts after them. */
const auction = (id: string): BackendCoinsMovement => ({
  ...coin(id),
  amount: -300,
  movementType: 'AUCTION_WIN_DEBIT',
  description: 'Espada',
  createdDatetime: '2026-10-07T09:59:00',
});

/** An XP movement of Roadmap: an approved attempt that granted XP, unless overridden. */
const xpRow = (id: string, overrides: Partial<BackendXpMovement> = {}): BackendXpMovement => ({
  idAttempt: id,
  challengeId: 'ch-1',
  nodeId: 'n-1',
  sectionId: 's-1',
  roadmapId: 'r-1',
  xp: 50,
  countedInCourse: true,
  resultRevision: 1,
  previousResultRevision: null,
  postPassRepeat: false,
  status: 'APPROVED',
  attemptNumber: 1,
  score: null,
  maxScore: null,
  requiredMinimumsMet: null,
  recordedAt: '2026-10-07T10:30:00',
  ...overrides,
});

/** Page of XP movements, in the envelope Roadmap answers with. */
const xpPage = (
  data: BackendXpMovement[],
  totalItems: number = data.length,
): BackendXpHistoryPage => ({
  data,
  pagination: { page: 0, pageSize: 200, totalItems, totalPages: 1 },
  success: true,
  timestamp: '2026-10-27T12:00:00Z',
});

type CoinsPage = BackendHistoryPage<BackendCoinsMovement>;
type LivesPage = BackendHistoryPage<BackendLivesMovement>;
type OwnPage = BackendHistoryPage<BackendOwnMovement>;

/** What Accounting answers on `/me/movements`: it filters and pages; each row is a transaction. */
function serveMovements(
  rows: readonly BackendOwnMovement[],
  { resources, types, direction, page = 0, size = 100 }: OwnMovementsQuery,
): OwnPage {
  const listed = rows.filter(({ resource, coins, lives, item }) => {
    const amount = coins?.amount ?? 0;
    const type = (coins ?? lives ?? item)?.movementType ?? '';
    return (
      (!resources || resources.includes(resource)) &&
      (!types || types.includes(type)) &&
      (direction !== 'credit' || amount > 0) &&
      (direction !== 'debit' || amount < 0)
    );
  });
  return {
    content: listed.slice(page * size, (page + 1) * size),
    page,
    size,
    totalElements: listed.length,
    totalPages: Math.ceil(listed.length / size),
  };
}

const ownRows = (
  coins: readonly BackendCoinsMovement[],
  lives: readonly BackendLivesMovement[] = [],
): BackendOwnMovement[] => [
  ...coins.map(entry => ({
    resource: 'COINS' as const,
    coins: entry,
    lives: null,
    item: null,
    transactionRef: null,
  })),
  ...lives.map(entry => ({
    resource: 'LIVES' as const,
    coins: null,
    lives: entry,
    item: null,
    transactionRef: null,
  })),
];

interface Options {
  coins?: CoinsPage;
  lives?: LivesPage;
  /** XP movements Roadmap answers; its page is empty when unset. */
  xp?: BackendXpMovement[];
  /** Total the XP page reports, to read as cut when it is above what came. */
  xpTotal?: number;
  /** State of the XP history request: a failure must not break the list. */
  xpState?: State;
  /** State of the cohorts request, the list of courses. */
  cohorts?: State;
  /** Cohorts Course answers, with their status; none when unset. */
  cohortsContent?: BackendMyCohort[];
  /** State of the picked course request. */
  accounting?: State;
  /** State of every request of the own movements. */
  movementsState?: State;
  /** Movements whose answer the test drives, in place of the fixed ones. */
  driven?: HttpResourceRef<OwnPage | undefined>;
  /** The real Accounting service, over `HttpTestingController`. */
  realApi?: boolean;
  /** Movements of items, beside the coins and lives. */
  items?: BackendOwnMovement[];
  /** Pages Accounting reports to a read of the whole list. */
  wholePages?: number;
  /** Totals Accounting answers; unknown when unset. */
  summary?: BackendStudentEconomySummary;
  /** Answers the real HTTP calls (Motor's attempts) through `HttpTestingController`. */
  httpTesting?: boolean;
  courses?: CourseAccounting[];
  /** Answer of the equipment save; it succeeds with nothing rejected when unset. */
  equipAnswer?: Observable<BackendEquipSelection>;
  /** Platform settings the test can change; the real service when unset. */
  settings?: SystemSettingsStub;
  /** Coins of each course in the balances; none when unset. */
  balances?: { courseId: string; coins: number }[];
  /** State of the balances read. */
  balancesState?: State;
  /** AI credits LLM reports as available (V1 text); LLM gives no figure when unset. */
  aiCredits?: string;
}

type LogCall = (message: string, data?: unknown) => void;

/** Fake of the levels the page logs with. */
interface FakeLogger {
  error: ReturnType<typeof vi.fn<LogCall>>;
  warn: ReturnType<typeof vi.fn<LogCall>>;
}

/** Queries the page asked the movements ledgers for, read lazily like the resources do. */
interface Asked {
  /** Every query of `/me/movements` in use, one page or whole. */
  movements: () => OwnMovementsQuery[];
  summary: () => AccountingHistoryQuery | undefined;
  /** The XP history takes no window: Roadmap cannot narrow it by date. */
  xp: () => XpHistoryQuery | undefined;
  /** Cohort whose AI credits the page asks LLM for, if any. */
  aiCredits: () => string | undefined;
}

interface Opened {
  host: HTMLElement;
  asked: Asked;
  harness: RouterTestingHarness;
  cohorts: HttpResourceRef<BackendMyCohortsPage | undefined>;
  accounting: CourseAccountingRef;
  /** The reloads of the reads in use. */
  reloaded: ReturnType<typeof vi.fn<(query: OwnMovementsQuery) => void>>;
  /** The equipment saves the page sent. */
  equip: ReturnType<
    typeof vi.fn<(courseId: string, items: BackendEquipSelectionItem[]) => unknown>
  >;
  /** How many times a page asked for the course accounting: once per page instance. */
  accountingAsks: () => number;
  /** What the page logged. */
  logger: FakeLogger;
}

async function open(url: string, options: Options = {}): Promise<Opened> {
  const asked = {} as Asked;
  const courses = options.courses ?? COURSES_FIXTURE;
  const listed = !options.cohorts?.loading && !options.cohorts?.error;
  const cohorts = stubResource<BackendMyCohortsPage>(
    { content: options.cohortsContent ?? [] },
    options.cohorts,
  );
  const loaded = !options.accounting?.loading && !options.accounting?.error;
  let accounting = {} as CourseAccountingRef;
  let accountingAsks = 0;
  const courseAccounting = (courseId: () => string | undefined): CourseAccountingRef => {
    accountingAsks++;
    accounting = {
      value: computed(() => (loaded ? courses.find(c => c.courseId === courseId()) : undefined)),
      isLoading: signal(options.accounting?.loading ?? false),
      error: signal(failureOf(options.accounting)),
      accountingError: signal(failureOf(options.accounting)),
      noCourse: signal(false),
      reload: vi.fn<() => void>(),
      applyEquipped: vi.fn<(equipped: readonly BackendEquipSelectionItem[]) => void>(),
      reloadItems: vi.fn<() => void>(),
    };
    return accounting;
  };
  const rows = [
    ...ownRows(options.coins?.content ?? [], options.lives?.content ?? []),
    ...(options.items ?? []),
  ];
  const reloaded = vi.fn<(query: OwnMovementsQuery) => void>();
  const queries: (() => OwnMovementsQuery | undefined)[] = [];
  asked.movements = (): OwnMovementsQuery[] => queries.flatMap(query => query() ?? []);
  /** Like the real resource: idle without a query, and read again when the query changes. */
  const movementsResource = (
    query: () => OwnMovementsQuery | undefined,
    answer: (value: OwnMovementsQuery) => OwnPage,
  ): HttpResourceRef<OwnPage | undefined> => {
    queries.push(query);
    const state = options.movementsState ?? {};
    const value = computed(() => {
      const asking = query();
      if (!asking) return undefined;
      return options.driven ? options.driven.value() : answer(asking);
    });
    const failed = (): boolean => !!query() && (!!state.error || !!options.driven?.error());
    return {
      value: () => {
        if (failed()) throw new Error('Resource is currently in an error state');
        return value();
      },
      hasValue: () => !failed() && value() !== undefined,
      isLoading: () => !!query() && (options.driven?.isLoading() ?? state.loading ?? false),
      error: () => (query() ? (options.driven?.error() ?? failureOf(state)) : undefined),
      reload: () => {
        const asking = query();
        if (asking) reloaded(asking);
      },
    } as unknown as HttpResourceRef<OwnPage | undefined>;
  };
  const xp = stubResource(
    options.xpState?.error ? undefined : xpPage(options.xp ?? [], options.xpTotal),
    options.xpState,
  );
  const equip = vi.fn<(courseId: string, items: BackendEquipSelectionItem[]) => unknown>(
    () => options.equipAnswer ?? of({ equipped: [], unequipped: [], rejected: [] }),
  );
  const logger: FakeLogger = { error: vi.fn<LogCall>(), warn: vi.fn<LogCall>() };
  TestBed.configureTestingModule({
    providers: [
      provideSpanishI18n(),
      ...(options.httpTesting || options.realApi
        ? [provideHttpClient(), provideHttpClientTesting()]
        : []),
      // The page itself, without the redirect into the course (accounting.routes.spec).
      provideRouter(
        [
          {
            path: 'accounting',
            children: ACCOUNTING_ROUTES.map(route => ({ ...route, canActivate: [] })),
          },
          { path: 'courses/:cohortId/inventory', children: COURSE_INVENTORY_ROUTES },
          { path: 'elsewhere', children: [] },
        ],
        withComponentInputBinding(),
      ),
      {
        provide: CourseAccountingService,
        useValue: {
          cohorts,
          courses: signal(listed ? courses : []),
          courseAccounting,
        },
      },
      ...(options.realApi
        ? []
        : [
            {
              provide: AccountingApiService,
              useValue: {
                myMovementsResource: (
                  query: () => OwnMovementsQuery | undefined,
                ): HttpResourceRef<OwnPage | undefined> =>
                  movementsResource(query, value => serveMovements(rows, value)),
                allMyMovementsResource: (
                  query: () => OwnMovementsQuery | undefined,
                ): HttpResourceRef<OwnPage | undefined> =>
                  movementsResource(query, value => ({
                    ...serveMovements(rows, { ...value, page: 0, size: 1000 }),
                    totalPages: options.wholePages ?? 1,
                  })),
                myEconomySummaryResource: (
                  query: Asked['summary'],
                ): HttpResourceRef<BackendStudentEconomySummary | undefined> => {
                  asked.summary = query;
                  return stubResource(options.summary);
                },
                replaceMyEquipment: equip,
              },
            },
          ]),
      {
        provide: RoadmapXpApiService,
        useValue: {
          myXpHistoryResource: (
            query: Asked['xp'],
          ): HttpResourceRef<BackendXpHistoryPage | undefined> => {
            asked.xp = query;
            return xp;
          },
        },
      },
      {
        provide: CourseAiCreditsService,
        useValue: {
          myCreditsResource: (
            cohortId: Asked['aiCredits'],
          ): HttpResourceRef<StudentCreditSummary | undefined> => {
            asked.aiCredits = cohortId;
            return stubResource(
              options.aiCredits === undefined
                ? undefined
                : ({
                    balance: { available: { credits: options.aiCredits } },
                  } as unknown as StudentCreditSummary),
            );
          },
        },
      },
      { provide: LoggerService, useValue: logger },
      {
        provide: AccountingService,
        useValue: {
          userAccounting: stubResource({ courses: options.balances ?? [] }, options.balancesState),
        },
      },
      ...(options.settings ? [{ provide: SystemSettingsService, useValue: options.settings }] : []),
    ],
  });
  const harness = await RouterTestingHarness.create();
  await harness.navigateByUrl(url, AccountingPageComponent);
  harness.detectChanges();
  return {
    host: harness.routeNativeElement!,
    asked,
    harness,
    cohorts,
    accounting,
    reloaded,
    equip,
    accountingAsks: () => accountingAsks,
    logger,
  };
}

describe('AccountingPageComponent', () => {
  // The page remembers its course in the tab: each test starts without one.
  beforeEach(() => sessionStorage.clear());
  // Picking a course records it as the one opened last, which the next test would otherwise open.
  afterEach(() => localStorage.removeItem(COURSE_LAST_ACCESS_KEY));

  describe('picked course', () => {
    const [first, second, third] = COURSES_FIXTURE;
    const settle = async (harness: RouterTestingHarness): Promise<void> => {
      await harness.fixture.whenStable();
      harness.detectChanges();
    };
    /**
     * The course the page settled on. It names it in the URL (`?course=`), where the course pill of
     * the topbar reads it, also when the page resolved it from the last one seen.
     */
    const shownCourse = async (harness: RouterTestingHarness): Promise<string | null> => {
      await settle(harness);
      return new URL(TestBed.inject(Router).url, 'http://localhost').searchParams.get('course');
    };

    it('takes the old course inventory to the global page of that course', async () => {
      const { harness } = await open(`/courses/${second.courseId}/inventory`);

      expect(await shownCourse(harness)).toBe(second.courseId);
    });

    it('opens the course opened last when the URL names none', async () => {
      recordCourseAccess(third.courseId);
      try {
        const { harness } = await open('/accounting');

        expect(await shownCourse(harness)).toBe(third.courseId);
      } finally {
        localStorage.removeItem(COURSE_LAST_ACCESS_KEY);
      }
    });

    it('opens the course with the most coins when no course was used yet', async () => {
      const { harness } = await open('/accounting', {
        balances: [
          { courseId: first.courseId, coins: 0 },
          { courseId: second.courseId, coins: 40 },
          { courseId: third.courseId, coins: 15 },
        ],
      });

      expect(await shownCourse(harness)).toBe(second.courseId);
    });

    it('waits for the balances before picking a course, instead of the first one', async () => {
      const { harness, host } = await open('/accounting', { balancesState: { loading: true } });

      expect(await shownCourse(harness)).toBeNull();
      expect(host.querySelector('app-accounting-skeleton')).not.toBeNull();
    });

    it('prefers the course opened last over the one with the most coins', async () => {
      recordCourseAccess(third.courseId);
      const { harness } = await open('/accounting', {
        balances: [{ courseId: second.courseId, coins: 40 }],
      });

      expect(await shownCourse(harness)).toBe(third.courseId);
    });

    it('opens the first course when the balances fail', async () => {
      const { harness } = await open('/accounting', { balancesState: { error: true } });

      expect(await shownCourse(harness)).toBe(first.courseId);
    });

    it('names the course with the most coins, or none when no course has any', () => {
      expect(
        richestCourseId([
          { courseId: 'a', coins: 5 },
          { courseId: 'b', coins: 9 },
        ]),
      ).toBe('b');
      expect(richestCourseId([{ courseId: 'a', coins: 0 }])).toBeUndefined();
    });

    it('takes an archived course route to the global page with the available course', async () => {
      const archived: BackendMyCohort = {
        id: 'archived-cohort',
        courseBaseName: 'Programación III',
        status: 'ARCHIVED',
        startDate: '2026-03-01',
        endDate: '2026-07-31',
      };
      const { harness } = await open('/courses/archived-cohort/inventory', {
        cohortsContent: [archived],
      });

      expect(await shownCourse(harness)).toBe(first.courseId);
    });

    const archivedCohort = (id: string, status = 'ARCHIVED'): BackendMyCohort => ({
      id,
      courseBaseName: `Curso ${id}`,
      status,
      startDate: '2026-03-01',
      endDate: '2026-07-31',
    });

    it('says the economy of the courses is closed when every course of the student is archived', async () => {
      const { host } = await open('/accounting', {
        courses: [],
        cohortsContent: [archivedCohort('a'), archivedCohort('b')],
      });

      expect(host.textContent).toContain('La economía de tus cursos está cerrada');
      expect(host.textContent).not.toContain('Sin cursos');
    });

    it('keeps "Sin cursos" when a course of the student is not archived, only not offered yet', async () => {
      const { host } = await open('/accounting', {
        courses: [],
        cohortsContent: [archivedCohort('a'), archivedCohort('b', 'DRAFT')],
      });

      expect(host.textContent).toContain('Sin cursos');
      expect(host.textContent).not.toContain('está cerrada');
    });

    it('takes an unknown course route to the global page with the available course', async () => {
      const { harness } = await open('/courses/gone/inventory');

      expect(await shownCourse(harness)).toBe(first.courseId);
    });

    it('opens the course named by the URL', async () => {
      const { harness } = await open(`/accounting?course=${second.courseId}`);

      expect(await shownCourse(harness)).toBe(second.courseId);
    });

    it('opens the course named by the URL in the inventory too', async () => {
      const { harness } = await open(`/accounting/inventory?course=${third.courseId}`);

      expect(await shownCourse(harness)).toBe(third.courseId);
    });

    it('falls back to the first course when the URL names an unknown one', async () => {
      const { harness } = await open('/accounting?course=nope');

      expect(await shownCourse(harness)).toBe(first.courseId);
    });

    it('writes the first course to the URL when it names none, for the topbar pill', async () => {
      const { harness } = await open('/accounting');

      expect(await shownCourse(harness)).toBe(first.courseId);
    });

    it('reopens the course last seen in the tab when the URL names none', async () => {
      const { harness } = await open(`/accounting?course=${third.courseId}`);
      await harness.navigateByUrl('/accounting');

      expect(await shownCourse(harness)).toBe(third.courseId);
    });

    it('lets the URL win over the course last seen in the tab', async () => {
      const { harness } = await open(`/accounting?course=${third.courseId}`);
      await harness.navigateByUrl(`/accounting?course=${second.courseId}`);

      expect(await shownCourse(harness)).toBe(second.courseId);
    });

    it('follows the course the topbar pill writes to the URL', async () => {
      const { harness } = await open('/accounting');

      await TestBed.inject(Router).navigate([], {
        queryParams: { course: third.courseId },
        queryParamsHandling: 'merge',
      });

      expect(await shownCourse(harness)).toBe(third.courseId);
    });

    describe('cohorts of the mesh (2026-10-28)', () => {
      const PROGRAMACION_5 = '865d70ba-e2e5-44d0-9f13-95e1bc70c65a';
      const ASO = '42348ac6-2308-464d-b680-dc2f3a2054c2';
      const courses: CourseAccounting[] = [
        { ...first, courseId: PROGRAMACION_5, courseName: 'Programacion 5' },
        { ...second, courseId: ASO, courseName: 'Arquitectura de sistemas operativos' },
      ];

      it('reopens the cohort last seen in the tab, by its course-cohorts/me id', async () => {
        const { harness } = await open(`/accounting?course=${ASO}`, { courses });
        await harness.navigateByUrl('/accounting');

        expect(await shownCourse(harness)).toBe(ASO);
      });

      it('falls back to the first offered course when the URL names one no longer offered', async () => {
        // A student enrolled in a course that is missing from course-cohorts/me.
        const { harness } = await open('/accounting?course=dafa123c-89f5-4721-922b-ac286923a11c', {
          courses,
        });

        expect(await shownCourse(harness)).toBe(PROGRAMACION_5);
      });
    });

    describe('cohorts of the mesh (2026-10-31): one subject, same dates', () => {
      const ACC_1 = 'b453bf09-e45b-4051-9626-2c42bd16f644';
      const ACC_2 = '67fdba2e-6797-49a7-b804-92798c45a29c';
      const accounting = (
        course: CourseAccounting,
        courseId: string,
        courseName: string,
      ): CourseAccounting => ({
        ...course,
        courseId,
        courseName,
        startDate: '2026-10-31',
        endDate: '2027-02-28',
      });
      const courses: CourseAccounting[] = [
        accounting(second, ACC_2, 'ACC 2'),
        accounting(first, ACC_1, 'ACC 1'),
      ];

      it('ignores a remembered cohort that is no longer offered', async () => {
        const { harness } = await open(`/accounting?course=${ACC_1}`, { courses });
        // ACC 1 is archived meanwhile: Course stops offering it.
        const offered = TestBed.inject(CourseAccountingService).courses as ReturnType<
          typeof signal<CourseAccounting[]>
        >;
        offered.set([courses[0]]);
        await harness.navigateByUrl('/accounting');

        expect(await shownCourse(harness)).toBe(ACC_2);
      });
    });

    it('keeps the course when the student opens the inventory from the wallet', async () => {
      const { host, harness } = await open(`/accounting?course=${second.courseId}`);

      Array.from(host.querySelectorAll<HTMLElement>('generic-button'))
        .find(button => button.textContent?.includes('Ver mochila'))
        ?.click();
      await settle(harness);

      const url = TestBed.inject(Router).url;
      expect(url).toContain('/accounting/inventory');
      expect(url).toContain(`course=${second.courseId}`);
    });

    it('keeps the page and what it loaded when the student switches tabs', async () => {
      const { harness, accountingAsks, reloaded } = await open(
        `/accounting?course=${second.courseId}`,
      );
      const page = harness.routeDebugElement?.componentInstance as AccountingPageComponent;

      await harness.navigateByUrl(`/accounting/inventory?course=${second.courseId}`);
      await harness.navigateByUrl(`/accounting?course=${second.courseId}`);

      expect(harness.routeDebugElement?.componentInstance).toBe(page);
      expect(accountingAsks()).toBe(1);
      expect(reloaded).not.toHaveBeenCalled();
    });

    it('opens the market of the picked course from the inventory panel', async () => {
      const { host, harness } = await open(`/accounting?course=${second.courseId}`);
      const navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);

      Array.from(host.querySelectorAll<HTMLElement>('app-wallet-inventory-panel generic-button'))
        .find(button => button.textContent?.includes('Tienda'))
        ?.click();
      await settle(harness);

      expect(navigate).toHaveBeenCalledWith(['/courses', second.courseId, 'market']);
    });

    it('clears the resource filter when the course changes, also through browser back and forward', async () => {
      const { harness } = await open(
        `/accounting/movements?course=${first.courseId}&resource=lives`,
      );
      const resourceSelect = (): GenericSelect =>
        harness.fixture.debugElement.queryAll(By.directive(GenericSelect))[0]
          .componentInstance as GenericSelect;

      expect(resourceSelect().value()).toBe('lives');

      // A URL change that does not go through the course switch, like the back button does.
      await TestBed.inject(Router).navigateByUrl(`/accounting/movements?course=${second.courseId}`);
      await settle(harness);

      expect(resourceSelect().value()).toBe('all');
    });

    it('drops a resource picked in the list once the student leaves it, so "Ver más" of the auctions opens unfiltered', async () => {
      const { harness } = await open(`/accounting/movements?course=${first.courseId}`);
      const resourceSelect = (): GenericSelect =>
        harness.fixture.debugElement.queryAll(By.directive(GenericSelect))[0]
          .componentInstance as GenericSelect;

      resourceSelect().value.set('lives');
      await settle(harness);
      expect(resourceSelect().value()).toBe('lives');

      // Back to the wallet, then "Ver más" of the auctions won: same `?resource=` (none) as before.
      await TestBed.inject(Router).navigateByUrl(`/accounting?course=${first.courseId}`);
      await settle(harness);
      await TestBed.inject(Router).navigateByUrl(
        `/accounting/movements?course=${first.courseId}&scope=auctions`,
      );
      await settle(harness);

      expect(resourceSelect().value()).toBe('all');
    });

    it('does not warn about truncation while the movements are reloading', async () => {
      const { host } = await open('/accounting/movements', {
        coins: movementsPage([coin('a')], 350),
        movementsState: { loading: true },
      });

      expect(host.querySelector('.notice')).toBeNull();
    });

    it('shows the button of the item movements in the backpack and no section tabs', async () => {
      const { host } = await open(`/accounting/inventory?course=${second.courseId}`);
      expect(host.querySelector('generic-nav-tabs')).toBeNull();
      expect(
        Array.from(host.querySelectorAll('generic-button button')).some(
          button => button.textContent?.trim() === 'Movimientos de ítems',
        ),
      ).toBe(true);
    });

    it('does not bring the movements drawer back open when the student returns to the backpack', async () => {
      const { harness, host } = await open(`/accounting/inventory?course=${second.courseId}`);
      const drawerHead = (): Element | null => document.querySelector('.tpi-drawer-head');
      const movements = Array.from(host.querySelectorAll('generic-button button')).find(
        button => button.textContent?.trim() === 'Movimientos de ítems',
      );
      movements?.dispatchEvent(new MouseEvent('click', { bubbles: true }));
      await harness.fixture.whenStable();
      expect(drawerHead()).not.toBeNull();

      await harness.navigateByUrl(`/accounting?course=${second.courseId}`);
      await harness.navigateByUrl(`/accounting/inventory?course=${second.courseId}`);
      await harness.fixture.whenStable();

      expect(drawerHead()).toBeNull();
    });

    it('goes back to the resources from the full list of movements', async () => {
      const { harness, host } = await open(`/accounting/movements?course=${second.courseId}`);
      const back = host.querySelector<HTMLAnchorElement>('.title-slot app-back-link a');
      back?.click();
      await settle(harness);

      const url = TestBed.inject(Router).url;
      expect(url).not.toContain('movements');
      expect(host.querySelector('app-student-wallet-hero')).not.toBeNull();
    });
  });

  describe('truncated movements', () => {
    it('warns with the count read when a list read whole was cut at the cap', async () => {
      const { host } = await open('/accounting/movements?resource=xp', { wholePages: 15 });

      expect(host.querySelector('.notice')?.textContent).toContain('1000');
    });

    it('stays quiet when every movement of the period was loaded', async () => {
      const { host } = await open('/accounting/movements', {
        coins: movementsPage([coin('a')], 1),
      });

      expect(host.querySelector('.notice')).toBeNull();
    });

    it('warns with the count loaded when the XP history was cut, as Roadmap reports it', async () => {
      const { host } = await open('/accounting/movements', {
        xp: Array.from({ length: 30 }, (_, i) => xpRow(`a-${i}`)),
        xpTotal: 120,
      });

      expect(host.querySelector('.notice')?.textContent).toContain('30');
    });
  });

  describe('pages of the server', () => {
    /** Coins movements a minute apart, newest first, from 12:00 down. */
    const minutesApart = (count: number): BackendCoinsMovement[] =>
      Array.from({ length: count }, (_, index) => ({
        ...coin(`c${index}`),
        createdDatetime: new Date(Date.parse('2026-10-07T12:00:00') - index * 60_000).toISOString(),
      }));
    const minute = (index: number, seconds = 0): string =>
      new Date(Date.parse('2026-10-07T12:00:00') - index * 60_000 + seconds * 1000).toISOString();
    const list = (harness: RouterTestingHarness): DebugElement =>
      harness.fixture.debugElement.query(By.css('app-wallet-movements'));
    const change = async (
      harness: RouterTestingHarness,
      event: string,
      value: unknown,
    ): Promise<void> => {
      list(harness).triggerEventHandler(event, value);
      await harness.fixture.whenStable();
      harness.detectChanges();
    };
    const count = (host: HTMLElement): number =>
      host.querySelectorAll('app-wallet-movements li.row').length;

    it('asks one page at a time', async () => {
      const { asked, harness, host } = await open('/accounting/movements', {
        coins: movementsPage(minutesApart(45), 45),
      });
      expect(asked.movements()).toEqual([expect.objectContaining({ page: 0, size: 20 })]);
      expect(count(host)).toBe(20);

      await change(harness, 'pageRequested', 2);

      expect(asked.movements()).toEqual([expect.objectContaining({ page: 2, size: 20 })]);
      expect(count(host)).toBe(5);
    });

    it('lists each XP without a transaction on the page of its time, and only there', async () => {
      const { asked, harness, host } = await open('/accounting/movements', {
        coins: movementsPage(minutesApart(45), 45),
        xp: [
          xpRow('first', { recordedAt: minute(5, 30) }),
          xpRow('second', { recordedAt: minute(25, 30) }),
          xpRow('last', { recordedAt: minute(60) }),
        ],
      });
      expect(count(host)).toBe(21);

      await change(harness, 'pageRequested', 1);
      // The transaction before the page ends the stretch of time of its XP.
      expect(asked.movements()).toContainEqual(expect.objectContaining({ page: 19, size: 1 }));
      expect(count(host)).toBe(21);

      await change(harness, 'pageRequested', 2);
      expect(count(host)).toBe(6);
    });

    it('sends the resource and the direction, back on the first page', async () => {
      const { asked, harness } = await open('/accounting/movements', {
        coins: movementsPage(minutesApart(45), 45),
      });
      await change(harness, 'pageRequested', 1);

      await change(harness, 'directionChange', 'debit');
      await change(harness, 'resourceChange', 'coins');

      expect(asked.movements()).toEqual([
        expect.objectContaining({ resources: ['COINS'], direction: 'debit', page: 0, size: 20 }),
      ]);
    });

    it('lists no XP alone under a direction: it moved no coins', async () => {
      const { harness, host } = await open('/accounting/movements', { xp: [xpRow('a-1')] });
      expect(count(host)).toBe(1);

      await change(harness, 'directionChange', 'credit');

      expect(count(host)).toBe(0);
    });

    it('reads the list whole only while a search or the XP needs it', async () => {
      const { asked, harness, host } = await open('/accounting/movements', {
        coins: movementsPage(minutesApart(45), 45),
      });

      await change(harness, 'queryChange', 'desafio');
      expect(asked.movements()).toHaveLength(1);
      expect(asked.movements()[0].page).toBeUndefined();
      expect(host.querySelector('.count')?.textContent).toContain('45');

      await change(harness, 'queryChange', '');
      expect(asked.movements()).toEqual([expect.objectContaining({ page: 0, size: 20 })]);
    });

    it('shows the totals Accounting sums, not those of the page', async () => {
      const { host } = await open('/accounting/movements', {
        coins: movementsPage(minutesApart(45), 45),
        summary: {
          totalBalance: 700,
          reservedBalance: 0,
          availableBalance: 700,
          coinsEarned: 987,
          coinsSpent: 321,
          livesLost: 2,
          currentLives: 3,
          active: true,
        },
      });

      const period = host.querySelector('.period')?.textContent ?? '';
      expect(period).toContain('+987');
      expect(period).toContain('321');
      expect(period).toContain('vidas perdidas');
    });

    it('asks no totals for the auctions, which are not every movement', async () => {
      const { asked } = await open('/accounting/movements?scope=auctions');

      expect(asked.summary()).toBeUndefined();
      expect(asked.movements()[0].types).toEqual(['AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT']);
    });
  });

  describe('over the real resources', () => {
    it('holds the page while the next one loads and goes back when the list got shorter', async () => {
      const { harness, host } = await open('/accounting/movements', { realApi: true });
      const http = TestBed.inject(HttpTestingController);
      const settle = async (): Promise<void> => {
        for (let round = 0; round < 3; round++) {
          TestBed.tick();
          await new Promise(resolve => setTimeout(resolve));
          harness.detectChanges();
        }
      };
      const answer = async (page: number, total: number, size: number): Promise<void> => {
        const request = http.expectOne(r => r.url.endsWith('/me/movements'));
        expect(request.request.params.get('page')).toBe(`${page}`);
        request.flush({
          content: ownRows(Array.from({ length: size }, (_, i) => coin(`p${page}-${i}`))),
          page,
          size: 20,
          totalElements: total,
          totalPages: Math.ceil(total / 20),
        });
        await settle();
      };
      const rows = (): number => host.querySelectorAll('app-wallet-movements li.row').length;
      const goTo = async (page: number): Promise<void> => {
        harness.fixture.debugElement
          .query(By.css('app-wallet-movements'))
          .triggerEventHandler('pageRequested', page);
        await settle();
      };
      await settle();
      await answer(0, 45, 20);
      expect(rows()).toBe(20);

      await goTo(2);
      expect(rows()).toBe(20);
      expect(host.querySelector<HTMLElement>('app-wallet-movements ul.list')?.inert).toBe(true);
      expect(host.querySelector('generic-pagination')).not.toBeNull();
      // Meanwhile the ledger shrank: the third page is past the end.
      await answer(2, 25, 0);
      await answer(1, 25, 5);

      expect(rows()).toBe(5);
      expect(host.querySelector<HTMLElement>('app-wallet-movements ul.list')?.inert).toBe(false);
    });
  });

  describe('over the real resources, without the transaction before', () => {
    it('keeps the page, says XP may be missing and retries only that read', async () => {
      const { harness, host } = await open('/accounting/movements', {
        realApi: true,
        xp: [xpRow('alone', { recordedAt: '2026-10-07T10:30:00' })],
      });
      const http = TestBed.inject(HttpTestingController);
      const settle = async (): Promise<void> => {
        for (let round = 0; round < 3; round++) {
          TestBed.tick();
          await new Promise(resolve => setTimeout(resolve));
          harness.detectChanges();
        }
      };
      const read = (size: string): TestRequest =>
        http.expectOne(r => r.url.endsWith('/me/movements') && r.params.get('size') === size);
      const page = (index: number, size: number, rows: BackendCoinsMovement[]): OwnPage => ({
        ...movementsPage(ownRows(rows), 25),
        page: index,
        size,
        totalPages: Math.ceil(25 / size),
      });
      const rows = (): number => host.querySelectorAll('app-wallet-movements li.row').length;
      await settle();
      read('20').flush(page(0, 20, [coin('newest')]));
      await settle();

      harness.fixture.debugElement
        .query(By.css('app-wallet-movements'))
        .triggerEventHandler('pageRequested', 1);
      await settle();
      read('20').flush(page(1, 20, [coin('older')]));
      read('1').flush({}, { status: 503, statusText: 'Unavailable' });
      await settle();

      expect(rows()).toBe(1);
      const notice = host.querySelector('.xp-incomplete');
      expect(notice?.textContent).toContain('Puede faltar XP en esta página');

      notice?.querySelector<HTMLButtonElement>('button')?.click();
      await settle();
      http.expectNone(r => r.url.endsWith('/me/movements') && r.params.get('size') === '20');
      read('1').flush(
        page(19, 1, [{ ...coin('boundary'), createdDatetime: '2026-10-07T11:00:00' }]),
      );
      await settle();

      expect(host.querySelector('.xp-incomplete')).toBeNull();
      expect(rows()).toBe(2);
    });
  });

  describe('item movements under the backpack', () => {
    const spent: BackendOwnMovement = {
      resource: 'ITEMS',
      coins: null,
      lives: null,
      transactionRef: 'attempt:a-1',
      item: {
        id: 'i-1',
        itemInstanceId: 'instance-1',
        itemName: 'Escudo',
        itemType: 'SHIELD',
        movementType: 'RESOLVED',
        remainingUsesAfter: 0,
        maxCharges: 1,
        challengeId: 'a-1',
        orderId: 'order-1',
        createdDatetime: '2026-01-05T10:00:00',
      },
    };
    const panel = (harness: RouterTestingHarness): DebugElement =>
      harness.fixture.debugElement.query(By.css('app-economy-inventory'));

    it('lists each transaction whole, with its XP however old it is', async () => {
      const { harness } = await open('/accounting/inventory', {
        items: [spent],
        xp: [xpRow('a-1', { recordedAt: '2026-01-05T10:00:05' }), xpRow('other')],
      });

      const economy = panel(harness).componentInstance as EconomyInventoryComponent;
      const entries = economy.ledgerEntries();
      expect(entries).toHaveLength(1);
      expect([entries[0].resource, entries[0].legs?.map(leg => leg.resource)]).toEqual([
        'xp',
        ['items'],
      ]);
    });

    it('waits for its own read and retries only that one', async () => {
      const { harness, reloaded } = await open('/accounting/inventory', {
        movementsState: { loading: true },
      });

      expect((panel(harness).componentInstance as EconomyInventoryComponent).ledgerLoading()).toBe(
        true,
      );
      panel(harness).triggerEventHandler('ledgerRetry', undefined);

      expect(reloaded).toHaveBeenCalledTimes(1);
      expect(reloaded).toHaveBeenCalledWith(expect.objectContaining({ resources: ['ITEMS'] }));
    });
  });

  describe('XP of Roadmap', () => {
    const rows = (host: HTMLElement): string[] =>
      [...host.querySelectorAll('.list .row .name')].map(name =>
        (name.textContent ?? '').replace(/\s+/g, ' ').trim(),
      );

    it('lists the XP beside the coins and the lives, newest first', async () => {
      const { host } = await open('/accounting/movements', {
        coins: movementsPage([coin('a')], 1),
        xp: [xpRow('a-1', { score: 80, maxScore: 100 })],
      });

      // The XP movement is half an hour newer than the coins one.
      expect(rows(host)).toEqual(['Desafío aprobado · 80/100', 'Desafío resuelto']);
    });

    it('asks Roadmap for the XP without a window: its history takes no dates', async () => {
      const { asked } = await open('/accounting/movements', { xp: [xpRow('a-1')] });

      expect(asked.xp()).toEqual({
        courseId: COURSES_FIXTURE[0].courseId,
        size: 200,
      });
    });

    it('leaves out the XP that falls outside the period, which Roadmap cannot narrow', async () => {
      const { host } = await open('/accounting/movements', {
        xp: [xpRow('old', { recordedAt: '2020-01-01T10:00:00' }), xpRow('new')],
      });

      expect(rows(host)).toEqual(['Desafío aprobado']);
    });

    it('keeps the coins and the lives listed when Roadmap fails, only without XP rows', async () => {
      const { host } = await open('/accounting/movements', {
        coins: movementsPage([coin('a')], 1),
        xpState: { error: true },
      });

      expect(rows(host)).toEqual(['Desafío resuelto']);
      expect(host.querySelector('generic-empty-state')).toBeNull();
    });

    it('draws the full list without waiting for the XP of Roadmap', async () => {
      const { host } = await open('/accounting/movements', {
        coins: movementsPage([coin('a')], 1),
        xpState: { loading: true },
      });

      expect(rows(host).length).toBe(1);
    });

    it('does not wait for the XP in the latest movements of the wallet', async () => {
      const { host } = await open('/accounting', {
        coins: movementsPage([coin('a')], 1),
        xpState: { loading: true },
      });

      expect(host.querySelectorAll('.recent-row').length).toBeGreaterThan(0);
    });

    it('lists the latest XP with the other movements of the wallet', async () => {
      const { host } = await open('/accounting', {
        xp: [xpRow('a-1')],
        coins: movementsPage([coin('a')], 1),
      });
      const recent = [...host.querySelectorAll('.recent-row')].map(row =>
        (row.textContent ?? '').replace(/\s+/g, ' ').trim(),
      );

      expect(recent.length).toBe(2);
      expect(recent.some(row => row.includes('Desafío aprobado'))).toBe(true);
    });

    it('reads an XP row of the wallet as XP, not as coins', async () => {
      const { host } = await open('/accounting', { xp: [xpRow('a-1')] });
      const row = host.querySelector('.recent-row');

      // It used to take the coin sprite and the "monedas" unit of the other ledger.
      expect(row?.querySelector('.ico.xp generic-icon')).not.toBeNull();
      expect(row?.querySelector('.ico generic-item-icon')).toBeNull();
      expect(row?.textContent?.replace(/\s+/g, ' ')).toContain('XP');
      expect(row?.textContent).not.toContain('monedas');
    });
  });

  describe('sections and states', () => {
    const [first] = COURSES_FIXTURE;
    const DAY = 24 * 60 * 60 * 1000;
    const daysAgo = (iso: string | undefined): number =>
      (Date.now() - new Date(iso ?? '').getTime()) / DAY;
    const crumbText = (_host: HTMLElement): string =>
      TestBed.inject(BreadcrumbService)
        .items()
        .map(crumb => crumb.label)
        .join(' / ');
    const button = (root: HTMLElement, label: string): HTMLElement | undefined =>
      Array.from(root.querySelectorAll<HTMLElement>('generic-button')).find(b =>
        b.textContent?.includes(label),
      );

    it('shows the wallet at /accounting', async () => {
      const { host } = await open('/accounting');

      expect(host.querySelectorAll('.wallet > generic-section-card').length).toBe(2);
      expect(host.querySelector('app-wallet-movements')).toBeNull();
      expect(host.querySelector('app-economy-inventory')).toBeNull();
    });

    it('keeps the coins card and the lives and XP on top, then auctions with equipment and the movements', async () => {
      const { host } = await open('/accounting');
      const stats = Array.from(host.querySelectorAll('app-economy-stats'));
      const grid = host.querySelector('.wallet')!;

      // The coins and the reserved ones have their own card; the strip keeps lives and XP.
      expect(host.querySelector('app-student-wallet-hero')).not.toBeNull();
      expect(stats.length).toBe(1);
      expect(Array.from(stats[0].querySelectorAll('.res')).map(cell => cell.classList[1])).toEqual([
        'lives',
        'xp',
      ]);
      expect(stats[0].querySelector('.res.xp .res-k')?.textContent).toContain('XP');
      expect(Array.from(grid.children).map(child => child.tagName.toLowerCase())).toEqual([
        'generic-section-card',
        'app-wallet-inventory-panel',
        'generic-section-card',
      ]);
    });

    it('gives the list of movements the coins the course holds', async () => {
      const { host } = await open(`/accounting/movements?course=${first.courseId}`);
      const list = host.querySelector('app-wallet-movements')?.textContent ?? '';

      expect(list.replace(/\s+/g, ' ')).toContain(`Reservados ${first.reservedCoins} hoy`);
    });

    describe('the coins card of the wallet', () => {
      const title = (host: HTMLElement): string =>
        (host.querySelector('generic-title')?.textContent ?? '').replace(/\s+/g, ' ').trim();

      it('keeps the title of the wallet and leaves out the subtitle that repeats it', async () => {
        const { host } = await open('/accounting');

        expect(title(host)).toBe('Billetera');
        expect(host.querySelector('generic-subtitle')).toBeNull();
      });

      it('keeps the title of the equipment', async () => {
        const { host } = await open('/accounting/inventory');

        expect(title(host)).toBe('Mochila');
      });

      it('shows the course name beside the title in the wallet', async () => {
        const [course] = COURSES_FIXTURE;
        const { host } = await open('/accounting');
        expect(host.querySelector('.course-name')?.textContent?.trim()).toBe(course.courseName);
      });

      it('shows the course name beside the title in the inventory', async () => {
        const [course] = COURSES_FIXTURE;
        const { host } = await open('/accounting/inventory');
        expect(host.querySelector('.course-name')?.textContent?.trim()).toBe(course.courseName);
      });

      it('gives the card the course, the coins and the reserved ones', async () => {
        const { host } = await open('/accounting');
        const hero = host.querySelector('app-student-wallet-hero')!;
        const [course] = COURSES_FIXTURE;

        expect(hero.textContent).toContain(course.courseName);
        expect(hero.textContent).toContain('450');
        expect(hero.querySelector('.reserved-num')?.textContent).toContain('120');
        expect(host.querySelector('app-economy-stats')?.textContent).not.toContain(
          'Monedas disponibles',
        );
      });

      it('links the card to the movements filtered by coins, keeping the course', async () => {
        const { harness, host } = await open(`/accounting?course=${COURSES_FIXTURE[0].courseId}`);

        const link = host.querySelector<HTMLAnchorElement>('app-student-wallet-hero a.see');
        expect(link?.getAttribute('href')).toContain('/accounting/movements');
        expect(link?.getAttribute('href')).toContain('resource=coins');
        expect(link?.getAttribute('href')).toContain(`course=${COURSES_FIXTURE[0].courseId}`);

        link?.click();
        await harness.fixture.whenStable();

        expect(TestBed.inject(Router).url).toContain('resource=coins');
      });

      it('does not render an auctions link in the wallet card', async () => {
        const { host } = await open('/accounting');

        const auctionsLink = host.querySelector<HTMLAnchorElement>(
          'app-student-wallet-hero a[href*="market/auctions"]',
        );

        expect(auctionsLink).toBeNull();
      });

      it('does not draw the card in the full list of movements', async () => {
        const { host } = await open('/accounting/movements');

        expect(host.querySelector('app-student-wallet-hero')).toBeNull();
      });

      it('does not draw the card in the equipment', async () => {
        const { host } = await open('/accounting/inventory');

        expect(host.querySelector('app-student-wallet-hero')).toBeNull();
      });
    });

    it('shows the full list of movements at /accounting/movements', async () => {
      const { host } = await open('/accounting/movements');

      expect(host.querySelector('app-wallet-movements')).not.toBeNull();
      expect(host.querySelector('generic-section-card')).toBeNull();
      expect(host.querySelector('app-economy-stats')).toBeNull();
      expect(crumbText(host)).toContain('Movimientos');
    });

    it('starts the full list of movements at the top, not at the scroll of the wallet', async () => {
      const scrollTo = vi.spyOn(window, 'scrollTo').mockImplementation(() => undefined);
      try {
        const { harness } = await open(`/accounting?course=${first.courseId}`);
        expect(scrollTo).not.toHaveBeenCalled();

        await harness.navigateByUrl(`/accounting/movements?course=${first.courseId}`);

        expect(scrollTo.mock.calls as unknown[][]).toEqual([[{ top: 0 }]]);
      } finally {
        scrollTo.mockRestore();
      }
    });

    it('lets the pointer through the unseen title to the way back that shares its cell', async () => {
      const { host } = await open(`/accounting/movements?course=${first.courseId}`);
      const title = host.querySelector<HTMLElement>('.title-slot generic-title');

      expect(title?.classList).toContain('unseen');
      expect(getComputedStyle(title!).pointerEvents).toBe('none');
    });

    it('offers a way back to the wallet of the same course instead of the lives and coins', async () => {
      const { host } = await open(`/accounting/movements?course=${first.courseId}&scope=auctions`);
      const back = host.querySelector<HTMLAnchorElement>('app-back-link a');

      expect(back?.textContent).toContain('Volver a la billetera');
      expect(back?.getAttribute('href')).toBe(`/accounting?course=${first.courseId}`);
    });

    it('shows every amount of a challenge in the latest movements, not only its XP', async () => {
      const { host } = await open('/accounting', {
        coins: movementsPage([{ ...coin('c1'), sourceReferenceId: 'a-1' }], 1),
        xp: [xpRow('a-1', { recordedAt: '2026-10-07T10:00:05' })],
      });
      const [, latest] = Array.from(host.querySelectorAll('generic-section-card'));
      const rows = latest.querySelectorAll('.recent-row');
      expect(rows.length).toBe(1);
      expect(rows[0].querySelectorAll('.recent-amount app-resource-amount').length).toBe(2);
    });

    it('tags each bonus of a challenge in the latest movements, beside its amount', async () => {
      const { host } = await open('/accounting', {
        coins: movementsPage(
          [
            { ...coin('c1'), amount: 100, sourceReferenceId: 'a-1' },
            {
              ...coin('c2'),
              amount: 137,
              movementType: 'CHALLENGE_BONUS_CREDIT',
              sourceReferenceId: 'a-1',
            },
          ],
          2,
        ),
        xp: [xpRow('a-1', { xp: 251, bonusXp: 1, recordedAt: '2026-10-07T10:00:05' })],
      });
      const [, latest] = Array.from(host.querySelectorAll('generic-section-card'));
      const parts = Array.from(latest.querySelectorAll('.recent-row .recent-part'));
      const text = (element: Element | null): string | null =>
        element?.textContent?.replace(/\s+/g, ' ').trim() ?? null;

      // Each bonus right after what the challenge gave of its resource, with its tag.
      expect(parts.map(part => text(part.querySelector('app-resource-amount')))).toEqual([
        '+250 XP',
        '+1 XP de bono',
        '+100 monedas',
        '+137 monedas de bono',
      ]);
      expect(parts.map(part => text(part.querySelector('.bonus-tag')))).toEqual([
        null,
        'Bono',
        null,
        'Bono',
      ]);
    });

    it('leaves movements worth 0 out of the latest movements', async () => {
      const { host } = await open('/accounting', {
        coins: movementsPage([{ ...coin('zero'), amount: 0 }, coin('c1')], 2),
      });
      const [, latest] = Array.from(host.querySelectorAll('generic-section-card'));

      expect(latest.querySelectorAll('.recent-row').length).toBe(1);
    });

    it('lists only the five latest movements and auctions in the wallet', async () => {
      const items = [
        ...Array.from({ length: 7 }, (_, i) => coin(`c${i}`)),
        auction('a1'),
        auction('a2'),
      ];
      const { host } = await open('/accounting', {
        coins: movementsPage(items, items.length),
      });
      const [auctions, latest] = Array.from(host.querySelectorAll('generic-section-card'));

      expect(latest.querySelectorAll('.recent-row').length).toBe(5);
      expect(auctions.querySelectorAll('.recent-row').length).toBe(2);
      expect(auctions.querySelectorAll('.recent-row .ico generic-item-icon').length).toBe(2);
      // The amount carries the coin instead of the word "monedas".
      expect(auctions.querySelectorAll('.recent-amount generic-item-icon').length).toBe(2);
      // The backend description is free text that may carry ids: the row is named by its kind.
      expect(auctions.textContent).toContain('Subasta ganada en la tienda');
      expect(auctions.textContent).not.toContain('Espada');
    });

    it('shows the kit empty state, with its icon, title and description, when there is nothing to list', async () => {
      const { host } = await open('/accounting', { coins: movementsPage([coin('c1')], 1) });
      const [auctions, latest] = Array.from(host.querySelectorAll('generic-section-card'));
      const empty = auctions.querySelector('generic-empty-state.recent-empty');

      expect(empty?.querySelector('generic-icon')).not.toBeNull();
      expect(empty?.textContent).toContain('Sin subastas ganadas');
      expect(empty?.textContent).toContain(
        'Todavía no ganaste ninguna subasta en los últimos 3 meses.',
      );
      expect(latest.querySelector('.recent-empty')).toBeNull();
    });

    it('shows the same empty state for the movements when the period has none', async () => {
      const { host } = await open('/accounting', { coins: movementsPage([], 0) });
      const [, latest] = Array.from(host.querySelectorAll('generic-section-card'));

      expect(latest.querySelector('.recent-empty')?.textContent).toContain('Sin movimientos');
    });

    it('has a button beside the title of the latest auctions to the active auctions of its course in the Tienda', async () => {
      const { host } = await open(`/accounting?course=${first.courseId}`);
      const [auctions] = Array.from(host.querySelectorAll('generic-section-card'));
      const link = auctions.querySelector<HTMLAnchorElement>('.card-foot a.auctions-action');

      expect(link?.textContent?.trim()).toBe('Ver subastas activas');
      expect(link?.getAttribute('href')).toBe(`/courses/${first.courseId}/market/auctions`);
    });

    it('links "Ver más" to the full list of movements and of auctions, keeping the course', async () => {
      const { host } = await open(`/accounting?course=${first.courseId}`);
      const [auctions, latest] = Array.from(
        host.querySelectorAll<HTMLAnchorElement>('generic-section-card a.see-more'),
      ).map(a => a.getAttribute('href') ?? '');

      expect(latest).toContain('/accounting/movements');
      expect(latest).toContain(`course=${first.courseId}`);
      expect(latest).not.toContain('scope=');
      expect(auctions).toContain('scope=auctions');
    });

    it('lists only the auctions at /accounting/movements?scope=auctions', async () => {
      const { host } = await open('/accounting/movements?scope=auctions', {
        coins: movementsPage([coin('c1'), auction('a1')], 2),
      });

      expect(host.querySelectorAll('app-wallet-movements .row').length).toBe(1);
      expect(crumbText(host)).toContain('Subastas');
    });

    it('opens the full list filtered by the resource from the stats shortcuts of the wallet', async () => {
      const { harness } = await open(`/accounting?course=${first.courseId}`);

      harness.fixture.debugElement
        .query(By.css('app-economy-stats'))
        .triggerEventHandler('filter', 'lives');
      await harness.fixture.whenStable();
      harness.detectChanges();

      const url = TestBed.inject(Router).url;
      expect(url).toContain('/accounting/movements');
      expect(url).toContain('resource=lives');
      expect(url).toContain(`course=${first.courseId}`);
      expect(
        (
          harness.fixture.debugElement.queryAll(By.directive(GenericSelect))[0]
            .componentInstance as GenericSelect
        ).value(),
      ).toBe('lives');
    });

    it('reads the latest transactions with items only on the inventory, whatever the period', async () => {
      const { asked, harness } = await open('/accounting');
      expect(asked.movements().some(query => query.resources?.includes('ITEMS'))).toBe(false);

      await harness.navigateByUrl('/accounting/inventory');

      expect(asked.movements()).toEqual([
        { courseId: first.courseId, resources: ['ITEMS'], page: 0, size: 5 },
      ]);
    });

    it('offers the way back to the challenge the student came from, in the inventory only', async () => {
      const back = encodeURIComponent('/o/tup/roadmap/play/c-1?roadmap=r-2&group=g-1');
      const { host, harness } = await open(
        `/accounting/inventory?course=${first.courseId}&returnTo=${back}`,
      );

      const link = host.querySelector<HTMLAnchorElement>('app-back-link a');
      expect(link?.textContent).toContain('Volver al desafío');
      expect(link?.getAttribute('href')).toBe('/o/tup/roadmap/play/c-1?roadmap=r-2&group=g-1');

      await harness.navigateByUrl(`/accounting?course=${first.courseId}&returnTo=${back}`);
      expect(host.textContent).not.toContain('Volver al desafío');
    });

    it('keeps the way back through a detour to the movements', async () => {
      const back = encodeURIComponent('/o/tup/roadmap/play/c-1');
      const { host } = await open(
        `/accounting/movements?course=${first.courseId}&returnTo=${back}`,
      );

      // The way back to the wallet, and from it to the inventory, carries the challenge along.
      const toWallet = host.querySelector<HTMLAnchorElement>('app-back-link a');
      expect(toWallet?.getAttribute('href')).toContain(`returnTo=${back}`);
    });

    describe('row of the challenge (issue #2436)', () => {
      const back = encodeURIComponent('/o/tup/roadmap/play/c-1');
      const preferredRow = (harness: RouterTestingHarness): string | null =>
        (
          harness.fixture.debugElement.query(By.directive(EconomyInventoryComponent))
            .componentInstance as EconomyInventoryComponent
        ).preferredRow();

      it('opens the backpack on the row of the challenge the student came from', async () => {
        const { harness } = await open(
          `/accounting/inventory?course=${first.courseId}&returnTo=${back}&row=THEORETICAL`,
        );

        expect(preferredRow(harness)).toBe('THEORETICAL');
      });

      it('ignores a row the backpack does not have, and one for another course', async () => {
        const { harness } = await open(`/accounting/inventory?course=${first.courseId}&row=NOPE`);
        expect(preferredRow(harness)).toBeNull();

        await harness.navigateByUrl(`/accounting/inventory?course=unknown-course&row=THEORETICAL`);
        expect(preferredRow(harness)).toBeNull();
      });

      it('keeps the row with the way back through a detour to the movements', async () => {
        const { host } = await open(
          `/accounting/movements?course=${first.courseId}&returnTo=${back}&row=THEORETICAL`,
        );

        const toWallet = host.querySelector<HTMLAnchorElement>('app-back-link a');
        expect(toWallet?.getAttribute('href')).toContain('row=THEORETICAL');
      });

      it('keeps the row through the detour even without a way back', async () => {
        const { host } = await open(
          `/accounting/movements?course=${first.courseId}&row=THEORETICAL`,
        );

        const toWallet = host.querySelector<HTMLAnchorElement>('app-back-link a');
        expect(toWallet?.getAttribute('href')).toContain('row=THEORETICAL');
        expect(toWallet?.getAttribute('href')).not.toContain('returnTo=');
      });
    });

    it('offers no way back when the backpack opened another course than the challenge', async () => {
      const back = encodeURIComponent('/o/tup/roadmap/play/c-1');
      const { host } = await open(`/accounting/inventory?course=unknown-course&returnTo=${back}`);

      expect(host.textContent).not.toContain('Volver al desafío');
    });

    it('does not carry the way back to the course the page fell back to', async () => {
      const back = encodeURIComponent('/o/tup/roadmap/play/c-1');
      const { harness, host } = await open(
        `/accounting/inventory?course=unknown-course&returnTo=${back}`,
      );

      // The backpack has no section tabs: the link of the movements drawer must not carry an
      // address for another course.
      const movements = Array.from(host.querySelectorAll('generic-button button')).find(
        button => button.textContent?.trim() === 'Movimientos de ítems',
      );
      movements?.dispatchEvent(new MouseEvent('click', { bubbles: true }));
      // Not settled: once the page rewrites `?course=` to the one it fell back to, the address
      // names that course and its own way back is the one it keeps.
      harness.detectChanges();
      expect(
        document.querySelector('.ledger-drawer .tpi-drawer-foot a')?.getAttribute('href') ?? '',
      ).not.toContain('returnTo');
    });

    it('follows no address outside the app on the way back', async () => {
      const { host } = await open(
        `/accounting/inventory?returnTo=${encodeURIComponent('https://evil.example')}`,
      );

      expect(host.textContent).not.toContain('Volver al desafío');
    });

    it('shows the full inventory at /accounting/inventory', async () => {
      const { host } = await open('/accounting/inventory');

      expect(host.querySelector('app-economy-inventory')).not.toBeNull();
      expect(host.querySelector('app-wallet-movements')).toBeNull();
    });

    /** A selection of the backpack: each instance with its row. */
    const SAVED: BackendEquipSelectionItem[] = [
      { itemInstanceId: 'i-1', row: 'PRACTICAL' },
      { itemInstanceId: 'i-2', row: 'THEORETICAL' },
    ];

    it('saves the backpack and updates only the items, without reloading the course', async () => {
      const { harness, equip, accounting } = await open('/accounting/inventory', {
        equipAnswer: of({
          equipped: ['i-1', 'i-2'],
          items: SAVED,
          unequipped: [],
          rejected: [],
        }),
      });

      harness.fixture.debugElement
        .query(By.css('app-economy-inventory'))
        .triggerEventHandler('selectionChange', SAVED);
      harness.detectChanges();

      expect(equip).toHaveBeenCalledWith(first.courseId, SAVED);
      expect(accounting.applyEquipped).toHaveBeenCalledWith(SAVED);
      expect(accounting.reload).not.toHaveBeenCalled();
      expect(harness.routeNativeElement?.querySelector('app-economy-inventory')).not.toBeNull();
    });

    const testEquipmentRejection = async (
      rejectedItems: BackendRejectedItem[],
      selectedIds: string[],
      expectedSnippet: string,
    ): Promise<void> => {
      const rejected = await open('/accounting/inventory', {
        equipAnswer: of({
          equipped: [],
          items: [],
          unequipped: [],
          rejected: rejectedItems,
        }),
      });
      rejected.harness.fixture.debugElement
        .query(By.css('app-economy-inventory'))
        .triggerEventHandler(
          'selectionChange',
          selectedIds.map(itemInstanceId => ({ itemInstanceId, row: 'PRACTICAL' })),
        );
      rejected.harness.detectChanges();

      const alert = rejected.host.querySelector('[role="alert"]');
      expect(alert).not.toBeNull();
      expect(alert?.textContent).toContain(expectedSnippet);
      expect(rejected.accounting.applyEquipped).toHaveBeenCalledWith([]);
      expect(rejected.accounting.reload).not.toHaveBeenCalled();
      expect(rejected.accounting.reloadItems).toHaveBeenCalledTimes(1);
    };

    it('says which items could not be equipped when reserved for a challenge', async () => {
      await testEquipmentRejection(
        [
          {
            itemInstanceId: 'i-1',
            reason: 'ITEM_NOT_AVAILABLE',
            code: 'ACCOUNTING_ITEM_NOT_AVAILABLE',
          },
        ],
        ['i-1'],
        'reservados para un desafío',
      );
    });

    it('says the purchase is not confirmed yet when Accounting rejects the item for that', async () => {
      await testEquipmentRejection(
        [
          {
            itemInstanceId: 'i-1',
            reason: 'PURCHASE_NOT_CONFIRMED',
            code: 'ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED',
          },
        ],
        ['i-1'],
        'su compra no terminó de confirmarse',
      );
    });

    it('says the item is not owned when Accounting rejects it for ownership', async () => {
      await testEquipmentRejection(
        [
          {
            itemInstanceId: 'i-1',
            reason: 'ITEM_NOT_OWNED_BY_STUDENT',
            code: 'ACCOUNTING_ITEM_NOT_OWNED',
          },
        ],
        ['i-1'],
        'no son de tu cuenta',
      );
    });

    it('says the row does not take the item when Accounting rejects it for its row', async () => {
      await testEquipmentRejection(
        [
          {
            itemInstanceId: 'i-1',
            reason: 'ROW_NOT_ALLOWED',
            code: 'ACCOUNTING_ITEM_ROW_NOT_ALLOWED',
          },
        ],
        ['i-1'],
        'esa fila no los acepta',
      );
    });

    it('falls back to the legacy reason when Accounting answers without a code', async () => {
      await testEquipmentRejection(
        [
          {
            itemInstanceId: 'i-1',
            reason: 'PURCHASE_NOT_CONFIRMED',
          },
        ],
        ['i-1'],
        'su compra no terminó de confirmarse',
      );
    });

    it('says the account is busy when the save meets another operation', async () => {
      const { host, harness } = await open('/accounting/inventory', {
        equipAnswer: throwError(
          () =>
            new HttpErrorResponse({
              status: 503,
              error: { code: 'ACCOUNTING_ACCOUNT_BUSY', params: { retryAfterSeconds: 1 } },
            }),
        ),
      });
      harness.fixture.debugElement
        .query(By.css('app-economy-inventory'))
        .triggerEventHandler('selectionChange', []);
      harness.detectChanges();

      expect(host.querySelector('[role="alert"]')?.textContent).toContain(
        'ocupada con otra operación',
      );
    });

    it('explains a failed save and reloads the equipment the student has', async () => {
      const { host, harness, accounting } = await open('/accounting/inventory', {
        equipAnswer: throwError(() => new HttpErrorResponse({ status: 503 })),
      });
      harness.fixture.debugElement
        .query(By.css('app-economy-inventory'))
        .triggerEventHandler('selectionChange', []);
      harness.detectChanges();

      expect(host.querySelector('[role="alert"]')?.textContent).toContain(
        'No pudimos guardar tu mochila',
      );
      expect(accounting.reloadItems).toHaveBeenCalledTimes(1);
      expect(accounting.reload).not.toHaveBeenCalled();
    });

    it('forgets a failed save once the student leaves the inventory', async () => {
      const { host, harness } = await open('/accounting/inventory', {
        equipAnswer: throwError(() => new HttpErrorResponse({ status: 503 })),
      });
      harness.fixture.debugElement
        .query(By.css('app-economy-inventory'))
        .triggerEventHandler('selectionChange', []);
      harness.detectChanges();

      await harness.navigateByUrl('/accounting');
      await harness.navigateByUrl('/accounting/inventory');

      expect(host.textContent).not.toContain('No pudimos guardar tu mochila');
    });

    it('points to the second row of the wallet while it is below the screen', async () => {
      let report: IntersectionObserverCallback | undefined;
      vi.stubGlobal(
        'IntersectionObserver',
        class {
          constructor(callback: IntersectionObserverCallback) {
            report = callback;
          }
          observe = vi.fn();
          disconnect = vi.fn();
        },
      );
      const seen = (isIntersecting: boolean, top: number): void =>
        report?.(
          [{ isIntersecting, boundingClientRect: { top } } as IntersectionObserverEntry],
          {} as IntersectionObserver,
        );
      localStorage.removeItem('tpi-accounting-more-below-seen');
      try {
        const { host, harness } = await open('/accounting');
        const row = host.querySelector<HTMLElement>('.lower-row');
        const scrollIntoView = vi.fn();
        if (row) row.scrollIntoView = scrollIntoView;

        seen(false, 900);
        harness.detectChanges();
        expect(host.querySelector('.more-below')?.textContent).toContain(
          'Más abajo: tus últimos movimientos',
        );
        expect(host.querySelector('.more-below generic-button')?.getAttribute('variant')).toBe(
          'primary',
        );

        host.querySelector<HTMLButtonElement>('.more-below button')?.click();
        expect(scrollIntoView).toHaveBeenCalledTimes(1);
        expect(document.activeElement).toBe(row);

        seen(true, 400);
        harness.detectChanges();
        expect(host.querySelector('.more-below')).toBeNull();

        // Back at the top, the row is below again, but the hint already did its job.
        seen(false, 900);
        harness.detectChanges();
        expect(host.querySelector('.more-below')).toBeNull();
      } finally {
        vi.unstubAllGlobals();
        localStorage.removeItem('tpi-accounting-more-below-seen');
      }
    });

    it('drops the hint once the focus goes into the cards, so it never covers what has it', async () => {
      let report: IntersectionObserverCallback | undefined;
      vi.stubGlobal(
        'IntersectionObserver',
        class {
          constructor(callback: IntersectionObserverCallback) {
            report = callback;
          }
          observe = vi.fn();
          disconnect = vi.fn();
        },
      );
      localStorage.removeItem('tpi-accounting-more-below-seen');
      try {
        const { host, harness } = await open('/accounting');
        report?.(
          [
            {
              isIntersecting: false,
              boundingClientRect: { top: 900 },
            } as IntersectionObserverEntry,
          ],
          {} as IntersectionObserver,
        );
        harness.detectChanges();
        expect(host.querySelector('.more-below')).not.toBeNull();

        host.querySelector<HTMLElement>('.wallet a.see-more')?.focus();
        harness.detectChanges();

        expect(host.querySelector('.more-below')).toBeNull();
      } finally {
        vi.unstubAllGlobals();
        localStorage.removeItem('tpi-accounting-more-below-seen');
      }
    });

    it('does not point to the second row again on a later visit', async () => {
      let report: IntersectionObserverCallback | undefined;
      vi.stubGlobal(
        'IntersectionObserver',
        class {
          constructor(callback: IntersectionObserverCallback) {
            report = callback;
          }
          observe = vi.fn();
          disconnect = vi.fn();
        },
      );
      localStorage.setItem('tpi-accounting-more-below-seen', '1');
      try {
        const { host, harness } = await open('/accounting');

        report?.(
          [
            {
              isIntersecting: false,
              boundingClientRect: { top: 900 },
            } as IntersectionObserverEntry,
          ],
          {} as IntersectionObserver,
        );
        harness.detectChanges();

        expect(host.querySelector('.more-below')).toBeNull();
      } finally {
        vi.unstubAllGlobals();
        localStorage.removeItem('tpi-accounting-more-below-seen');
      }
    });

    it('shows the cards of the wallet, with the loading text, while the courses load', async () => {
      const { host } = await open('/accounting', { cohorts: { loading: true } });

      expect(host.querySelector('app-accounting-skeleton')?.textContent).toContain(
        'Cargando tus cursos...',
      );
      expect(host.querySelector('generic-nav-tabs')).toBeNull();
    });

    it('offers a retry when the courses fail to load, without sample courses', async () => {
      const { host, cohorts } = await open('/accounting', {
        cohorts: { error: true, failure: apiError(503, 'DEPENDENCY_UNAVAILABLE') },
      });

      expect(host.textContent).toContain('El servicio no está disponible');
      button(host, 'Reintentar')?.click();

      expect(cohorts.reload).toHaveBeenCalledTimes(1);
    });

    it('logs a failed list of courses', async () => {
      const { logger } = await open('/accounting', {
        cohorts: { error: true, failure: apiError(503, 'DEPENDENCY_UNAVAILABLE') },
      });

      expect(logger.error).toHaveBeenCalledWith('[Accounting] The courses could not be loaded', {
        kind: 'unavailable',
        status: 503,
        code: 'SERVICE_UNAVAILABLE',
      });
    });

    it('shows the cards of the wallet, with the loading text, while the picked course loads', async () => {
      const { host } = await open('/accounting', { accounting: { loading: true } });

      expect(host.querySelector('generic-nav-tabs')).toBeNull();
      expect(host.querySelector('app-accounting-skeleton')?.textContent).toContain(
        'Cargando tu economía...',
      );
      expect(host.querySelector('app-economy-stats')).toBeNull();
    });

    it('offers a retry when the picked course fails, without sample data', async () => {
      const { host, accounting } = await open('/accounting', { accounting: { error: true } });

      expect(host.textContent).toContain('No pudimos cargar tu economía');
      expect(host.querySelector('generic-nav-tabs')).toBeNull();
      expect(host.querySelector('app-economy-stats')).toBeNull();
      button(host, 'Reintentar')?.click();

      expect(accounting.reload).toHaveBeenCalledTimes(1);
    });

    it('logs the request id of a failed course instead of showing it', async () => {
      const { host, logger } = await open('/accounting', {
        accounting: { error: true, failure: apiError(500, 'INTERNAL_ERROR', 'req-42') },
      });

      expect(host.textContent).toContain('Ocurrió un error inesperado');
      expect(host.textContent).not.toContain('req-42');
      expect(logger.error).toHaveBeenCalledWith('[Accounting] The course could not be loaded', {
        kind: 'unknown',
        status: 500,
        code: 'INTERNAL_ERROR',
        requestId: 'req-42',
      });
      expect(logger.warn).not.toHaveBeenCalled();
    });

    it('logs an account that does not exist yet as a warning, without showing its id', async () => {
      const { host, logger } = await open('/accounting', {
        accounting: { error: true, failure: apiError(404, 'ACCOUNT_NOT_FOUND', 'req-43') },
      });

      expect(host.textContent).not.toContain('req-43');
      expect(logger.warn).toHaveBeenCalledWith('[Accounting] The course could not be loaded', {
        kind: 'no-account',
        status: 404,
        code: 'ACCOUNTING_ACCOUNT_NOT_FOUND',
        requestId: 'req-43',
      });
      expect(logger.error).not.toHaveBeenCalled();
    });

    it('says the account does not exist yet on a 404 ACCOUNT_NOT_FOUND, without a retry', async () => {
      const { host } = await open('/accounting', {
        accounting: { error: true, failure: apiError(404, 'ACCOUNT_NOT_FOUND') },
      });

      expect(host.textContent).toContain('Todavía no tenés cuenta en este curso');
      expect(button(host, 'Reintentar')).toBeFalsy();
    });

    it('offers a retry while the account is being created', async () => {
      const { host, accounting } = await open('/accounting', {
        accounting: { error: true, failure: apiError(404, 'ACCOUNT_NOT_YET_PROVISIONED') },
      });

      expect(host.textContent).toContain('Tu cuenta se está creando');
      button(host, 'Reintentar')?.click();
      expect(accounting.reload).toHaveBeenCalledTimes(1);
    });

    it('reads a bare 404 as an unavailable service, not as a missing account', async () => {
      const { host } = await open('/accounting', {
        accounting: { error: true, failure: new HttpErrorResponse({ status: 404 }) },
      });

      expect(host.textContent).toContain('El servicio no está disponible');
      expect(host.textContent).not.toContain('Todavía no tenés cuenta');
    });

    it('explains a 403 without offering a retry', async () => {
      const { host } = await open('/accounting', {
        accounting: { error: true, failure: apiError(403, 'ACCESS_FORBIDDEN') },
      });

      expect(host.textContent).toContain('No tenés permisos para realizar esta acción.');
      expect(button(host, 'Reintentar')).toBeUndefined();
    });

    it('says so when the student has no courses', async () => {
      const { host } = await open('/accounting', { courses: [] });

      expect(host.textContent).toContain('Sin cursos');
    });

    it('asks one page for each card of the wallet, over the default three months', async () => {
      const { asked } = await open('/accounting');

      const [recent, auctions] = asked.movements();
      expect(asked.movements()).toHaveLength(2);
      expect(recent).toMatchObject({
        courseId: first.courseId,
        resources: ['COINS', 'LIVES'],
        page: 0,
        size: 20,
      });
      expect(auctions).toMatchObject({
        types: ['AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT'],
        page: 0,
        size: 5,
      });
      expect(daysAgo(recent.from)).toBeGreaterThan(85);
      expect(daysAgo(recent.from)).toBeLessThan(95);
    });

    it('moves the requested window when the period changes', async () => {
      const { asked, harness } = await open('/accounting/movements');

      harness.fixture.debugElement
        .queryAll(By.directive(GenericSelect))[1]
        .triggerEventHandler('valueChange', '1');
      harness.detectChanges();

      expect(daysAgo(asked.movements()[0]?.from)).toBeGreaterThan(27);
      expect(daysAgo(asked.movements()[0]?.from)).toBeLessThan(32);
    });

    it('brings the wallet back to three months after another period in the full list', async () => {
      const { asked, harness, host } = await open('/accounting/movements');

      pickPeriod(host, '1');
      harness.detectChanges();
      await harness.navigateByUrl('/accounting');

      expect(daysAgo(asked.movements()[0]?.from)).toBeGreaterThan(85);
      expect(daysAgo(asked.movements()[0]?.from)).toBeLessThan(95);
    });

    it('brings the wallet back to three months after an unfinished custom range', async () => {
      const { asked, harness, host } = await open('/accounting/movements');

      pickPeriod(host, 'custom');
      harness.detectChanges();
      expect(asked.movements()).toEqual([]);
      await harness.navigateByUrl('/accounting');

      expect(asked.movements()[0]?.courseId).toBe(first.courseId);
      expect(daysAgo(asked.movements()[0]?.from)).toBeGreaterThan(85);
    });

    /** Picks a period through the native select of the movements list, as the student does. */
    const pickPeriod = (host: HTMLElement, value: string): void => {
      const select = host.querySelectorAll<HTMLSelectElement>('app-wallet-movements select')[1];
      select.value = value;
      select.dispatchEvent(new Event('change'));
    };
    /** Types a day into the "from" (0) or "to" (1) date input of the movements list. */
    const typeDay = (host: HTMLElement, index: number, value: string): void => {
      const input = host.querySelectorAll<HTMLInputElement>(
        'app-wallet-movements input[type="date"]',
      )[index];
      input.value = value;
      input.dispatchEvent(new Event('input'));
    };
    const notice = (host: HTMLElement): string =>
      host.querySelector('app-wallet-movements .notice')?.textContent ?? '';

    it('opens the custom range with "to" on today, so only "from" is left to pick', async () => {
      const { asked, harness, host } = await open('/accounting/movements');

      pickPeriod(host, 'custom');
      harness.detectChanges();
      const days = Array.from(
        host.querySelectorAll<HTMLInputElement>('app-wallet-movements input[type="date"]'),
      ).map(input => input.value);
      expect(days).toEqual(['', todayDateValue()]);
      expect(asked.movements()).toEqual([]);

      typeDay(host, 0, todayDateValue());
      harness.detectChanges();
      const tomorrow = new Date();
      tomorrow.setHours(0, 0, 0, 0);
      tomorrow.setDate(tomorrow.getDate() + 1);
      expect(asked.movements()[0]?.to).toBe(tomorrow.toISOString());
      expect(notice(host)).toBe('');
    });

    it('keeps the "to" day the student picked when the platform settings change', async () => {
      const settings = createSystemSettingsStub();
      const { harness, host } = await open('/accounting/movements', { settings });
      pickPeriod(host, 'custom');
      harness.detectChanges();
      typeDay(host, 1, '2026-10-01');
      harness.detectChanges();

      settings.settings.update(current => ({ ...current, timeZone: 'Europe/Madrid' }));
      harness.detectChanges();

      const to = host.querySelectorAll<HTMLInputElement>(
        'app-wallet-movements input[type="date"]',
      )[1];
      expect(to.value).toBe('2026-10-01');
    });

    it('asks the list and the totals for the custom range once both days are picked', async () => {
      const { asked, harness, host } = await open('/accounting/movements');

      pickPeriod(host, 'custom');
      harness.detectChanges();
      expect(asked.movements()).toEqual([]);
      expect(asked.summary()).toBeUndefined();
      expect(notice(host)).toContain('Elegí las dos fechas');

      typeDay(host, 0, '2026-09-01');
      typeDay(host, 1, '2026-09-30');
      harness.detectChanges();

      const range = {
        courseId: first.courseId,
        from: new Date(2026, 8, 1).toISOString(),
        to: new Date(2026, 9, 1).toISOString(),
      };
      expect(asked.movements()).toEqual([{ ...range, direction: 'all', page: 0, size: 20 }]);
      expect(asked.summary()).toEqual(range);
      expect(notice(host)).toBe('');
    });

    it('asks for nothing while the custom range is inverted', async () => {
      const { asked, harness, host } = await open('/accounting/movements');

      pickPeriod(host, 'custom');
      harness.detectChanges();
      typeDay(host, 0, '2026-10-02');
      typeDay(host, 1, '2026-10-01');
      harness.detectChanges();

      expect(asked.movements()).toEqual([]);
      expect(notice(host)).toContain('anterior o igual');
    });

    it('asks for nothing while the year of a day is still being typed', async () => {
      const { asked, harness, host } = await open('/accounting/movements');

      pickPeriod(host, 'custom');
      harness.detectChanges();
      typeDay(host, 0, '0002-01-01');
      typeDay(host, 1, '2026-09-30');
      harness.detectChanges();

      expect(asked.movements()).toEqual([]);
      expect(notice(host)).toContain('Elegí las dos fechas');
    });

    it('asks for nothing when the range ends after today', async () => {
      const { asked, harness, host } = await open('/accounting/movements');
      const tomorrow = new Date();
      tomorrow.setDate(tomorrow.getDate() + 1);
      const day = (date: Date): string =>
        [
          date.getFullYear(),
          String(date.getMonth() + 1).padStart(2, '0'),
          String(date.getDate()).padStart(2, '0'),
        ].join('-');

      pickPeriod(host, 'custom');
      harness.detectChanges();
      typeDay(host, 0, '2026-09-01');
      typeDay(host, 1, day(tomorrow));
      harness.detectChanges();

      expect(asked.movements()).toEqual([]);
      expect(notice(host)).toContain('posterior a hoy');
    });

    it('reloads the page open from the retry of a failed movements request', async () => {
      const { host, reloaded } = await open('/accounting/movements', {
        movementsState: { error: true },
      });
      const movements = host.querySelector<HTMLElement>('app-wallet-movements')!;

      expect(movements.textContent).toContain('No pudimos cargar tus movimientos');
      button(movements, 'Reintentar')?.click();

      expect(reloaded).toHaveBeenCalledTimes(1);
    });
  });

  describe('challenge titles', () => {
    /** A ledger the test answers by hand: loading until `answer`, cleared again by `ask`. */
    interface DrivenLedger<T> {
      ref: HttpResourceRef<T | undefined>;
      answer(page: T): void;
      /** A new query: like `httpResource`, the value clears while it loads. */
      ask(): void;
    }
    const drivenLedger = <T>(): DrivenLedger<T> => {
      const value = signal<T | undefined>(undefined);
      const loading = signal(true);
      return {
        ref: {
          value,
          isLoading: loading,
          error: () => undefined,
          hasValue: () => value() !== undefined,
          reload: vi.fn<() => void>(),
        } as unknown as HttpResourceRef<T | undefined>,
        answer: (page: T): void => {
          value.set(page);
          loading.set(false);
        },
        ask: (): void => {
          value.set(undefined);
          loading.set(true);
        },
      };
    };

    const isAttempts = (request: { url: string }): boolean =>
      request.url.endsWith('/engine-challenge/attempts/me');
    /** Coins won in a challenge: the ledger keeps Motor's attempt id. */
    const challengeCoin = (id: string, attemptId: string): BackendCoinsMovement => ({
      ...coin(id),
      sourceReferenceId: attemptId,
    });
    const attemptsPage = (attemptId: string, title: string): object => ({
      content: [{ title, detail: { attemptId } }],
      page: 0,
      size: 48,
      totalElements: 1,
      totalPages: 1,
    });
    // Not `whenStable`: a request left pending on purpose would keep the app from being stable.
    const settle = async (harness: RouterTestingHarness): Promise<void> => {
      TestBed.tick();
      await new Promise(resolve => setTimeout(resolve));
      harness.detectChanges();
    };

    it('asks Motor once the movements answered, and never cancels it while they reload', async () => {
      const ledger = drivenLedger<OwnPage>();
      const { harness, host } = await open('/accounting/movements', {
        driven: ledger.ref,
        httpTesting: true,
      });
      const http = TestBed.inject(HttpTestingController);
      await settle(harness);
      http.expectNone(isAttempts);

      ledger.answer(movementsPage(ownRows([challengeCoin('m-1', 'att-1')]), 1));
      await settle(harness);
      const request = http.expectOne(isAttempts);

      // Another page or period: the movements clear and read again while the attempts are in flight.
      ledger.ask();
      await settle(harness);
      ledger.answer(movementsPage(ownRows([challengeCoin('m-1', 'att-1')]), 1));
      await settle(harness);

      expect(request.cancelled).toBe(false);
      http.expectNone(isAttempts);

      request.flush(attemptsPage('att-1', 'Quiz de SQL'));
      await settle(harness);

      expect(host.querySelector('app-wallet-movements')?.textContent).toContain('Quiz de SQL');
      http.verify();
    });

    it('asks Motor nothing when no movement comes from a challenge', async () => {
      const ledger = drivenLedger<OwnPage>();
      const { harness } = await open('/accounting/movements', {
        driven: ledger.ref,
        httpTesting: true,
      });
      const http = TestBed.inject(HttpTestingController);

      ledger.answer(movementsPage(ownRows([coin('m-1')]), 1));
      await settle(harness);

      http.expectNone(isAttempts);
      http.verify();
    });

    it('asks Motor once again when the student leaves the page and comes back', async () => {
      const ledger = drivenLedger<OwnPage>();
      const { harness } = await open('/accounting/movements', {
        driven: ledger.ref,
        httpTesting: true,
      });
      const http = TestBed.inject(HttpTestingController);
      ledger.answer(movementsPage(ownRows([challengeCoin('m-1', 'att-1')]), 1));
      await settle(harness);
      http.expectOne(isAttempts).flush(attemptsPage('att-1', 'Quiz de SQL'));
      await settle(harness);

      // Leaving destroys the page and its read; coming back builds a new one.
      await harness.navigateByUrl('/elsewhere');
      await harness.navigateByUrl('/accounting/movements', AccountingPageComponent);
      await settle(harness);

      const again = http.expectOne(isAttempts);
      expect(again.cancelled).toBe(false);
      again.flush(attemptsPage('att-1', 'Quiz de SQL'));
      http.verify();
    });
  });

  // The AI credits are LLM's: the wallet only shows the figure it reports (tpi-llm#531).
  describe('AI credits of LLM', () => {
    it('reads them for the course on screen and links the cell to its "Mis créditos de IA"', async () => {
      const [course] = COURSES_FIXTURE;
      const { host, asked } = await open(`/accounting?course=${course.courseId}`, {
        aiCredits: '37400',
      });

      expect(asked.aiCredits()).toBe(course.courseId);
      const cell = host.querySelector('app-economy-stats .res.ai');
      expect(cell?.textContent).toContain('37.400');
      expect(cell?.querySelector('a')?.getAttribute('href')).toBe(
        `/courses/${course.courseId}/my-ai-credits`,
      );
    });

    it('caps a huge figure at "999.999+", reading the text, with the whole one for screen readers', async () => {
      const { host } = await open('/accounting', { aiCredits: '1234567.5' });
      const figure = host.querySelector('app-economy-stats .res.ai app-shown-figure');

      expect(figure?.querySelector('[aria-hidden="true"]')?.textContent).toBe('999.999+');
      expect(figure?.querySelector('.tpi-sr-only')?.textContent).toContain('1.234.567');
      expect(figure?.getAttribute('title')).toContain('1.234.567');
    });

    it('writes the figure whole under the cap', async () => {
      const { host } = await open('/accounting', { aiCredits: '999999' });
      const figure = host.querySelector('app-economy-stats .res.ai app-shown-figure');

      expect(figure?.textContent?.trim()).toBe('999.999');
      expect(figure?.hasAttribute('title')).toBe(false);
    });

    it('leaves the cell out when LLM gives no figure', async () => {
      const { host } = await open('/accounting');

      expect(host.querySelector('app-economy-stats')).not.toBeNull();
      expect(host.querySelector('app-economy-stats .res.ai')).toBeNull();
    });

    for (const url of ['/accounting/movements', '/accounting/inventory']) {
      it(`never asks LLM outside the wallet (${url})`, async () => {
        const { asked } = await open(url, { aiCredits: '37400' });

        expect(asked.aiCredits()).toBeUndefined();
      });
    }
  });

  // The two cards of the wallet keep their last read of the course while they read again.
  describe('the latest movements, kept between visits', () => {
    const [first, second] = COURSES_FIXTURE;
    /** Movements the test answers by hand, with a failure it can set. */
    const drivenMovements = (): {
      ref: HttpResourceRef<OwnPage | undefined>;
      answer(page: OwnPage): void;
      ask(): void;
      fail(): void;
    } => {
      const value = signal<OwnPage | undefined>(undefined);
      const loading = signal(true);
      const error = signal<Error | undefined>(undefined);
      return {
        ref: {
          value,
          isLoading: loading,
          error,
          hasValue: () => value() !== undefined,
          reload: vi.fn<() => void>(),
        } as unknown as HttpResourceRef<OwnPage | undefined>,
        answer: (page: OwnPage): void => {
          value.set(page);
          loading.set(false);
        },
        ask: (): void => {
          value.set(undefined);
          loading.set(true);
        },
        fail: (): void => {
          value.set(undefined);
          loading.set(false);
          error.set(new Error('Accounting is down'));
        },
      };
    };
    const settle = async (harness: RouterTestingHarness): Promise<void> => {
      TestBed.tick();
      await new Promise(resolve => setTimeout(resolve));
      harness.detectChanges();
    };
    const skeleton = (host: HTMLElement): Element | null => host.querySelector('.recent-state');

    it('shows no skeleton when the student comes back to the wallet, only the last rows', async () => {
      const ledger = drivenMovements();
      const { harness, host } = await open(`/accounting?course=${first.courseId}`, {
        driven: ledger.ref,
      });
      ledger.answer(movementsPage(ownRows([coin('a')]), 1));
      await settle(harness);
      expect(host.querySelectorAll('.recent-row').length).toBeGreaterThan(0);

      await harness.navigateByUrl(`/accounting/movements?course=${first.courseId}`);
      ledger.ask();
      await harness.navigateByUrl(`/accounting?course=${first.courseId}`);
      await settle(harness);

      expect(skeleton(host)).toBeNull();
      expect(host.querySelectorAll('.recent-row').length).toBeGreaterThan(0);
    });

    it('drops the rows of the former course when the student changes course', async () => {
      const ledger = drivenMovements();
      const { harness, host } = await open(`/accounting?course=${first.courseId}`, {
        driven: ledger.ref,
      });
      ledger.answer(movementsPage(ownRows([coin('a')]), 1));
      await settle(harness);

      ledger.ask();
      await harness.navigateByUrl(`/accounting?course=${second.courseId}`);
      await settle(harness);

      expect(skeleton(host)).not.toBeNull();
      expect(host.querySelectorAll('.recent-row').length).toBe(0);
    });

    it('shows the error, not the kept rows, when the new read fails', async () => {
      const ledger = drivenMovements();
      const { harness, host } = await open(`/accounting?course=${first.courseId}`, {
        driven: ledger.ref,
      });
      ledger.answer(movementsPage(ownRows([coin('a')]), 1));
      await settle(harness);

      ledger.fail();
      await settle(harness);

      expect(host.querySelectorAll('.recent-row').length).toBe(0);
      expect(host.textContent).toContain('Reintentar');
    });
  });
});
