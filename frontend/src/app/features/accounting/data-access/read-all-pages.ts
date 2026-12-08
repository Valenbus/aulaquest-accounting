import { Observable, from, map, mergeMap, of, switchMap, toArray } from 'rxjs';

/**
 * Most pages a single read asks for. With the largest page size the backends accept (100) it
 * covers 1000 rows, far more than a student produces in a period; the cap only keeps a runaway
 * ledger from firing an unbounded number of requests.
 */
export const MAX_PAGES_PER_READ = 10;

/** The part of a page envelope that paging needs; each backend keeps its counters elsewhere. */
export interface PagedContent {
  content: unknown[];
}

/**
 * Reads page 0, which tells how many pages exist, and then every other page up to `maxPages`.
 * The remaining pages are requested in parallel: once the first answer gives the total they do
 * not depend on each other, so waiting for one before asking the next would only be slower.
 * `concurrency` caps how many are in flight at once, for a read of many pages; unset, all go.
 *
 * Emits ONE page shaped like the first one, with the content of all pages in order and the
 * totals untouched. A consumer comparing `totalElements` with `content.length` therefore sees
 * a cut ledger only when the cap stopped the read. If any page fails the whole read fails:
 * partial data is never shown as complete.
 *
 * `pagesOf` says how many pages the first answer reports (the counters sit in the root of the
 * Accounting envelopes and under `page` in Mercado's); a missing count reads as a single page.
 * `merge` builds the answer from the first page and the merged rows, so the emitted envelope
 * does not claim the size or page count of one request.
 *
 * The pages are read at slightly different moments, and the backends page by offset, so a row
 * created in between shifts the rest and the last row of one page shows up again as the first of
 * the next. `keyOf` identifies a row and the repeats are dropped (the first one wins), so totals
 * never count a row twice. The row pushed past the last page is then missing, which leaves
 * `content.length` below `totalElements`: the screen reads it as a cut ledger, never as complete.
 */
export function readAllPages<P extends PagedContent>(
  fetchPage: (page: number) => Observable<P>,
  keyOf: (row: P['content'][number]) => string | number,
  pagesOf: (first: P) => number | undefined,
  merge: (first: P, content: P['content']) => P,
  maxPages: number = MAX_PAGES_PER_READ,
  concurrency: number = Number.POSITIVE_INFINITY,
): Observable<P> {
  return fetchPage(0).pipe(
    switchMap(first => {
      const pages = Math.min(pagesOf(first) ?? 1, maxPages);
      if (pages <= 1) return of(first);
      const rest = Array.from({ length: pages - 1 }, (_, index) => index + 1);
      return from(rest).pipe(
        mergeMap(index => fetchPage(index).pipe(map(page => ({ index, page }))), concurrency),
        toArray(),
        map(answers => {
          // They answer in any order: the rows keep the order of the pages.
          const others = answers.sort((a, b) => a.index - b.index).map(({ page }) => page);
          return merge(
            first,
            withoutRepeats(
              [first, ...others].flatMap(page => page.content),
              keyOf,
            ),
          );
        }),
      );
    }),
  );
}

/** The rows without the repeats of a key, keeping the first appearance and the order. */
function withoutRepeats<R>(rows: R[], keyOf: (row: R) => string | number): R[] {
  const seen = new Set<string | number>();
  return rows.filter(row => {
    const key = keyOf(row);
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}
