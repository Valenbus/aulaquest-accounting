import { HttpResourceRef } from '@angular/common/http';
import { Injectable, Signal, computed, effect, inject } from '@angular/core';

import { AuthService } from '../../../core/auth/auth.service';
import { LoggerService } from '../../../core/logger/logger.service';
import { AccountingApiService } from './accounting-http/accounting-api.service';
import { toCourseAccounting, unknownScopes } from './accounting-http/accounting-mapper';
import type {
  BackendEquipSelectionItem,
  BackendEquipmentRow,
  BackendItemStatus,
} from './accounting-http/backend-accounting.dto';
import { CourseAccounting, CourseRef } from './accounting.models';
import { offeredCourses } from './course-http/course-cohort-mapper';
import {
  BackendMyCohortsPage,
  CourseCohortsApiService,
} from './course-http/course-cohorts-api.service';
import { StudentProgressService } from '../../dashboard/data-access/student-progress.service';

/** Value of a resource, or `undefined` while it has none (idle, loading or failed). */
function valueOf<T>(resource: HttpResourceRef<T | undefined>): T | undefined {
  return resource.hasValue() ? resource.value() : undefined;
}

/**
 * Accounting of the course the page shows, read with `httpResource`. `value` is set only
 * once Course listed the cohort and Accounting answered both the account and inventory;
 * nothing is ever assumed in their place. A failed Roadmap call does not block it: the course is
 * marked `xpUnavailable` instead.
 */
export interface CourseAccountingRef {
  readonly value: Signal<CourseAccounting | undefined>;
  readonly isLoading: Signal<boolean>;
  /** Error of the cohorts, account or inventory requests, the sources needed to show the course. */
  readonly error: Signal<unknown>;
  /** Account and inventory errors only; a Course cohorts error is logged by the course list. */
  readonly accountingError: Signal<unknown>;
  /** True after the cohorts resolve when the requested course is not among the offered ones. */
  readonly noCourse: Signal<boolean>;
  reload(): void;
  /**
   * Marks as EQUIPPED, in its row, exactly the instances Accounting says are equipped now, and
   * the rest that were as AVAILABLE, without asking again: only what changed is drawn again.
   */
  applyEquipped(equipped: readonly BackendEquipSelectionItem[]): void;
  /** Asks for the inventory again, keeping what is shown until it answers. */
  reloadItems(): void;
}

/** What `withEquipped` needs of an instance. */
interface EquippableInstance {
  itemInstanceId: string;
  status: BackendItemStatus;
  equippedRow?: BackendEquipmentRow | null;
}

/**
 * The instances in their state after an equipment change: the listed ones become EQUIPPED in
 * their row (an equipped one may move to another row) and an EQUIPPED one left out goes back
 * to AVAILABLE without a row. Reserved and consumed ones stay.
 */
export function withEquipped<T extends EquippableInstance>(
  items: readonly T[],
  equipped: readonly BackendEquipSelectionItem[],
): T[] {
  const rows = new Map(equipped.map(item => [item.itemInstanceId, item.row]));
  return items.map(item => {
    const row = rows.get(item.itemInstanceId);
    if (row && (item.status === 'AVAILABLE' || item.status === 'EQUIPPED')) {
      return item.status === 'EQUIPPED' && item.equippedRow === row
        ? item
        : { ...item, status: 'EQUIPPED', equippedRow: row };
    }
    if (item.status === 'EQUIPPED' && !row) {
      return { ...item, status: 'AVAILABLE', equippedRow: null };
    }
    return item;
  });
}

/**
 * Data access of the economy page: the courses of the signed-in student, from Course (the same
 * cohorts and names as the course list), and the accounting of one of them, from Accounting and
 * Roadmap. When a service fails its error is exposed, never replaced by sample data.
 */
@Injectable({ providedIn: 'root' })
export class CourseAccountingService {
  private readonly api = inject(AccountingApiService);
  /** Level and XP of the student: Roadmap owns the PAR-09 curve, the front never computes it. */
  private readonly roadmap = inject(StudentProgressService);
  private readonly cohortsApi = inject(CourseCohortsApiService);
  private readonly auth = inject(AuthService);
  private readonly logger = inject(LoggerService);

  /** Signed-in student; `undefined` while nobody is, which skips every request. */
  private readonly studentId = computed(() => this.auth.currentUser()?.id);

  /** Roadmap answers student progress only to an enrolled student. */
  private readonly isStudent = computed(
    () => (this.auth.currentUser()?.role ?? '').toUpperCase() === 'STUDENT',
  );

  /**
   * Cohorts of the signed-in student, the same list the course list reads. Shared: a reload or
   * loading transition is visible to every course ref.
   */
  readonly cohorts: HttpResourceRef<BackendMyCohortsPage | undefined> =
    this.cohortsApi.myCohortsResource(() => this.studentId() !== undefined);

  /** Courses the page offers (the active cohorts), in Course order; empty while not read. */
  readonly courses = computed<CourseRef[]>(() =>
    offeredCourses(valueOf(this.cohorts)?.content ?? []),
  );

  /**
   * Accounting of the course `courseId` names, refetched whenever it changes. Must be
   * called in an injection context (a field initializer of the page).
   */
  courseAccounting(courseId: () => string | undefined): CourseAccountingRef {
    const course = computed(() => this.courses().find(c => c.courseId === courseId()));
    const ref = computed(() => {
      const id = course()?.courseId;
      const studentId = this.studentId();
      return id && studentId ? { courseId: id, studentId } : undefined;
    });
    const account = this.api.myAccountResource(() => ref()?.courseId);
    const items = this.api.ownedItemsResource(() => ref()?.courseId);
    // The level endpoint takes the student from the gateway identity, so only a STUDENT reads it.
    const xp = this.roadmap.ownLevelResource(() =>
      this.isStudent() ? ref()?.courseId : undefined,
    );

    // Accounting stores the scope as a closed set, so a value outside it is a contract change:
    // the mapper leaves those items out and this reports which scopes, never who owns them.
    effect(() => {
      const inventory = valueOf(items);
      const scopes = inventory ? unknownScopes(inventory.items) : [];
      if (scopes.length > 0) {
        this.logger.warn('Accounting sent item scopes this screen does not know; items left out', {
          scopes,
        });
      }
    });

    const value = computed((): CourseAccounting | undefined => {
      const current = course();
      const state = valueOf(account);
      const inventory = valueOf(items);
      if (!current || !state || !inventory || xp.isLoading()) {
        return undefined;
      }
      return toCourseAccounting(current, state, inventory.items, valueOf(xp) ?? null);
    });
    const accountingError = computed(() => account.error() ?? items.error());
    const error = computed(() => this.cohorts.error() ?? accountingError());
    return {
      value,
      // Include the cohort lookup: until it resolves, the course-scoped requests are idle.
      isLoading: computed(
        () =>
          this.cohorts.isLoading() || account.isLoading() || items.isLoading() || xp.isLoading(),
      ),
      error,
      accountingError,
      noCourse: computed(
        () =>
          Boolean(courseId()) &&
          this.cohorts.hasValue() &&
          !this.cohorts.isLoading() &&
          !this.cohorts.error() &&
          !course(),
      ),
      reload: (): void => {
        // If Course failed, retry it first; the account resources start from its resolved course.
        if (!this.cohorts.hasValue()) {
          this.cohorts.reload();
          return;
        }
        account.reload();
        items.reload();
        xp.reload();
      },
      applyEquipped: (equipped): void => {
        if (!items.hasValue()) return;
        items.value.update(inventory =>
          inventory ? { ...inventory, items: withEquipped(inventory.items, equipped) } : inventory,
        );
      },
      reloadItems: (): void => {
        items.reload();
      },
    };
  }
}
