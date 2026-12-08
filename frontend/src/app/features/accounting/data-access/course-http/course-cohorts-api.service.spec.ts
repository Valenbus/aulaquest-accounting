import { HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { firstValueFrom } from 'rxjs';

import { SKIP_ERROR_TOAST } from '../../../../core/interceptors/auth.interceptor';
import { caseConverterInterceptor } from '../../../../core/interceptors/case-converter.interceptor';

import { offeredCourses } from './course-cohort-mapper';
import { CourseCohortsApiService } from './course-cohorts-api.service';

const COHORTS_URL = '/api/course/course-cohorts/me?page=0&size=100';

/** The cohorts of the student seen on the mesh (2026-10-28), as Course sends them. */
const WIRE = {
  content: [
    {
      id: '865d70ba-e2e5-44d0-9f13-95e1bc70c65a',
      course_base_name: 'Arquitectura de Sistemas Operativos',
      status: 'ACTIVE',
      start_date: '2026-10-26',
      end_date: '2027-02-26',
      settings: { display_name: 'Programacion 5', modality: 'VIRTUAL' },
    },
    {
      id: '7c3246c8-830e-4e59-8ca5-6ddde770ab17',
      course_base_name: 'Ejemplo ACCOUNTING',
      status: 'ACTIVE',
      start_date: '2026-10-20',
      end_date: '2026-12-23',
      settings: { display_name: 'ACCOUNTING-2026' },
    },
  ],
  page: 0,
  size: 100,
  total_elements: 2,
  total_pages: 1,
};

describe('CourseCohortsApiService', () => {
  let api: CourseCohortsApiService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      // The real interceptor, so the spec proves the snake_case wire reads as camelCase.
      providers: [
        provideHttpClient(withInterceptors([caseConverterInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    api = TestBed.inject(CourseCohortsApiService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('reads the cohorts of the student without a global error toast', async () => {
    const cohorts = firstValueFrom(api.getMyCohorts());

    const request = http.expectOne(COHORTS_URL);
    expect(request.request.context.get(SKIP_ERROR_TOAST)).toBe(true);
    request.flush(WIRE);

    expect(offeredCourses(await cohorts).map(c => [c.courseId, c.courseName])).toEqual([
      ['865d70ba-e2e5-44d0-9f13-95e1bc70c65a', 'Programacion 5'],
      ['7c3246c8-830e-4e59-8ca5-6ddde770ab17', 'ACCOUNTING-2026'],
    ]);
  });

  it('names two cohorts of one subject with the same dates after their own names', async () => {
    // As Course sent them to a student on the mesh (2026-10-31): one subject, same dates.
    const accounting = (id: string, displayName: string): Record<string, unknown> => ({
      course_base_name: 'Accounting',
      end_date: '2027-02-28',
      id,
      invitation_code: null,
      professor_role: null,
      settings: { display_name: displayName, modality: 'VIRTUAL', visibility: 'PUBLIC' },
      start_date: '2026-10-31',
      status: 'ACTIVE',
    });
    const cohorts = firstValueFrom(api.getMyCohorts());

    http.expectOne(COHORTS_URL).flush({
      content: [
        accounting('67fdba2e-6797-49a7-b804-92798c45a29c', 'ACC 2'),
        accounting('b453bf09-e45b-4051-9626-2c42bd16f644', 'ACC 1'),
      ],
      page: 0,
      size: 100,
      total_elements: 2,
      total_pages: 1,
    });

    expect(offeredCourses(await cohorts).map(c => [c.courseId, c.courseName])).toEqual([
      ['67fdba2e-6797-49a7-b804-92798c45a29c', 'ACC 2'],
      ['b453bf09-e45b-4051-9626-2c42bd16f644', 'ACC 1'],
    ]);
  });

  it('fails when Course fails, so each screen explains it', async () => {
    const cohorts = firstValueFrom(api.getMyCohorts());

    http.expectOne(COHORTS_URL).flush(null, { status: 503, statusText: 'Unavailable' });

    const failure = await cohorts.then(
      () => undefined,
      (error: unknown) => error,
    );
    expect((failure as HttpErrorResponse).status).toBe(503);
  });

  it('queries the cohorts only once someone is signed in, without a global error toast', async () => {
    const enabled = signal(false);
    const cohorts = TestBed.runInInjectionContext(() => api.myCohortsResource(enabled));

    TestBed.tick();
    http.expectNone(() => true);

    enabled.set(true);
    TestBed.tick();
    const request = http.expectOne(COHORTS_URL);
    expect(request.request.context.get(SKIP_ERROR_TOAST)).toBe(true);
    request.flush(WIRE);
    await new Promise(resolve => setTimeout(resolve));
    TestBed.tick();

    const first = cohorts.value()?.content[0];
    expect(first?.courseBaseName).toBe('Arquitectura de Sistemas Operativos');
    expect(first?.startDate).toBe('2026-10-26');
    expect(first?.settings?.['displayName']).toBe('Programacion 5');
  });
});
