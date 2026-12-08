import { HttpResourceRef } from '@angular/common/http';
import { Injectable, ResourceRef, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';

import { Observable, catchError, forkJoin, from, map, mergeMap, of, scan, startWith } from 'rxjs';

import { API } from '../../../core/config/api.config';
import { HttpGenericService, skipErrorToast } from '../../../core/http';
import type { PublicProfile } from '../../../core/models/auth.model';
import {
  COHORT_PARTICIPANTS_ENDPOINT,
  CohortParticipantPageResponse,
  getParticipantDisplayName,
} from '../../courses/data-access/cohort-participant.models';
import { MOVEMENTS_PAGE_SIZE } from './accounting-http/accounting-api.service';
import { ACCOUNTING_ENDPOINTS } from './accounting-http/accounting-endpoints';
import type {
  BackendHistoryPage,
  BackendStudentEconomySummary,
} from './accounting-http/backend-accounting.dto';
import {
  COURSE_BALANCES_PAGE_SIZE,
  type CoinGrantPolicy,
  type CoinGrantRequest,
  type CoinGrantResponse,
  type CourseBalance,
  type DraftAccounts,
} from './coin-adjustment';
import { readAllPages } from './read-all-pages';
import {
  BackendSale,
  BackendStaffMovement,
  EconomyWindow,
  MAX_STUDENT_IDS,
  MovementFilter,
  SalesWindow,
  StaffEconomySummary,
  StaffStudent,
  withoutIds,
} from './staff-economy';
import {
  OPEN_AMOUNT_RANGE,
  coinsParams,
  typeParams,
  type AmountRange,
  type MovementDirection,
} from './staff-filters';

const ROSTER_PAGE_SIZE = 100;
/** Profiles asked for at once while reading the legajos: never a burst on Users. */
const LEGAJO_READ_CONCURRENCY = 4;
/**
 * Most pages read for one whole list: 2000 transactions. Only a filter the server cannot apply
 * (a purchase against a chest, which only Mercado tells apart) and the export read every page; a
 * longer period is cut.
 */
export const MAX_MOVEMENT_PAGES = 20;
/** Pages in flight at once while reading them all: the list waits a little, the server is spared. */
export const READ_CONCURRENCY = 4;
const SALES_PAGE_SIZE = 100;

/** What the movements table is asking for. */
export interface StaffMovementsQuery {
  courseId: string;
  window: EconomyWindow;
  /** Types picked, any of them; none is every type. */
  types: readonly MovementFilter[];
  /** Side of the net coins of a transaction; unset is both. */
  direction?: MovementDirection;
  /** Bounds of the absolute net coins of a transaction; unset is open. */
  range?: AmountRange;
  /** Students found by the search; unset does not filter. */
  studentIds?: readonly string[];
  /**
   * Zero-based page of transactions, of `size` each, paged by the server. Unset reads every page
   * of the period at once, up to {@link MAX_MOVEMENT_PAGES}.
   */
  page?: number;
  /** Transactions per page, with `page`; at most {@link MOVEMENTS_PAGE_SIZE}. */
  size?: number;
}

/**
 * Movements of whole transactions, newest first: the parts of each come together.
 * `totalElements` and `totalPages` count transactions.
 */
export interface StaffMovementsRead extends BackendHistoryPage<BackendStaffMovement> {
  /** One page of the server (the query had `page`), not every page of the period. */
  paged: boolean;
  /** A read of every page stopped at {@link MAX_MOVEMENT_PAGES}: the period has more. */
  cut: boolean;
}

/** Page of Mercado's sales: its counters sit under `page`. */
interface SalesPage {
  content: BackendSale[];
  page?: { totalPages: number; totalElements?: number };
}

/** The sales of a window, by order reference in lower case, and whether the read was cut. */
export interface SalesRead {
  byOrder: ReadonlyMap<string, BackendSale>;
  /** More sales than a read takes: the chests among the rest read as purchases. */
  cut: boolean;
}

const economy = (courseId: string): string =>
  `/accounting/courses/${encodeURIComponent(courseId)}/economy`;

/**
 * Reads of the staff economy screen. Every call skips the global toast: the screen explains a
 * failure in place, or does without what failed (the item of a purchase).
 */
@Injectable({ providedIn: 'root' })
export class StaffEconomyService {
  private readonly http = inject(HttpGenericService);

  /**
   * Movements of the query by whole transaction (`group=transaction`). With `page`, that page of
   * the server; without it, every page of the period at once, for a filter the server cannot
   * apply (see {@link MAX_MOVEMENT_PAGES}).
   */
  movementsResource(
    query: () => StaffMovementsQuery | undefined,
  ): ResourceRef<StaffMovementsRead | undefined> {
    return rxResource({
      params: query,
      stream: ({ params: q }) => this.movements(q),
    });
  }

  /** The movements of a query once, as {@link movementsResource} reads them: the export. */
  movements(query: StaffMovementsQuery): Observable<StaffMovementsRead> {
    const fetchPage = (
      page: number,
      size: number,
    ): Observable<BackendHistoryPage<BackendStaffMovement>> =>
      this.http.get<BackendHistoryPage<BackendStaffMovement>>(
        `${economy(query.courseId)}/movements`,
        {
          params: {
            group: 'transaction',
            page,
            size,
            ...query.window,
            ...typeParams(query.types),
            ...coinsParams(query.direction ?? 'all', query.range ?? OPEN_AMOUNT_RANGE),
            ...(query.studentIds ? { student_id: query.studentIds } : {}),
          },
          context: skipErrorToast(),
        },
      );
    if (query.page !== undefined) {
      const size = Math.min(query.size ?? MOVEMENTS_PAGE_SIZE, MOVEMENTS_PAGE_SIZE);
      return fetchPage(query.page, size).pipe(map(read => ({ ...read, paged: true, cut: false })));
    }
    return readAllPages(
      page => fetchPage(page, MOVEMENTS_PAGE_SIZE),
      row => `${row.resource}-${(row.coins ?? row.lives ?? row.item)?.id ?? ''}`,
      first => first.totalPages,
      (first, content) => ({ ...first, content, size: content.length }),
      MAX_MOVEMENT_PAGES,
      READ_CONCURRENCY,
    ).pipe(map(read => ({ ...read, paged: false, cut: read.totalPages > MAX_MOVEMENT_PAGES })));
  }

  /** Figures of the course in a window; the items are of today, whatever the window. */
  summaryResource(
    query: () => { courseId: string; window: EconomyWindow } | undefined,
  ): HttpResourceRef<StaffEconomySummary | undefined> {
    return this.http.resource<StaffEconomySummary>(() => {
      const q = query();
      return q
        ? {
            url: `${economy(q.courseId)}/summary`,
            params: { ...q.window },
            context: skipErrorToast(),
          }
        : undefined;
    });
  }

  /** Balance and coins of one student in the whole course, for the panel of their history. */
  studentSummaryResource(
    query: () => { courseId: string; studentId: string } | undefined,
  ): HttpResourceRef<BackendStudentEconomySummary | undefined> {
    return this.http.resource<BackendStudentEconomySummary>(() => {
      const q = query();
      return q
        ? {
            url: ACCOUNTING_ENDPOINTS.studentEconomySummary(q.courseId, q.studentId),
            context: skipErrorToast(),
          }
        : undefined;
    });
  }

  /** Sales of the store since it opened: without a period, Mercado sums the whole course. */
  storeSalesResource(
    courseId: () => string | undefined,
  ): HttpResourceRef<{ totalCoinsSpent: number } | undefined> {
    return this.http.resource<{ totalCoinsSpent: number }>(() => {
      const id = courseId();
      return id
        ? {
            url: `/market/courses/${encodeURIComponent(id)}/sales/summary`,
            context: skipErrorToast(),
          }
        : undefined;
    });
  }

  /**
   * Participants of the course, to name each row and to search them: the students by default;
   * with `role` null, everybody, to name who made a manual adjustment.
   */
  rosterResource(
    courseId: () => string | undefined,
    role: string | null = 'STUDENT',
  ): ResourceRef<StaffStudent[] | undefined> {
    return rxResource({
      params: courseId,
      stream: ({ params: id }) => {
        const url = COHORT_PARTICIPANTS_ENDPOINT.replace('{cohortId}', encodeURIComponent(id));
        return readAllPages(
          page =>
            this.http.get<CohortParticipantPageResponse>(url, {
              params: { ...(role ? { role } : {}), page, size: ROSTER_PAGE_SIZE },
              context: skipErrorToast(),
            }),
          student => student.userId,
          first => first.totalPages,
          (first, content) => ({ ...first, content }),
        ).pipe(
          map(({ content }) =>
            content.map(student => ({
              userId: student.userId,
              name: withoutIds(getParticipantDisplayName(student)),
              studentNumber: withoutIds(student.studentNumber),
            })),
          ),
        );
      },
    });
  }

  /**
   * The legajo of the account of each student, by id, to show it and to search by it. Users gives
   * it to who teaches the cohort, one student per request (tpi-users#274), so the map grows as the
   * answers arrive, a few at a time. A student whose read fails or who has no legajo is left out:
   * the screen keeps what the roster says of them.
   */
  legajosResource(
    query: () => { courseId: string; studentIds: readonly string[] } | undefined,
  ): ResourceRef<ReadonlyMap<string, string> | undefined> {
    return rxResource({
      params: query,
      stream: ({ params: { courseId, studentIds } }) =>
        from(studentIds).pipe(
          mergeMap(
            id =>
              this.http
                .get<PublicProfile>(API.profileInCohort(id, courseId), {
                  context: skipErrorToast(),
                })
                .pipe(
                  map(profile => [id, withoutIds(profile.legajo)] as const),
                  // error-toast-exempt: the legajo is an extra of the roster; without it the student is still found by name
                  catchError(() => of([id, null] as const)),
                ),
            LEGAJO_READ_CONCURRENCY,
          ),
          scan(
            (legajos, [id, legajo]) => (legajo ? new Map(legajos).set(id, legajo) : legajos),
            new Map<string, string>() as ReadonlyMap<string, string>,
          ),
          startWith(new Map<string, string>() as ReadonlyMap<string, string>),
        ),
    });
  }

  /**
   * The sales of a query, read once for the list it names (see {@link sales}): the professor's
   * list reads its period, the panel of a student that student. Idle without a query.
   */
  salesResource(
    query: () => { courseId: string; window: SalesWindow } | undefined,
  ): ResourceRef<SalesRead | undefined> {
    return rxResource({
      params: query,
      stream: ({ params }) => this.sales(params.courseId, params.window),
    });
  }

  /**
   * The sales of the course in a window, by order reference in lower case: what each direct
   * purchase bought and whether it was a chest. A failure is an error of the read: the rows keep
   * the plain title, and the screen says the purchases and chests may be mixed up.
   */
  sales(courseId: string, window: SalesWindow): Observable<SalesRead> {
    const url = `/market/courses/${encodeURIComponent(courseId)}/sales/history`;
    const { studentId, ...days } = window;
    return readAllPages(
      page =>
        this.http.get<SalesPage>(url, {
          params: {
            ...days,
            ...(studentId ? { student_id: studentId } : {}),
            page,
            size: SALES_PAGE_SIZE,
          },
          context: skipErrorToast(),
        }),
      sale => sale.orderRef ?? '',
      first => first.page?.totalPages,
      (first, content) => ({ ...first, content }),
      MAX_MOVEMENT_PAGES,
      READ_CONCURRENCY,
    ).pipe(
      map((page): SalesRead => ({
        byOrder: new Map(
          page.content.flatMap(sale =>
            sale.orderRef
              ? [
                  [
                    sale.orderRef.toLowerCase(),
                    { ...sale, itemName: withoutIds(sale.itemName) },
                  ] as const,
                ]
              : [],
          ),
        ),
        cut: page.content.length < (page.page?.totalElements ?? 0),
      })),
    );
  }

  /**
   * What the signed-in person may adjust on the cohort. A 403 means they cannot: the screen hides
   * the adjustment, so the failure is told by its absence.
   */
  coinGrantPolicyResource(
    courseId: () => string | undefined,
  ): ResourceRef<CoinGrantPolicy | undefined> {
    return rxResource({
      params: courseId,
      stream: ({ params: id }) =>
        // error-toast-exempt: the policy only decides whether the button shows; without it, it hides.
        this.http.get<CoinGrantPolicy>(ACCOUNTING_ENDPOINTS.coinGrantPolicy(id), {
          context: skipErrorToast(),
        }),
    });
  }

  /**
   * Credits or debits coins by hand. `201` the first time, `200` for a retry of the same grant
   * id: both carry the same body. Quiet: the panel tells every failure next to the data the
   * person loaded, so they can fix it and retry.
   */
  grantCoins(courseId: string, request: CoinGrantRequest): Observable<CoinGrantResponse> {
    return this.http.post<CoinGrantResponse, CoinGrantRequest>(
      ACCOUNTING_ENDPOINTS.coinGrants(courseId),
      request,
      { context: skipErrorToast() },
    );
  }

  /**
   * Students with an active account in the cohort: the only ones an adjustment can reach. Every
   * page of `.../accounts/balances`, quiet: the panel says the list could not be read.
   */
  activeAccountsResource(
    courseId: () => string | undefined,
  ): ResourceRef<ReadonlySet<string> | undefined> {
    return rxResource({
      params: courseId,
      stream: ({ params: id }) =>
        readAllPages(
          page =>
            this.http.get<{ content: CourseBalance[]; totalPages?: number }>(
              ACCOUNTING_ENDPOINTS.courseBalances(id),
              {
                params: { page, size: COURSE_BALANCES_PAGE_SIZE, status: 'ACTIVE' },
                context: skipErrorToast(),
              },
            ),
          account => account.studentId,
          first => first.totalPages,
          (first, content) => ({ ...first, content }),
        ).pipe(map(({ content }) => new Set(content.map(account => account.studentId)))),
    });
  }

  /**
   * The accounts of some students of a cohort, active and inactive, in reads of at most
   * `MAX_STUDENT_IDS` students each, so the URL fits the gateway. Quiet: it only adds the detail
   * of a refused adjustment, which is told anyway.
   */
  draftAccounts(courseId: string, studentIds: readonly string[]): Observable<DraftAccounts> {
    const chunks: string[][] = [];
    for (let start = 0; start < studentIds.length; start += MAX_STUDENT_IDS) {
      chunks.push(studentIds.slice(start, start + MAX_STUDENT_IDS));
    }
    const read = (status: 'ACTIVE' | 'INACTIVE'): Observable<CourseBalance[]> =>
      forkJoin(
        chunks.map(ids =>
          this.http
            .get<{ content: CourseBalance[] }>(ACCOUNTING_ENDPOINTS.courseBalances(courseId), {
              params: { size: COURSE_BALANCES_PAGE_SIZE, status, student_id: ids },
              context: skipErrorToast(),
            })
            .pipe(map(page => page.content)),
        ),
      ).pipe(map(pages => pages.flat()));
    return forkJoin({ active: read('ACTIVE'), inactive: read('INACTIVE') }).pipe(
      map(({ active, inactive }) => ({
        active: new Map(active.map(account => [account.studentId, account])),
        inactive: new Set(inactive.map(account => account.studentId)),
      })),
    );
  }
}
