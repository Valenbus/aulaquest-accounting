import { ApplicationRef, ResourceRef, signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';

import { SKIP_ERROR_TOAST } from '../../../core/interceptors/auth.interceptor';
import {
  CHALLENGE_ATTEMPTS_PAGE_SIZE,
  MovementChallengeService,
  toChallengeTitles,
} from './movement-challenge';
import type { BackendChallengeAttempt, BackendChallengeAttemptsPage } from './movement-challenge';
import { MAX_PAGES_PER_READ } from './read-all-pages';

const attempt = (attemptId: string, title: string | null): BackendChallengeAttempt => ({
  title,
  detail: { attemptId },
});

const pageOf = (
  content: BackendChallengeAttempt[],
  totalPages: number,
): BackendChallengeAttemptsPage => ({
  content,
  page: 0,
  size: CHALLENGE_ATTEMPTS_PAGE_SIZE,
  totalElements: totalPages * CHALLENGE_ATTEMPTS_PAGE_SIZE,
  totalPages,
});

describe('toChallengeTitles', () => {
  it('maps the attempt id (lower case) to the trimmed title', () => {
    const titles = toChallengeTitles([attempt('ABC-1', '  Quiz de SQL ')]);

    expect(titles.get('abc-1')).toBe('Quiz de SQL');
  });

  it('leaves out the attempts with a null or blank title', () => {
    const titles = toChallengeTitles([attempt('a', null), attempt('b', '   '), attempt('c', 'X')]);

    expect([...titles.keys()]).toEqual(['c']);
  });
});

describe('MovementChallengeService', () => {
  const isAttempts = (r: { url: string }): boolean =>
    r.url.endsWith('/engine-challenge/attempts/me');

  const setup = (
    enabled: () => boolean = () => true,
  ): {
    http: HttpTestingController;
    attempts: ResourceRef<BackendChallengeAttemptsPage | undefined>;
  } => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    const http = TestBed.inject(HttpTestingController);
    const attempts = TestBed.runInInjectionContext(() =>
      TestBed.inject(MovementChallengeService).attemptsResource(enabled),
    );
    TestBed.tick();
    return { http, attempts };
  };

  it('asks nothing while there is no challenge movement', () => {
    const wanted = signal(false);
    const { http } = setup(() => wanted());

    http.expectNone(() => true);

    wanted.set(true);
    TestBed.tick();
    const request = http.expectOne(isAttempts);
    expect(request.request.params.get('size')).toBe(String(CHALLENGE_ATTEMPTS_PAGE_SIZE));
    expect(request.request.context.get(SKIP_ERROR_TOAST)).toBe(true);
    request.flush(pageOf([], 1));
  });

  it('reads every page and merges the attempts', async () => {
    const { http, attempts } = setup();

    http.expectOne(isAttempts).flush(pageOf([attempt('a', 'Uno')], 3));
    const later = http.match(isAttempts);
    expect(later.map(r => r.request.params.get('page'))).toEqual(['1', '2']);
    later[0].flush(pageOf([attempt('b', 'Dos')], 3));
    later[1].flush(pageOf([attempt('c', 'Tres')], 3));
    await TestBed.inject(ApplicationRef).whenStable();

    expect(attempts.value()?.content.map(a => a.detail.attemptId)).toEqual(['a', 'b', 'c']);
    http.verify();
  });

  it('stops at the cap of pages', async () => {
    const { http, attempts } = setup();

    http.expectOne(isAttempts).flush(pageOf([attempt('first', 'Uno')], 40));
    const later = http.match(isAttempts);
    expect(later).toHaveLength(MAX_PAGES_PER_READ - 1);
    later.forEach((r, i) => r.flush(pageOf([attempt(`p${i}`, 'X')], 40)));
    await TestBed.inject(ApplicationRef).whenStable();

    expect(attempts.value()?.content).toHaveLength(MAX_PAGES_PER_READ);
    http.verify();
  });

  it('answers an empty page when the request fails, instead of an error', async () => {
    const { http, attempts } = setup();

    http.expectOne(isAttempts).flush({}, { status: 500, statusText: 'Server Error' });
    await TestBed.inject(ApplicationRef).whenStable();

    expect(attempts.error()).toBeUndefined();
    expect(attempts.value()?.content).toEqual([]);
    http.verify();
  });
});
