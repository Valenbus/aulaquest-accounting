import { HttpContext } from '@angular/common/http';
import { Injectable, ResourceRef, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';

import { catchError, of } from 'rxjs';

import { HttpGenericService } from '../../../core/http/http-generic.service';
import { SKIP_ERROR_TOAST } from '../../../core/interceptors/auth.interceptor';
import { readAllPages } from './read-all-pages';

/** One attempt of the own history (`GET /engine-challenge/attempts/me`), with the fields read here. */
export interface BackendChallengeAttempt {
  /** Title of the challenge; Motor sends null when it has none. */
  title: string | null;
  detail: {
    /** Motor's attempt id: the `sourceReferenceId` the Accounting ledgers keep for a challenge. */
    attemptId: string;
  };
}

/** Page of the own attempts, counters in the root (after the shared snake_case interceptor). */
export interface BackendChallengeAttemptsPage {
  content: BackendChallengeAttempt[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/** Motor's largest page for the own attempts. */
export const CHALLENGE_ATTEMPTS_PAGE_SIZE = 48;

/**
 * Title of each attempt, by attempt id (lower case). Attempts without a title are left out, so a
 * movement whose attempt is missing and one whose title is null read the same: no title.
 * @param attempts attempts as Motor sends them
 */
export function toChallengeTitles(
  attempts: readonly BackendChallengeAttempt[],
): ReadonlyMap<string, string> {
  const titles = new Map<string, string>();
  for (const attempt of attempts) {
    const title = attempt.title?.trim() ?? '';
    if (title !== '' && attempt.detail?.attemptId) {
      titles.set(attempt.detail.attemptId.toLowerCase(), title);
    }
  }
  return titles;
}

/**
 * Reads the own attempts, so the challenge movements of the wallet can name the challenge. The
 * ledgers keep the attempt id of Motor and no name, and Motor cannot filter its listing by attempt
 * id, so every page is read and mapped. Calls carry `SKIP_ERROR_TOAST` and a failure answers an
 * empty page: without the titles the movements keep the name of their kind, it is not an error
 * the student has to act on.
 */
@Injectable({ providedIn: 'root' })
export class MovementChallengeService {
  private readonly http = inject(HttpGenericService);

  /**
   * Signal-based query of the own attempts; must be called in an injection context. It reads
   * every page up to `MAX_PAGES_PER_READ`: a movement older than the last page read gets no title.
   * @param enabled false skips the call (no challenge movement to name)
   * @returns the attempts resource, merged into one page
   */
  attemptsResource(enabled: () => boolean): ResourceRef<BackendChallengeAttemptsPage | undefined> {
    return rxResource({
      params: () => (enabled() ? true : undefined),
      stream: () =>
        readAllPages(
          page =>
            this.http.get<BackendChallengeAttemptsPage>('/engine-challenge/attempts/me', {
              params: { page, size: CHALLENGE_ATTEMPTS_PAGE_SIZE },
              context: new HttpContext().set(SKIP_ERROR_TOAST, true),
            }),
          attempt => attempt.detail.attemptId,
          first => first.totalPages,
          (first, content) => ({ ...first, content, size: content.length, totalPages: 1 }),
        ).pipe(
          catchError(() =>
            of<BackendChallengeAttemptsPage>({
              content: [],
              page: 0,
              size: 0,
              totalElements: 0,
              totalPages: 0,
            }),
          ),
        ),
    });
  }
}
