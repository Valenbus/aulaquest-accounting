import { Observable, Subject, firstValueFrom, of } from 'rxjs';
import { describe, expect, it } from 'vitest';

import { readAllPages } from './read-all-pages';

interface Page {
  content: number[];
  totalPages: number;
}

describe('readAllPages', () => {
  it('keeps at most `concurrency` pages in flight, and the rows in page order', async () => {
    const pending = new Map<number, Subject<Page>>();
    let inFlight = 0;
    let most = 0;
    const fetchPage = (page: number): Observable<Page> => {
      if (page === 0) return of({ content: [0], totalPages: 6 });
      const answer = new Subject<Page>();
      pending.set(page, answer);
      inFlight++;
      most = Math.max(most, inFlight);
      return new Observable<Page>(subscriber => answer.subscribe(subscriber));
    };
    const read = firstValueFrom(
      readAllPages(
        fetchPage,
        row => row,
        first => first.totalPages,
        (first, content) => ({ ...first, content }),
        10,
        2,
      ),
    );
    // Answer the pages in reverse order of arrival, as a slow server could.
    for (let round = 0; round < 5; round++) {
      await Promise.resolve();
      const page = Math.max(...pending.keys());
      const answer = pending.get(page)!;
      pending.delete(page);
      inFlight--;
      answer.next({ content: [page], totalPages: 6 });
      answer.complete();
    }
    expect(most).toBe(2);
    expect((await read).content).toEqual([0, 1, 2, 3, 4, 5]);
  });
});
