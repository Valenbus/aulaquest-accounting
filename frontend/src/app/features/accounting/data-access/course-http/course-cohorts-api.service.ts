import { HttpContext, HttpResourceRef } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';

import { Observable, map } from 'rxjs';

import { HttpGenericService } from '../../../../core/http/http-generic.service';
import { SKIP_ERROR_TOAST } from '../../../../core/interceptors/auth.interceptor';

/**
 * One cohort of the authenticated user (`GET /course/course-cohorts/me`), with the fields read
 * here. `id` is the `courseId` Accounting and Roadmap use. Students get `settings` too, where the
 * cohort keeps its own name.
 */
export interface BackendMyCohort {
  id: string;
  courseBaseName: string;
  /** e.g. `ACTIVE`, `ARCHIVED`. */
  status: string;
  /** ISO date (`yyyy-MM-dd`). */
  startDate: string;
  /** ISO date (`yyyy-MM-dd`). */
  endDate: string;
  settings?: Record<string, unknown> | null;
}

/** Page of the own cohorts; only its content is read. */
export interface BackendMyCohortsPage {
  content: BackendMyCohort[];
}

/**
 * One page is enough: a student is enrolled in a handful of cohorts, far below 100. A cohort left
 * out of it is not offered, as it would not be in the course list either.
 */
export const MY_COHORTS_ENDPOINT = '/course/course-cohorts/me?page=0&size=100';

/**
 * Reads the courses of the authenticated student from Course (Tema 02): the same source the
 * course list and the dashboard use, so every screen offers the same courses with the same
 * names. Calls carry `SKIP_ERROR_TOAST`: each screen explains a failure on its own.
 */
@Injectable({ providedIn: 'root' })
export class CourseCohortsApiService {
  private readonly http = inject(HttpGenericService);

  /** Cohorts of the authenticated student, whatever their status. */
  getMyCohorts(): Observable<BackendMyCohort[]> {
    return this.http
      .get<BackendMyCohortsPage>(MY_COHORTS_ENDPOINT, { context: quietContext() })
      .pipe(map(page => page.content ?? []));
  }

  /**
   * Signal-based query of the own cohorts; skips the call while `enabled` is false (nobody
   * signed in). Must be called in an injection context.
   */
  myCohortsResource(enabled: () => boolean): HttpResourceRef<BackendMyCohortsPage | undefined> {
    return this.http.resource<BackendMyCohortsPage>(() =>
      enabled() ? { url: MY_COHORTS_ENDPOINT, context: quietContext() } : undefined,
    );
  }
}

/** A new context per request, because the interceptor writes its retry mark into it. */
function quietContext(): HttpContext {
  return new HttpContext().set(SKIP_ERROR_TOAST, true);
}
