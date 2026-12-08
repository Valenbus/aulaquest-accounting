import { HttpErrorResponse } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';

import { Observable, catchError, forkJoin, map, of, switchMap, tap } from 'rxjs';

import { AuthService } from '../../../core/auth/auth.service';
import { skipErrorToast } from '../../../core/http';
import { LoggerService } from '../../../core/logger/logger.service';
import { AccountingApiService } from './accounting-http/accounting-api.service';
import { BackendAccountState } from './accounting-http/backend-accounting.dto';
import { CourseBalance, CourseRef, UserAccounting } from './accounting.models';
import { offeredCourses } from './course-http/course-cohort-mapper';
import { CourseCohortsApiService } from './course-http/course-cohorts-api.service';
import { pendingCohortIds } from './course-http/course-enrollment-status';
import { CourseEnrollmentsApiService } from './course-http/course-enrollments-api.service';

/**
 * Balances of the signed-in student across all of their courses, shared with Mercado
 * (`courseBalance`) and with the readers that need every course at once (course stats, student
 * progress, harbor, cohort layout, shop). The economy page reads one course at a time through
 * `CourseAccountingService` instead.
 *
 * The courses come from Course (`/course-cohorts/me`, the active cohorts, named as the course
 * list names them) and each balance from Accounting `/me`. Course also lists the cohorts the
 * student only asked to join, so `/enrollments/me` tells which ones are still pending: those are
 * left out before any account is read, because Accounting answers 403 for them.
 * Nothing is ever invented: when Course fails the resource is in error, and a course whose
 * account cannot be read is left out, so its balance reads as unavailable. Idle while
 * nobody is signed in; fetched again when the signed-in user changes.
 *
 * ponytail: one `rxResource` over N `/me` calls, since a single `httpResource` cannot span
 * them. `myAccountResource` reads one course, so it cannot replace this for the readers that
 * need all the courses together.
 */
@Injectable({ providedIn: 'root' })
export class AccountingService {
  private readonly api = inject(AccountingApiService);
  private readonly cohorts = inject(CourseCohortsApiService);
  private readonly enrollments = inject(CourseEnrollmentsApiService);
  private readonly auth = inject(AuthService);
  private readonly logger = inject(LoggerService);

  /** Balances of the current user across all of their courses. */
  readonly userAccounting = rxResource<UserAccounting, string | undefined>({
    params: () => {
      const user = this.auth.currentUser();
      return user && (user.role ?? '').toLowerCase() === 'student' ? user.id : undefined;
    },
    stream: ({ params: userId }) => this.loadUserAccounting(userId),
  });

  /** Pending courses of the last read, tagged with the user they belong to. */
  private readonly pendingRead = signal<
    { readonly userId: string; readonly ids: ReadonlySet<string> } | undefined
  >(undefined);

  /**
   * Offered courses whose enrollment still waits for approval, known as soon as Course answers the
   * cohorts and the enrollments: before the accounts are read, so a screen can start its own
   * per-course reads without waiting for the slowest account. `undefined` until the first read of
   * the signed-in user gets that far; a later refresh keeps the known set meanwhile.
   */
  readonly pendingCourseIds = computed<ReadonlySet<string> | undefined>(() => {
    const read = this.pendingRead();
    return read && read.userId === this.auth.currentUser()?.id ? read.ids : undefined;
  });

  /**
   * Reads the balances again when they are already known or their last read failed.
   *
   * The resource only refetches when the signed-in user changes, so a screen that is mounted again
   * after playing (the course list, the course overview) would keep the lives it read before, and
   * a failed read would never be retried. On a first mount there is nothing to refresh: the
   * resource loads on its own.
   */
  refresh(): void {
    const hasResult = this.userAccounting.hasValue() || this.userAccounting.error() !== undefined;
    if (hasResult && !this.userAccounting.isLoading()) {
      this.userAccounting.reload();
    }
  }

  /**
   * Writes one course's fresh `/me` account into the balances, so their readers (the course
   * header, harbor) follow a screen that reads that account often without a full reload.
   * Skipped while the balances load: that read brings them all anyway.
   */
  applyAccount(courseId: string, account: BackendAccountState): void {
    if (!this.userAccounting.hasValue() || this.userAccounting.isLoading()) return;
    this.userAccounting.value.update(current => ({
      ...current,
      courses: current.courses.map(course =>
        course.courseId === courseId ? { ...course, ...balanceOf(account) } : course,
      ),
    }));
  }

  private loadUserAccounting(userId: string): Observable<UserAccounting> {
    return forkJoin({
      offered: this.cohorts.getMyCohorts().pipe(map(offeredCourses)),
      pending: this.loadPendingCohortIds(),
    }).pipe(
      // Split once, so the early pending set and `UserAccounting.pendingCourseIds` cannot differ.
      map(({ offered, pending }) => ({
        courses: offered.filter(course => !pending.has(course.courseId)),
        pendingCourseIds: offered
          .filter(course => pending.has(course.courseId))
          .map(course => course.courseId),
      })),
      tap(({ pendingCourseIds }) =>
        this.pendingRead.set({ userId, ids: new Set(pendingCourseIds) }),
      ),
      switchMap(({ courses, pendingCourseIds }) => {
        return courses.length === 0
          ? of<UserAccounting>({ userId, courses: [], failedCourseIds: [], pendingCourseIds })
          : forkJoin(courses.map(course => this.loadBalance(course))).pipe(
              map(balances => ({
                userId,
                courses: balances.filter(b => b !== null),
                // The answers keep the order of the courses asked.
                failedCourseIds: courses
                  .filter((_, index) => balances[index] === null)
                  .map(course => course.courseId),
                pendingCourseIds,
              })),
            );
      }),
    );
  }

  /**
   * Cohorts whose enrollment still waits for approval. When Course cannot tell, none is taken as
   * pending: the validated courses must keep loading, at the cost of the 403 of a pending one.
   */
  private loadPendingCohortIds(): Observable<Set<string>> {
    // error-toast-exempt: without the enrollments every course is read as before.
    return this.enrollments.getMyEnrollments(skipErrorToast()).pipe(
      map(pendingCohortIds),
      catchError((error: unknown) => {
        const status = error instanceof HttpErrorResponse ? error.status : undefined;
        this.logger.warn('Enrollments unavailable, no course taken as pending', { status });
        return of(new Set<string>());
      }),
    );
  }

  /** Balance of one offered course; `null`, leaving the course out, when it fails. */
  private loadBalance({ courseId, courseName }: CourseRef): Observable<CourseBalance | null> {
    return this.api.getMyAccount(courseId).pipe(
      map(account => ({ courseId, courseName, ...balanceOf(account) })),
      catchError((error: unknown) => {
        const status = error instanceof HttpErrorResponse ? error.status : undefined;
        this.logger.warn('Accounting account unavailable, course left out', { courseId, status });
        return of(null);
      }),
    );
  }
}

/** The part of a course balance one `/me` account carries. */
function balanceOf(account: BackendAccountState): Omit<CourseBalance, 'courseId' | 'courseName'> {
  return {
    coins: account.availableBalance,
    lives: account.currentLives,
    maxLives: account.maxLives,
    // Always set, so an account without it never keeps a previous course's stale count.
    reservedLives: account.reservedLives ?? 0,
  };
}
