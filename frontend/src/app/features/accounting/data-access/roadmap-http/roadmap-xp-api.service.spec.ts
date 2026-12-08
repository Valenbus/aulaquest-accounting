import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { RoadmapXpApiService } from './roadmap-xp-api.service';
import type { XpHistoryQuery } from './roadmap-xp-api.service';

describe('RoadmapXpApiService', () => {
  let api: RoadmapXpApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(), provideHttpClientTesting()],
    });
    api = TestBed.inject(RoadmapXpApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('asks for the own XP history only once the course is known, with page and size', async () => {
    const query = signal<XpHistoryQuery | undefined>(undefined);
    const resource = TestBed.runInInjectionContext(() => api.myXpHistoryResource(query));

    TestBed.tick();
    http.expectNone(() => true);

    query.set({ courseId: 'c-1', page: 1, size: 200 });
    TestBed.tick();
    const request = http.expectOne(
      req => req.url === '/api/roadmap/courses/c-1/students/me/xp-history',
    );

    expect(request.request.params.get('page')).toBe('1');
    expect(request.request.params.get('size')).toBe('200');

    request.flush({
      data: [
        { idAttempt: 'a-1', xp: 50, countedInCourse: true, recordedAt: '2026-10-14T18:23:11Z' },
      ],
      pagination: { page: 1, pageSize: 200, totalItems: 37, totalPages: 1 },
      success: true,
      timestamp: '2026-10-27T12:00:00Z',
    });
    await new Promise(resolve => setTimeout(resolve));
    TestBed.tick();

    expect(resource.value()?.data[0].xp).toBe(50);
    expect(resource.value()?.pagination.totalItems).toBe(37);
  });

  it('leaves page and size to Roadmap when the query does not set them', () => {
    const query = signal<XpHistoryQuery | undefined>({ courseId: 'c-1' });
    TestBed.runInInjectionContext(() => api.myXpHistoryResource(query));

    TestBed.tick();
    const request = http.expectOne(
      req => req.url === '/api/roadmap/courses/c-1/students/me/xp-history',
    );

    expect(request.request.params.keys()).toEqual([]);
    request.flush({
      data: [],
      pagination: { page: 0, pageSize: 20, totalItems: 0, totalPages: 0 },
      success: true,
      timestamp: '2026-10-27T12:00:00Z',
    });
  });
});
