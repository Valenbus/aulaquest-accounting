import { HttpContext, HttpResourceRef } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';

import { HttpGenericService } from '../../../../core/http/http-generic.service';
import { PaginatedResponse } from '../../../../core/models/api-response.model';
import { SKIP_ERROR_TOAST } from '../../../../core/interceptors/auth.interceptor';

/**
 * One XP movement of the student (`GET .../students/me/xp-history`, Roadmap #349). Append-only:
 * a correction of a grade is a new row with the delta, never an edit of the original.
 */
export interface BackendXpMovement {
  /** Attempt of Motor the XP came from; null in rows recorded before it was kept. */
  idAttempt: string | null;
  /** Challenge of the attempt: the fixed id of the challenge, not of the attempt. */
  challengeId: string | null;
  /** Node the XP was earned at; null when the challenge is not in the roadmap any more. */
  nodeId: string | null;
  sectionId: string | null;
  roadmapId: string | null;
  /**
   * XP of this movement, signed: a correction that lowers the grade is negative. Roadmap
   * guarantees by a database check that a negative row always has `resultRevision > 1`.
   */
  xp: number;
  /** False for the XP of a roadmap with its own scope: it does not add to the course total. */
  countedInCourse: boolean;
  /** 1 for the closing of the attempt, higher for each correction of its grade. */
  resultRevision: number | null;
  previousResultRevision: number | null;
  /** True when the attempt repeated an already-passed node, which grants no XP. */
  postPassRepeat: boolean;
  /** Status of the attempt, as Motor closed it (`APPROVED`, `DISAPPROVE`). */
  status: string | null;
  attemptNumber: number | null;
  /** Grade of Motor in its own scale; null when the attempt was not graded. */
  score: number | null;
  maxScore: number | null;
  requiredMinimumsMet: boolean | null;
  /**
   * Where the XP came from (tpi-roadmap#484): `CHALLENGE` or `MARKET_CHEST`, the prize of a
   * Mercado chest (DEC-033). Absent from a Roadmap deployed before it, where every row is a
   * challenge's.
   */
  sourceType?: XpSourceType | null;
  /** Id of the origin outside Roadmap: the Mercado `order_id` of a chest prize. */
  referenceId?: string | null;
  /**
   * Part of `xp` that is a daily goal or streak bonus (tpi-roadmap#518), signed like `xp`: a
   * breakdown, never an amount on top. Absent from a Roadmap deployed before it, and 0 when Motor
   * reported no bonus.
   */
  bonusXp?: number | null;
  recordedAt: string;
}

/** Origin of an XP movement (Roadmap `XpSourceType`). */
export type XpSourceType = 'CHALLENGE' | 'MARKET_CHEST';

/** Page of XP movements: Roadmap wraps a `Page` in the same envelope the platform uses. */
export type BackendXpHistoryPage = PaginatedResponse<BackendXpMovement>;

/** Zero-based page of XP movements of one course. */
export interface XpHistoryQuery {
  courseId: string;
  page?: number;
  /** Page size; Roadmap caps it at 200 and clamps anything larger. */
  size?: number;
}

/**
 * Path of the XP history of the signed-in student, relative to `environment.apiUrl` (gateway
 * prefix `/api/roadmap`, without a version segment). It takes the student from the gateway
 * identity, so it only answers a STUDENT. The level is read by `StudentProgressService`.
 */
export const roadmapXpHistoryEndpoint = (courseId: string): string =>
  `/roadmap/courses/${encodeURIComponent(courseId)}/students/me/xp-history`;

/**
 * XP movements of the signed-in student, from the Roadmap microservice (Tema 10), which owns XP.
 * Accounting does not handle XP: this feature only reads it to list it beside the coins and the
 * lives. A failure is quiet (`SKIP_ERROR_TOAST`): the wallet keeps working with the two ledgers,
 * and the movements list shows the coins and the lives without XP rows.
 */
@Injectable({ providedIn: 'root' })
export class RoadmapXpApiService {
  private readonly http = inject(HttpGenericService);

  /**
   * Signal-based query of the own XP movements, newest first. Roadmap pages them and takes no
   * time window, so the screen narrows them to its period itself. Must be called in an
   * injection context.
   */
  myXpHistoryResource(
    query: () => XpHistoryQuery | undefined,
  ): HttpResourceRef<BackendXpHistoryPage | undefined> {
    return this.http.resource<BackendXpHistoryPage>(() => {
      const value = query();
      if (!value) {
        return undefined;
      }
      const params: Record<string, number> = {};
      if (value.page !== undefined) {
        params['page'] = value.page;
      }
      if (value.size !== undefined) {
        params['size'] = value.size;
      }
      return {
        url: roadmapXpHistoryEndpoint(value.courseId),
        params,
        context: new HttpContext().set(SKIP_ERROR_TOAST, true),
      };
    });
  }
}
