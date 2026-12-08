import { provideHttpClient, withInterceptorsFromDi } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ApplicationRef } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { SKIP_ERROR_TOAST } from '../../../core/interceptors/auth.interceptor';
import type { DraftAccounts } from './coin-adjustment';
import { MAX_MOVEMENT_PAGES, StaffEconomyService, type SalesRead } from './staff-economy.service';

describe('StaffEconomyService', () => {
  let service: StaffEconomyService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withInterceptorsFromDi()), provideHttpClientTesting()],
    });
    service = TestBed.inject(StaffEconomyService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  it('asks the manual adjustments by their two types', () => {
    TestBed.runInInjectionContext(() =>
      service.movementsResource(() => ({ courseId: 'c1', window: {}, types: ['manual'] })),
    );
    TestBed.tick();
    const { request } = http.expectOne(r => r.url.endsWith('/economy/movements'));
    expect(request.params.getAll('movement_type')).toEqual([
      'MANUAL_GRANT_CREDIT',
      'MANUAL_GRANT_DEBIT',
    ]);
  });

  it('reads the legajo of each student from Users, quietly, and leaves out who has none or fails', () => {
    const resource = TestBed.runInInjectionContext(() =>
      service.legajosResource(() => ({ courseId: 'c1', studentIds: ['a', 'b', 'c'] })),
    );
    TestBed.tick();
    const requests = ['a', 'b', 'c'].map(id =>
      http.expectOne(r => r.url.endsWith(`/users/profile/${id}/cohorts/c1`)),
    );
    expect(requests.every(({ request }) => request.context.get(SKIP_ERROR_TOAST))).toBe(true);

    requests[0].flush({ legajo: '123456' });
    requests[1].flush({ legajo: null });
    requests[2].flush(null, { status: 403, statusText: 'Forbidden' });
    TestBed.tick();

    expect([...(resource.value() ?? [])]).toEqual([['a', '123456']]);
  });

  it('asks the policy of the adjustments quietly, for the course', () => {
    TestBed.runInInjectionContext(() => service.coinGrantPolicyResource(() => 'c/1'));
    TestBed.tick();
    const request = http.expectOne(r => r.url.endsWith('/coin-grants/policy'));
    expect(request.request.url).toContain('/accounting/courses/c%2F1/coin-grants/policy');
    request.flush({});
  });

  it('sends the filter, the window and every student as repeated params', () => {
    const resource = TestBed.runInInjectionContext(() =>
      service.movementsResource(() => ({
        courseId: 'c/1',
        window: { from: '2026-10-01T03:00:00.000Z' },
        types: ['goal'],
        studentIds: ['a', 'b'],
      })),
    );
    TestBed.tick();
    const { request } = http.expectOne(r => r.url.endsWith('/economy/movements'));
    expect(request.params.get('size')).toBe('100');
    expect(request.url).toContain('/accounting/courses/c%2F1/economy/movements');
    // What the goal gave comes with it: the server sends whole transactions.
    expect(request.params.getAll('movement_type')).toEqual([
      'COLLECTIVE_PURCHASE_DEBIT',
      'COLLECTIVE_FORFEIT_DEBIT',
    ]);
    expect(request.params.get('group')).toBe('transaction');
    expect(request.params.getAll('student_id')).toEqual(['a', 'b']);
    expect(request.params.get('from')).toBe('2026-10-01T03:00:00.000Z');
    expect(request.params.has('to')).toBe(false);
    expect(request.params.get('page')).toBe('0');
    expect(request.context.get(SKIP_ERROR_TOAST)).toBe(true);
    resource.destroy();
  });

  it('asks one page of transactions of the server, and reads no other', async () => {
    const resource = TestBed.runInInjectionContext(() =>
      service.movementsResource(() => ({
        courseId: 'c1',
        window: {},
        types: [],
        page: 3,
        size: 10,
      })),
    );
    TestBed.tick();
    const request = http.expectOne(r => r.url.endsWith('/economy/movements'));
    expect(request.request.params.get('group')).toBe('transaction');
    expect(request.request.params.get('page')).toBe('3');
    expect(request.request.params.get('size')).toBe('10');
    request.flush({ content: [], page: 3, size: 10, totalElements: 95, totalPages: 10 });
    await TestBed.inject(ApplicationRef).whenStable();
    http.expectNone(r => r.url.endsWith('/economy/movements'));
    const read = resource.value();
    expect([read?.totalElements, read?.paged, read?.cut]).toEqual([95, true, false]);
    resource.destroy();
  });

  it('says when a read of the whole period stopped at the most pages it reads', async () => {
    const resource = TestBed.runInInjectionContext(() =>
      service.movementsResource(() => ({ courseId: 'c1', window: {}, types: [] })),
    );
    TestBed.tick();
    const pages = MAX_MOVEMENT_PAGES + 1;
    const answer = (page: number): object => ({
      content: [],
      page,
      size: 100,
      totalElements: pages * 100,
      totalPages: pages,
    });
    for (let page = 0; page < MAX_MOVEMENT_PAGES; page++) {
      http
        .expectOne(r => r.url.endsWith('/economy/movements') && r.params.get('page') === `${page}`)
        .flush(answer(page));
    }
    await TestBed.inject(ApplicationRef).whenStable();
    http.expectNone(r => r.params.get('page') === `${MAX_MOVEMENT_PAGES}`);
    expect([resource.value()?.paged, resource.value()?.cut]).toEqual([false, true]);
    resource.destroy();
  });

  it('reads every page of the period into one list', async () => {
    const row = (id: string): object => ({
      resource: 'COINS',
      studentId: 's1',
      coins: { id },
      lives: null,
      item: null,
      requestedByRole: null,
    });
    const resource = TestBed.runInInjectionContext(() =>
      service.movementsResource(() => ({ courseId: 'c1', window: {}, types: [] })),
    );
    TestBed.tick();
    http
      .expectOne(r => r.url.endsWith('/economy/movements') && r.params.get('page') === '0')
      .flush({ content: [row('a')], page: 0, size: 100, totalElements: 2, totalPages: 2 });
    http
      .expectOne(r => r.url.endsWith('/economy/movements') && r.params.get('page') === '1')
      .flush({ content: [row('b')], page: 1, size: 100, totalElements: 2, totalPages: 2 });
    await TestBed.inject(ApplicationRef).whenStable();
    expect(resource.value()?.content.length).toBe(2);
    const read = resource.value();
    expect([read?.totalElements, read?.paged, read?.cut]).toEqual([2, false, false]);
    resource.destroy();
  });

  it('sends several types with match=any, the direction and the amounts', () => {
    TestBed.runInInjectionContext(() =>
      service.movementsResource(() => ({
        courseId: 'c1',
        window: {},
        types: ['lives', 'auction'],
        direction: 'debit',
        range: { min: 10, max: 50 },
        page: 0,
        size: 10,
      })),
    );
    TestBed.tick();
    const { request } = http.expectOne(r => r.url.endsWith('/economy/movements'));
    expect(request.params.get('match')).toBe('any');
    expect(request.params.getAll('resource')).toEqual(['LIVES']);
    expect(request.params.getAll('movement_type')).toEqual([
      'AUCTION_WIN_DEBIT',
      'AUCTION_LOSING_BID_DEBIT',
    ]);
    expect(request.params.get('direction')).toBe('debit');
    expect(request.params.get('min_amount')).toBe('10');
    expect(request.params.get('max_amount')).toBe('50');
  });

  it('reads the totals of one student on the route of the cohort economy, quietly', () => {
    TestBed.runInInjectionContext(() =>
      service.studentSummaryResource(() => ({ courseId: 'c/1', studentId: 's 1' })),
    );
    TestBed.tick();
    const { request } = http.expectOne(
      '/api/accounting/courses/c%2F1/economy/students/s%201/summary',
    );
    expect(request.context.get(SKIP_ERROR_TOAST)).toBe(true);
  });

  it('stays idle without a query', () => {
    const resource = TestBed.runInInjectionContext(() =>
      service.movementsResource(() => undefined),
    );
    TestBed.tick();
    http.expectNone(r => r.url.endsWith('/economy/movements'));
    resource.destroy();
  });

  it('reads the sales of the course in one query, by order, with their kind', () => {
    let read: SalesRead | undefined;
    service
      .sales('c1', { from: '2026-10-09', to: '2026-10-13' })
      .subscribe(value => (read = value));

    const sales = http.expectOne(r => r.url.endsWith('/sales/history'));
    expect(sales.request.params.has('student_id')).toBe(false);
    expect(sales.request.params.get('from')).toBe('2026-10-09');
    sales.flush({
      content: [{ orderRef: 'ORDER-1', orderKind: 'CHEST', itemName: 'Cofre', units: 1 }],
    });

    expect(read?.byOrder.get('order-1')?.itemName).toBe('Cofre');
    expect(read?.byOrder.get('order-1')?.orderKind).toBe('CHEST');
    expect(read?.cut).toBe(false);
  });

  it('reads the sales of one student in the whole course, without days', () => {
    service.sales('c1', { studentId: 's1' }).subscribe();

    const sales = http.expectOne(r => r.url.endsWith('/sales/history'));
    expect(sales.request.params.get('student_id')).toBe('s1');
    expect(sales.request.params.has('from')).toBe(false);
    expect(sales.request.params.has('to')).toBe(false);
    expect(sales.request.params.has('studentId')).toBe(false);
    sales.flush({ content: [] });
  });

  it('says when the sales of the window are more than a read takes', () => {
    let read: SalesRead | undefined;
    service
      .sales('c1', { from: '2026-10-09', to: '2026-10-13' })
      .subscribe(value => (read = value));
    http
      .expectOne(r => r.url.endsWith('/sales/history'))
      .flush({
        content: [{ orderRef: 'ORDER-1', orderKind: 'DIRECT', itemName: 'Escudo', units: 1 }],
        page: { totalPages: 1, totalElements: 2500 },
      });
    expect(read?.cut).toBe(true);
  });

  it('fails when Mercado fails, so the screen can say the chests may read as purchases', () => {
    let failed = false;
    service.sales('c1', { from: '2026-10-09', to: '2026-10-13' }).subscribe({
      error: () => (failed = true),
    });
    http
      .expectOne(r => r.url.endsWith('/sales/history'))
      .flush({}, { status: 503, statusText: 'Unavailable' });
    expect(failed).toBe(true);
  });

  it('reads the accounts of an adjustment in batches of 75 students, so the URL fits the gateway', () => {
    const ids = Array.from({ length: 76 }, (_, i) => `s${i}`);
    let read: DraftAccounts | undefined;
    service.draftAccounts('c1', ids).subscribe(value => (read = value));

    const asked = http.match(r => r.url.endsWith('/accounts/balances'));
    const batches = (status: string): number[] =>
      asked
        .filter(request => request.request.params.get('status') === status)
        .map(request => (request.request.params.getAll('student_id') ?? []).length);
    expect(batches('ACTIVE')).toEqual([75, 1]);
    expect(batches('INACTIVE')).toEqual([75, 1]);

    for (const request of asked) {
      const [first] = request.request.params.getAll('student_id') ?? [];
      const active = request.request.params.get('status') === 'ACTIVE';
      request.flush({ content: active ? [{ studentId: first }] : [] });
    }
    expect(read?.active.size).toBe(2);
    expect(read?.active.has('s0')).toBe(true);
    expect(read?.active.has('s75')).toBe(true);
  });
});
