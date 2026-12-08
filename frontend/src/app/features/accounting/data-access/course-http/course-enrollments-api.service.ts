import { HttpContext, HttpResourceRef } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';

import { Observable, forkJoin, map, of, switchMap } from 'rxjs';

import { skipErrorToast } from '../../../../core/http';
import { HttpGenericService } from '../../../../core/http/http-generic.service';

/**
 * One active enrollment of the authenticated student (`GET /course/enrollments/me`).
 * `cohortId` is the `courseId` Accounting and Roadmap use. Course returns the array
 * as-is, without the `ApiResponse<T>` envelope.
 */
export interface BackendCourseEnrollment {
  enrollmentId: string;
  cohortId: string;
  courseBaseName: string;
  courseBaseDescription: string | null;
  /** e.g. `ACTIVE`. */
  cohortStatus: string;
  /** ISO date (`yyyy-MM-dd`). */
  startDate: string;
  /** ISO date (`yyyy-MM-dd`). */
  endDate: string;
  enrollmentStatus: string;
  enrolledDatetime: string;
}

/** Paginated enrollments response from Course (`GET /course/enrollments/me`). */
export interface BackendCourseEnrollmentsPage {
  content: BackendCourseEnrollment[];
  page?: number;
  size?: number;
  totalElements?: number;
  totalPages?: number;
  total_elements?: number;
  total_pages?: number;
}

/**
 * Enrollments path of the Course microservice, relative to `environment.apiUrl`
 * (gateway prefix `/api/course`, without a version segment).
 */
export const MY_ENROLLMENTS_ENDPOINT = '/course/enrollments/me';

const PAGE_SIZE_ALL = 100;
/** Maximum number of pages traversed concurrently to prevent unbounded memory usage. */
const MAX_PAGES = 50;

/**
 * Reads the courses of the authenticated student from Course (Tema 02). STUDENT only;
 * the student comes from the session, so it takes no identifier.
 */
@Injectable({ providedIn: 'root' })
export class CourseEnrollmentsApiService {
  private readonly http = inject(HttpGenericService);

  /**
   * Active enrollments of the authenticated student, with the course name.
   * Traverses all available pages concurrently (up to a safety cap of 50 pages / 5,000 enrollments)
   * when the backend answers with a paginated envelope.
   */
  getMyEnrollments(context?: HttpContext): Observable<BackendCourseEnrollment[]> {
    const fetchPage = (
      page: number,
    ): Observable<BackendCourseEnrollmentsPage | BackendCourseEnrollment[]> =>
      this.http.get<BackendCourseEnrollmentsPage | BackendCourseEnrollment[]>(
        MY_ENROLLMENTS_ENDPOINT,
        {
          params: { page, size: PAGE_SIZE_ALL },
          ...(context ? { context } : {}),
        },
      );

    return fetchPage(0).pipe(
      switchMap(
        (
          first: BackendCourseEnrollmentsPage | BackendCourseEnrollment[],
        ): Observable<BackendCourseEnrollment[]> => {
          if (Array.isArray(first)) {
            return of(first);
          }
          const total = first.totalPages ?? first.total_pages ?? 1;
          if (total <= 1) {
            return of(first.content ?? []);
          }
          const pagesToFetch = Math.min(total, MAX_PAGES);
          const rest = Array.from({ length: pagesToFetch - 1 }, (_, index) => fetchPage(index + 1));
          return forkJoin(rest).pipe(
            map((others): BackendCourseEnrollment[] =>
              [first, ...others].flatMap((p): BackendCourseEnrollment[] =>
                Array.isArray(p) ? p : (p.content ?? []),
              ),
            ),
          );
        },
      ),
    );
  }

  /**
   * Signal-based query of the active enrollments; skips the call while `enabled` is false
   * (nobody signed in). Must be called in an injection context. Quiet on failure: the
   * economy screens show their own load error with a retry.
   *
   * Note: Requests only the first page (up to 100 enrollments). If the complete multi-page
   * history is required, use {@link getMyEnrollments} instead.
   */
  myEnrollmentsResource(
    enabled: () => boolean,
  ): HttpResourceRef<BackendCourseEnrollment[] | undefined> {
    return this.http.resource<BackendCourseEnrollment[]>(
      () =>
        enabled()
          ? {
              url: MY_ENROLLMENTS_ENDPOINT,
              params: { page: 0, size: PAGE_SIZE_ALL },
              context: skipErrorToast(),
            }
          : undefined,
      {
        parse: (response: unknown) =>
          Array.isArray(response)
            ? (response as BackendCourseEnrollment[])
            : ((response as BackendCourseEnrollmentsPage | undefined)?.content ?? []),
      },
    );
  }
}
