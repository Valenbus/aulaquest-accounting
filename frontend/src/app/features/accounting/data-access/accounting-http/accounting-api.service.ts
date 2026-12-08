import { HttpContext, HttpResourceRef, HttpResourceRequest } from '@angular/common/http';
import { Injectable, ResourceRef, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';

import { Observable } from 'rxjs';

import { HttpGenericService } from '../../../../core/http/http-generic.service';
import { SKIP_ERROR_TOAST } from '../../../../core/interceptors/auth.interceptor';
import type { MovementDirection } from '../accounting-movements';
import { readAllPages } from '../read-all-pages';
import { ACCOUNTING_ENDPOINTS } from './accounting-endpoints';
import {
  BackendAccountState,
  BackendCoinsMovement,
  BackendEquipSelection,
  BackendEquipSelectionItem,
  BackendEquipSelectionRequest,
  BackendHistoryPage,
  BackendInventory,
  BackendItemHistoryEntry,
  BackendItemMovement,
  BackendItemStatus,
  BackendLivesMovement,
  BackendOwnMovement,
  BackendStudentEconomySummary,
} from './backend-accounting.dto';

/** States of an item the student still has: what the inventory of the economy asks for. */
const OWNED_STATUSES: readonly BackendItemStatus[] = ['AVAILABLE', 'EQUIPPED', 'RESERVED'];

/** Largest page of movements Accounting takes. */
export const MOVEMENTS_PAGE_SIZE = 100;

/** Zero-based page and page size; unset values are left to the backend defaults. */
export interface AccountingPageQuery {
  /** Zero-based page number. */
  page?: number;
  /** Page size; the backend caps it. */
  size?: number;
}

/** Page and optional time window of a movements history query. */
export interface AccountingHistoryQuery extends AccountingPageQuery {
  courseId: string;
  /** Inclusive lower bound, ISO-8601 with zone. */
  from?: string;
  /** Exclusive upper bound, ISO-8601 with zone. */
  to?: string;
}

/** Window and filters of the own movements; a page counts whole transactions. */
export interface OwnMovementsQuery extends AccountingHistoryQuery {
  /** Ledgers, any of them; unset is the three. */
  resources?: readonly BackendOwnMovement['resource'][];
  /** Movement types, any of them; unset is every one. */
  types?: readonly string[];
  /** Side of the net coins of a transaction; unset is both. */
  direction?: MovementDirection;
}

/** One student account: accounts are per student and course. */
export interface AccountingStudentRef {
  courseId: string;
  studentId: string;
}

/** Movements history of an explicit student (ADMIN). */
export interface AccountingStudentHistoryQuery extends AccountingHistoryQuery {
  studentId: string;
}

/** Item history of an explicit student (ADMIN); it takes no time window. */
export interface AccountingStudentItemsHistoryQuery
  extends AccountingStudentRef, AccountingPageQuery {}

/**
 * HTTP access to the Accounting microservice.
 *
 * Every read is scoped to one course. `my*` methods act on the authenticated student
 * (taken by the backend from the gateway identity); `student*` methods take an explicit
 * student and are meant for staff views, with the role each endpoint documents.
 *
 * The `*Resource` factories wrap `httpResource` (the ones that read several pages, `rxResource`)
 * and must be called in an injection context (field initializer or constructor); returning
 * `undefined` from the request function skips the call.
 *
 * Every call carries `SKIP_ERROR_TOAST`: the screens explain an Accounting failure by its
 * `code` (`toAccountingLoadError`), so the global toast would repeat it with the backend
 * `detail` once Accounting answers `application/problem+json` (`type: about:blank`).
 */
@Injectable({ providedIn: 'root' })
export class AccountingApiService {
  private readonly http = inject(HttpGenericService);

  // --- Authenticated student (STUDENT) ---

  /** Own balance and lives in a course. */
  getMyAccount(courseId: string): Observable<BackendAccountState> {
    return this.http.get<BackendAccountState>(ACCOUNTING_ENDPOINTS.myAccount(courseId), {
      context: quietContext(),
    });
  }

  /** Own item instances in a course, in any state. */
  getMyItems(courseId: string): Observable<BackendInventory> {
    return this.http.get<BackendInventory>(ACCOUNTING_ENDPOINTS.myItems(courseId), {
      context: quietContext(),
    });
  }

  /**
   * Replaces the own equipment selection in a course. `items` is the complete selection, each
   * instance with its row: what is listed ends up EQUIPPED in that row and what is equipped and
   * not listed is unequipped, so repeating the same call changes nothing.
   */
  replaceMyEquipment(
    courseId: string,
    items: readonly BackendEquipSelectionItem[],
  ): Observable<BackendEquipSelection> {
    return this.http.put<BackendEquipSelection, BackendEquipSelectionRequest>(
      ACCOUNTING_ENDPOINTS.myEquippedItems(courseId),
      { items: items.map(({ itemInstanceId, row }) => ({ itemInstanceId, row })) },
      { context: quietContext() },
    );
  }

  /** Signal-based query of the own balance and lives in a course. */
  myAccountResource(
    courseId: () => string | undefined,
  ): HttpResourceRef<BackendAccountState | undefined> {
    return this.query(courseId, id => ACCOUNTING_ENDPOINTS.myAccount(id));
  }

  /**
   * Signal-based query of the own items the student still has. Only for an inventory: the summary
   * of an attempt and the store need the consumed ones too, and read `myItemsResource`.
   */
  ownedItemsResource(
    courseId: () => string | undefined,
  ): HttpResourceRef<BackendInventory | undefined> {
    return this.query(courseId, id => ({
      url: ACCOUNTING_ENDPOINTS.myItems(id),
      params: { status: OWNED_STATUSES },
    }));
  }

  /** Signal-based query of the own inventory in a course, in any state. */
  myItemsResource(
    courseId: () => string | undefined,
  ): HttpResourceRef<BackendInventory | undefined> {
    return this.query(courseId, id => ACCOUNTING_ENDPOINTS.myItems(id));
  }

  /** One page of the own movements of coins, lives and items, by whole transactions. */
  myMovementsResource(
    query: () => OwnMovementsQuery | undefined,
  ): HttpResourceRef<BackendHistoryPage<BackendOwnMovement> | undefined> {
    return this.query(query, q => ({
      url: ACCOUNTING_ENDPOINTS.myMovements(q.courseId),
      params: ownMovementsParams(q),
    }));
  }

  /**
   * Every page of the own movements of a query, up to `MAX_PAGES_PER_READ`: only for what
   * Accounting cannot filter, the XP of Roadmap and the search by translated title. `totalPages`
   * still says when the cap cut it.
   */
  allMyMovementsResource(
    query: () => OwnMovementsQuery | undefined,
  ): ResourceRef<BackendHistoryPage<BackendOwnMovement> | undefined> {
    return rxResource({
      params: query,
      stream: ({ params }) =>
        readAllPages(
          page =>
            this.http.get<BackendHistoryPage<BackendOwnMovement>>(
              ACCOUNTING_ENDPOINTS.myMovements(params.courseId),
              {
                params: ownMovementsParams({ ...params, page, size: MOVEMENTS_PAGE_SIZE }),
                context: quietContext(),
              },
            ),
          row => `${row.resource}-${(row.coins ?? row.lives ?? row.item)?.id ?? ''}`,
          first => first.totalPages,
          (first, content) => ({ ...first, content }),
        ),
    });
  }

  /** Own totals of a window: a page of movements cannot add them up. */
  myEconomySummaryResource(
    query: () => AccountingHistoryQuery | undefined,
  ): HttpResourceRef<BackendStudentEconomySummary | undefined> {
    return this.query(query, q => ({
      url: ACCOUNTING_ENDPOINTS.myEconomySummary(q.courseId),
      params: historyParams(q),
    }));
  }

  /**
   * Every page of the own item movements, up to `MAX_PAGES_PER_READ`, as one merged page, for the
   * review of an attempt; `totalElements` still tells when the cap cut it.
   */
  myItemsMovementsResource(
    query: () => AccountingHistoryQuery | undefined,
  ): ResourceRef<BackendHistoryPage<BackendItemMovement> | undefined> {
    return this.allPagesQuery(query, q => ACCOUNTING_ENDPOINTS.myItemsMovements(q.courseId));
  }

  // --- Explicit student (staff) ---

  /** ADMIN, PROFESSOR: balance and lives of a student in a course. */
  studentAccountResource(
    ref: () => AccountingStudentRef | undefined,
  ): HttpResourceRef<BackendAccountState | undefined> {
    return this.query(ref, r => ACCOUNTING_ENDPOINTS.studentAccount(r.courseId, r.studentId));
  }

  /** ADMIN: item instances of a student in a course, in any state. */
  studentItemsResource(
    ref: () => AccountingStudentRef | undefined,
  ): HttpResourceRef<BackendInventory | undefined> {
    return this.query(ref, r => ACCOUNTING_ENDPOINTS.studentItems(r.courseId, r.studentId));
  }

  /** ADMIN: every item instance of a student, with its order and consuming challenge. */
  studentItemsHistoryResource(
    query: () => AccountingStudentItemsHistoryQuery | undefined,
  ): HttpResourceRef<BackendHistoryPage<BackendItemHistoryEntry> | undefined> {
    return this.query(query, q => ({
      url: ACCOUNTING_ENDPOINTS.studentItemsHistory(q.courseId, q.studentId),
      params: pageParams(q),
    }));
  }

  /** ADMIN: coins movements of a student, newest first. */
  studentCoinsMovementsResource(
    query: () => AccountingStudentHistoryQuery | undefined,
  ): HttpResourceRef<BackendHistoryPage<BackendCoinsMovement> | undefined> {
    return this.query(query, q => ({
      url: ACCOUNTING_ENDPOINTS.studentCoinsMovements(q.courseId, q.studentId),
      params: historyParams(q),
    }));
  }

  /** ADMIN: lives movements of a student, newest first. */
  studentLivesMovementsResource(
    query: () => AccountingStudentHistoryQuery | undefined,
  ): HttpResourceRef<BackendHistoryPage<BackendLivesMovement> | undefined> {
    return this.query(query, q => ({
      url: ACCOUNTING_ENDPOINTS.studentLivesMovements(q.courseId, q.studentId),
      params: historyParams(q),
    }));
  }

  /**
   * Resource over every page of a movements history: it skips the call while `query` returns
   * `undefined`, reads again when the query changes and fails as a whole if any page fails.
   */
  private allPagesQuery<T extends { id: string }>(
    query: () => AccountingHistoryQuery | undefined,
    toUrl: (query: AccountingHistoryQuery) => string,
  ): ResourceRef<BackendHistoryPage<T> | undefined> {
    return rxResource({
      params: query,
      stream: ({ params }) =>
        readAllPages(
          page =>
            this.http.get<BackendHistoryPage<T>>(toUrl(params), {
              params: historyParams({ ...params, page }),
              context: quietContext(),
            }),
          row => row.id,
          first => first.totalPages,
          // One page now holds every row read: its size and page count say so, `totalElements`
          // keeps the real count so `content.length < totalElements` still flags a cut ledger.
          (first, content) => ({ ...first, content, size: content.length, totalPages: 1 }),
        ),
    });
  }

  /** `httpResource` that skips the call while `input` returns `undefined`. */
  private query<T, I>(
    input: () => I | undefined,
    toRequest: (value: I) => string | HttpResourceRequest,
  ): HttpResourceRef<T | undefined> {
    return this.http.resource<T>(() => {
      const value = input();
      if (value === undefined) return undefined;
      const request = toRequest(value);
      return {
        ...(typeof request === 'string' ? { url: request } : request),
        context: quietContext(),
      };
    });
  }
}

/**
 * Context of an Accounting call: no global error toast, the screen shows the failure. A new one
 * per request, because the interceptor writes its retry mark into the context it receives.
 */
function quietContext(): HttpContext {
  return new HttpContext().set(SKIP_ERROR_TOAST, true);
}

/** Query string of a paged request; unset values are left to the backend defaults. */
export function pageParams(query: AccountingPageQuery): Record<string, number> {
  const params: Record<string, number> = {};
  if (query.page !== undefined) params['page'] = query.page;
  if (query.size !== undefined) params['size'] = query.size;
  return params;
}

/** Query string of the own movements: the history one, the filters and whole transactions. */
function ownMovementsParams(
  query: OwnMovementsQuery,
): Record<string, string | number | readonly string[]> {
  const { resources, types, direction } = query;
  return {
    ...historyParams(query),
    group: 'transaction',
    ...(resources?.length ? { resource: resources } : {}),
    ...(types?.length ? { movement_type: types } : {}),
    ...(direction && direction !== 'all' ? { direction } : {}),
  };
}

/** Query string of a movements history request, including its optional time window. */
export function historyParams(query: AccountingHistoryQuery): Record<string, string | number> {
  const params: Record<string, string | number> = { ...pageParams(query) };
  if (query.from) params['from'] = query.from;
  if (query.to) params['to'] = query.to;
  return params;
}
