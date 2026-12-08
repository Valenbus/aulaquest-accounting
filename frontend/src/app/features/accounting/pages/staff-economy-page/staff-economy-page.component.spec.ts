import { HttpParams, provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  type TestRequest,
} from '@angular/common/http/testing';
import { DebugElement, getDebugNode, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';

import { expect, vi } from 'vitest';

import {
  GenericCallout,
  GenericInput,
  GenericPagination,
  GenericPopover,
  GenericSelect,
} from '@2026-p4-fe/ui';

import { provideFakeI18n } from '../../../../core/i18n/i18n-testing';
import { ResourceInvalidationService } from '../../../../core/realtime/resource-invalidation.service';
import { ExportService } from '../../../../core/services/export.service';
import { PermissionsService } from '../../../../core/services/permissions.service';
import { CohortContextFacade } from '../../../courses/data-access/cohort-context.facade';
import type { CoinAdjustmentDraft } from '../../data-access/coin-adjustment';
import { ListFilterBarComponent } from '../../../../shared/ui/list-filter-bar/list-filter-bar.component';
import { MultiSelectDropdownComponent } from '../../../../shared/ui/multi-select-dropdown/multi-select-dropdown.component';
import { argentinaDay } from '../../data-access/staff-economy';
import { MAX_MOVEMENT_PAGES } from '../../data-access/staff-economy.service';
import { ToastService } from '../../../../core/services/toast.service';
import { StaffEconomyTotalsComponent } from '../../ui/staff-economy-totals/staff-economy-totals.component';
import { StaffEconomyPageComponent } from './staff-economy-page.component';

/** Every figure is unique, so finding it on screen proves which answer it came from. */
const SUMMARY = {
  coins: { inCirculation: 111, earned: 112, spent: 113, reserved: 114, averagePerStudent: 115 },
  lives: { lostTotal: 121, averagePerStudent: 122, studentsWithoutLives: 123 },
  items: { available: 131, equipped: 132, reserved: 133, consumed: 134, revoked: 135 },
};
/** The whole course of a student: none of it can be added up from one page. */
const STUDENT_SUMMARY = { totalBalance: 931, coinsEarned: 1200, coinsSpent: 269 };
const STORE_SALES = { totalCoinsSpent: 141 };
const OFFER = {
  id: 1,
  itemType: 'SHIELD',
  name: 'Oferta',
  coinPrice: 7,
  unitsSold: 142,
  active: true,
  configuration: { effectSummary: 'x' },
};
const MOVEMENTS = {
  content: [
    {
      resource: 'COINS',
      studentId: 's1',
      coins: {
        id: 'c1',
        amount: -151,
        balanceAfter: 152,
        movementType: 'DIRECT_PURCHASE_DEBIT',
        sourceReferenceId: 'ORDER-1',
        description: 'internal',
        createdDatetime: '2026-10-08T21:47:00Z',
        reversionOfId: null,
        reversedByEntryId: null,
      },
      lives: null,
      item: null,
      requestedByRole: null,
      transactionRef: 'order:order-1' as string | null,
    },
  ],
  page: 0,
  size: 10,
  totalElements: 1,
  totalPages: 1,
};

/** What the page watched on the push channel; the specs fire the change themselves. */
let watched: { resource: string; scope: () => unknown; onChange: () => void } | undefined;
/** The push channel, stubbed: jsdom has no `EventSource`. */
const invalidation = {
  watch: (resource: string, scope: () => unknown, onChange: () => void): (() => void) => {
    watched = { resource, scope, onChange };
    return () => undefined;
  },
};

describe('StaffEconomyPageComponent', () => {
  let fixture: ComponentFixture<StaffEconomyPageComponent>;
  let http: HttpTestingController;
  const exporter = { exportToCsv: vi.fn() };

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const cards = (): string =>
    host().querySelector('app-staff-economy-summary')?.textContent?.replace(/\s+/g, ' ') ?? '';
  const totals = (): HTMLElement | null =>
    host().querySelector('app-staff-economy-totals:not(.history-totals)');
  const totalsText = (): string => totals()?.textContent?.replace(/\s+/g, ' ') ?? '';

  /** Lets the page render and ask. Not `whenStable`: these specs leave requests open on purpose. */
  async function settle(): Promise<void> {
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));
    TestBed.tick();
  }

  /** Answers what is pending until nothing new is asked; what `reply` does not know stays open. */
  async function answer(reply: (url: string) => object | undefined): Promise<void> {
    for (let round = 0; round < 6; round++) {
      await settle();
      for (const request of http.match(() => true)) {
        const body = reply(request.request.url);
        if (body !== undefined && !request.cancelled) request.flush(body);
      }
    }
    await settle();
  }

  /** The filters panel; it lives in an overlay, outside the page, and only while open. */
  const panel = (): HTMLElement | null => document.querySelector<HTMLElement>('.filters-panel');
  /** Opens the filters popover of the bar. */
  async function openFilters(): Promise<void> {
    const popover = fixture.debugElement.query(By.directive(GenericPopover))
      .componentInstance as GenericPopover;
    // A click outside closes it: a panel still fading out is no open one.
    if (!popover.open()) popover.open.set(true);
    await settle();
  }
  /** The controls of a kind inside the panel, in their order. */
  const parts = (tag: string): DebugElement[] =>
    Array.from(panel()?.querySelectorAll(tag) ?? []).map(
      element => getDebugNode(element) as DebugElement,
    );
  const periodSelect = (): DebugElement => parts('generic-select')[0];
  const pickPeriod = (value: string): void =>
    periodSelect().triggerEventHandler('valueChange', value);
  const directionSelect = (): DebugElement => parts('generic-select')[1];
  const pickDirection = (value: string): void =>
    directionSelect().triggerEventHandler('valueChange', value);
  const pickTypes = (values: string[]): void =>
    parts('app-multi-select-dropdown')[0].triggerEventHandler('selectionChange', values);
  /** "Desde" and "Hasta" of the days, then of the amount. */
  const fields = (): GenericInput[] =>
    parts('generic-input').map(input => input.componentInstance as GenericInput);
  const typeAmount = (bound: 'min' | 'max', text: string): void =>
    parts('generic-input')[bound === 'min' ? 2 : 3].triggerEventHandler('valueChange', text);
  /** "Limpiar filtros (n)" of the bar; null while no filter is on. */
  const clearAll = (): HTMLButtonElement | null =>
    host().querySelector<HTMLButtonElement>('app-list-filter-bar .clear button');
  /** The count on "Filtros"; empty while no filter is on. */
  const badge = (): string =>
    host().querySelector('.filters-trigger generic-badge')?.textContent?.trim() ?? '';

  const backend = (url: string): object | undefined => {
    if (url.endsWith('/economy/movements')) return MOVEMENTS;
    if (url.endsWith('/economy/summary')) return SUMMARY;
    if (url.endsWith('/economy/students/s1/summary')) return STUDENT_SUMMARY;
    if (url.endsWith('/sales/summary')) return STORE_SALES;
    if (url.endsWith('/sales/history')) {
      return { content: [{ orderRef: 'order-1', itemName: 'Escudo de prueba', units: 2 }] };
    }
    if (url.includes('/catalog/manage')) {
      return {
        content: [OFFER],
        totalPages: 1,
        page: { number: 0, size: 100, totalElements: 1, totalPages: 1 },
      };
    }
    if (url.endsWith('/participants')) {
      return {
        content: [{ userId: 's1', fullName: 'Ana Real', studentNumber: '45678' }],
        page: 0,
        size: 100,
        totalElements: 1,
        totalPages: 1,
      };
    }
    return undefined;
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      imports: [StaffEconomyPageComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        provideFakeI18n({
          'accounting.staffEconomy.legajo': 'Legajo {{ number }}',
          // The key and its count, to compare the counts of the student panel.
          'accounting.staffEconomy.history.count':
            'accounting.staffEconomy.history.count {{ count }}',
          'accounting.staffEconomy.searchCut': 'accounting.staffEconomy.searchCut {{ max }}',
        }),
        { provide: PermissionsService, useValue: { can: (): boolean => true } },
        { provide: ExportService, useValue: exporter },
        { provide: ResourceInvalidationService, useValue: invalidation },
      ],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(StaffEconomyPageComponent);
    fixture.componentRef.setInput('courseId', 'c1');
  });

  it('shows no figure and no row of its own before the services answer', async () => {
    await settle();
    expect(cards()).not.toMatch(/\d/);
    expect(cards()).toContain('—');
    expect(totalsText()).not.toMatch(/\d/);
    expect(totalsText()).toContain('—');
    expect(host().querySelector('app-staff-movements-table')).toBeNull();
  });

  it('shows in each card exactly what the services answered', async () => {
    await answer(backend);
    for (const figure of [
      ...Object.values(SUMMARY.coins),
      ...Object.values(SUMMARY.lives),
      ...Object.values(SUMMARY.items),
      STORE_SALES.totalCoinsSpent,
      OFFER.unitsSold,
    ]) {
      expect(cards()).toContain(String(figure));
    }
  });

  it('never shows an id, wherever a service sends one', async () => {
    const id = '3cd62bbc-1f2a-4b3c-8d4e-5f6a7b8c9d0e';
    const anyId = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/i;
    const entry = MOVEMENTS.content[0];
    const coins = (over: object, transactionRef: string): object => ({
      ...entry,
      transactionRef,
      coins: { ...entry.coins, id, sourceReferenceId: id, description: id, ...over },
    });
    await answer(url => {
      if (url.endsWith('/economy/movements')) {
        return {
          ...MOVEMENTS,
          content: [
            coins({}, `order:${id}`),
            coins(
              {
                id: `${id.slice(0, -1)}1`,
                movementType: 'COINS_REVERSAL',
                description: `Entrega ${id} duplicada`,
                reversionOfId: id,
              },
              `undo:${id}`,
            ),
            {
              ...entry,
              transactionRef: `order:${id}`,
              resource: 'ITEMS',
              coins: null,
              item: {
                id: `${id.slice(0, -1)}2`,
                itemInstanceId: id,
                itemName: id,
                itemType: 'SHIELD',
                movementType: 'ACQUIRED',
                remainingUsesAfter: 1,
                maxCharges: 1,
                challengeId: id,
                orderId: id,
                createdDatetime: '2026-10-08T21:47:00Z',
              },
            },
          ],
        };
      }
      if (url.endsWith('/participants')) {
        return {
          content: [{ userId: 's1', fullName: id, studentNumber: id }],
          page: 0,
          size: 100,
          totalElements: 1,
          totalPages: 1,
        };
      }
      if (url.endsWith('/sales/history')) {
        return { content: [{ orderRef: id, itemName: id, units: 2 }] };
      }
      return backend(url);
    });

    const buttons = (): HTMLButtonElement[] =>
      Array.from(host().querySelectorAll<HTMLButtonElement>('button.more'));
    // The item shares the order of the purchase, so the two are one row; its name is checked there.
    expect(buttons().length).toBe(2);
    for (let index = 0; index < 2; index++) {
      buttons()[index].click();
      await settle();
      const text = host().textContent ?? '';
      expect(text).not.toMatch(anyId);
      for (const element of Array.from(host().querySelectorAll('[title], [aria-label]'))) {
        expect(element.getAttribute('title') ?? '').not.toMatch(anyId);
        expect(element.getAttribute('aria-label') ?? '').not.toMatch(anyId);
      }
      if (index === 1) expect(text).toContain('Entrega … duplicada');
    }
  });

  describe('searching', () => {
    /** Types a search and lets the debounce apply it. */
    async function search(term: string): Promise<void> {
      const input = host().querySelector<HTMLInputElement>('generic-search-field input');
      if (!input) throw new Error('no search field');
      input.value = term;
      input.dispatchEvent(new Event('input'));
      await new Promise(resolve => setTimeout(resolve, 350));
      await settle();
    }
    const withoutRoster = (url: string): object | undefined =>
      url.endsWith('/participants') || url.endsWith('/economy/movements')
        ? undefined
        : backend(url);

    it('does not say "no movements" while the roster is still loading', async () => {
      await answer(withoutRoster);
      await search('ana');
      expect(host().querySelector('generic-empty-state')).toBeNull();
    });

    it('explains the failed roster instead of saying "no movements"', async () => {
      await settle();
      for (const request of http.match(r => r.url.endsWith('/participants'))) {
        request.flush({}, { status: 503, statusText: 'Unavailable' });
      }
      await settle();
      await search('ana');
      expect(host().querySelector('generic-empty-state')).toBeNull();
      expect(host().querySelector('generic-callout')).not.toBeNull();
    });

    it('says "no movements" once the roster answered and nobody matches', async () => {
      await answer(backend);
      await search('nadie');
      expect(host().querySelector('generic-empty-state')).not.toBeNull();
    });

    describe('with more students than one query takes', () => {
      /**
       * Netty's default for the request line, which the gateway keeps; the method, the spaces and
       * the protocol (`GET … HTTP/1.1`) take part of it.
       */
      const GATEWAY_INITIAL_LINE = 4096 - 'GET  HTTP/1.1'.length;
      /** A roster of `count` students who all match "ana", with ids as long as real UUIDs. */
      const rosterOf =
        (count: number) =>
        (url: string): object | undefined =>
          url.endsWith('/participants')
            ? {
                content: Array.from({ length: count }, (_, i) => ({
                  userId: `00000000-0000-4000-8000-${String(i).padStart(12, '0')}`,
                  fullName: `Ana ${i}`,
                  studentNumber: null,
                })),
                page: 0,
                size: 100,
                totalElements: count,
                totalPages: 1,
              }
            : backend(url);
      /** Titles of the notices on the page. */
      const notices = (): (string | undefined)[] =>
        fixture.debugElement
          .queryAll(By.directive(GenericCallout))
          .map(callout => (callout.componentInstance as GenericCallout).title());
      const cutNotice = 'accounting.staffEconomy.searchCut 75';
      /** The last page of movements asked for, still waiting for its answer. */
      function lastMovements(): TestRequest {
        const asked = http.match(r => r.url.endsWith('/economy/movements'));
        expect(asked.length).toBeGreaterThan(0);
        return asked[asked.length - 1];
      }

      it('asks for 75 of them, within the line the gateway takes, and says the search was cut', async () => {
        await answer(rosterOf(76));
        await search('ana');
        const request = lastMovements().request;
        expect((request.params.getAll('student_id') ?? []).length).toBe(75);
        expect(request.urlWithParams.length).toBeLessThanOrEqual(GATEWAY_INITIAL_LINE);
        expect(notices()).toContain(cutNotice);
      });

      it('says nothing when exactly 75 match, and asks for all of them', async () => {
        await answer(rosterOf(75));
        await search('ana');
        expect((lastMovements().request.params.getAll('student_id') ?? []).length).toBe(75);
        expect(notices()).not.toContain(cutNotice);
      });

      it('says nothing without a search, however big the roster', async () => {
        await answer(rosterOf(76));
        expect(host().querySelector('.list')).not.toBeNull();
        expect(notices()).not.toContain(cutNotice);
      });
    });
  });

  it('shows the totals of the period from the summary, and the transactions listed', async () => {
    await answer(backend);
    const figures = Array.from(totals()?.querySelectorAll('li') ?? []).map(li =>
      li.textContent?.replace(/\s+/g, ' ').trim().split(' ').pop(),
    );
    // One transaction; 112 credited, 113 used: a net of −1.
    expect(figures).toEqual(['1', '+112', '−113', '−1']);
  });

  it('tells a failed summary in the totals bar and retries it', async () => {
    await settle();
    for (const request of http.match(r => r.url.endsWith('/economy/summary'))) {
      request.flush({}, { status: 503, statusText: 'Unavailable' });
    }
    await settle();
    expect(totals()?.querySelector('generic-callout')).not.toBeNull();
    expect(totals()?.querySelector('.totals')).toBeNull();

    totals()?.querySelector<HTMLButtonElement>('generic-callout generic-button button')?.click();
    await settle();
    expect(http.match(r => r.url.endsWith('/economy/summary')).length).toBe(1);
  });

  it('takes the coins of the catalog from the sales of Mercado, never from units by price', async () => {
    await answer(backend);
    expect(cards()).toContain('141');
    expect(cards()).not.toContain(String(OFFER.unitsSold * OFFER.coinPrice));
  });

  it('reads a dash, not an estimate, when Mercado does not answer with its sales', async () => {
    await answer(url => (url.endsWith('/sales/summary') ? undefined : backend(url)));
    expect(cards()).toContain(String(OFFER.unitsSold));
    expect(cards()).not.toContain(String(OFFER.unitsSold * OFFER.coinPrice));
  });

  it('fills a row with the student of the roster and the item of Mercado', async () => {
    await answer(backend);
    const table = host().querySelector('app-staff-movements-table');
    expect(table?.textContent).toContain('Ana Real');
    expect(table?.textContent).toContain('Legajo 45678');
    expect(table?.textContent).toContain('151');

    host().querySelector<HTMLButtonElement>('button.more')?.click();
    await settle();
    expect(table?.textContent).toContain('Escudo de prueba');
    expect(table?.textContent).toContain('152');
  });

  /** Each figure of the student panel, as its label and value read. */
  const figures = (): string[] =>
    Array.from(host().querySelectorAll('generic-drawer .history-totals li')).map(
      figure => figure.textContent?.replace(/\s+/g, ' ').trim() ?? '',
    );

  /** Opens the panel of the student of the first row. */
  async function openHistory(): Promise<void> {
    await answer(backend);
    host().querySelector<HTMLButtonElement>('button.more')?.click();
    await settle();
    host().querySelector<HTMLButtonElement>('button.student-action')?.click();
    await settle();
  }

  it('reads the open history again on a push without blocking it, and keeps it when that fails', async () => {
    await openHistory();
    await answer(backend);
    const drawer = (): Element | null => host().querySelector('generic-drawer');
    const historyRows = (): number =>
      drawer()?.querySelectorAll('app-staff-movements-table tbody tr').length ?? 0;
    const before = historyRows();
    expect(before).toBeGreaterThan(0);

    watched?.onChange();
    await settle();
    const studentReads = http.match(
      request => request.params.get('student_id') === 's1' || request.url.includes('/students/s1/'),
    );
    expect(studentReads.length).toBeGreaterThan(0);
    expect(drawer()?.querySelector('.history')?.getAttribute('aria-busy')).toBe('false');
    expect(drawer()?.querySelector('app-staff-movements-table')?.hasAttribute('inert')).toBe(false);

    for (const request of studentReads) {
      request.flush({}, { status: 503, statusText: 'Unavailable' });
    }
    await answer(backend);
    expect(drawer()?.querySelector('app-error-state')).toBeNull();
    expect(drawer()?.querySelector('.history-totals generic-callout')).toBeNull();
    expect(historyRows()).toBe(before);
  });

  it('reads the history of a student one page at a time, counted by the server', async () => {
    await openHistory();
    const reads = (): TestRequest[] =>
      http.match(
        request =>
          request.url.endsWith('/economy/movements') && request.params.get('student_id') === 's1',
      );
    const [first] = reads();
    expect([first.request.params.get('page'), first.request.params.get('size')]).toEqual([
      '0',
      '10',
    ]);
    first.flush({ ...MOVEMENTS, totalElements: 5000, totalPages: 500 });
    await answer(backend);

    const drawer = host().querySelector('generic-drawer');
    expect(figures().join('|')).toMatch(/totals.movements 5.?000/);
    expect(drawer?.querySelector('[role="status"]')?.textContent).toContain(
      'accounting.staffEconomy.history.count 5000',
    );

    const panel = fixture.componentInstance as unknown as { historyPage: { set(p: number): void } };
    panel.historyPage.set(3);
    await settle();
    expect(reads().map(read => read.request.params.get('page'))).toEqual(['3']);
    // Another page asks neither the totals nor the sales of the student again.
    expect(http.match(request => request.url.endsWith('/students/s1/summary'))).toEqual([]);
    expect(http.match(request => request.url.endsWith('/sales/history'))).toEqual([]);
  });

  it('tells a failed summary of the student in place and keeps the rows', async () => {
    await openHistory();
    http
      .expectOne(request => request.url.endsWith('/economy/students/s1/summary'))
      .flush({}, { status: 503, statusText: 'Unavailable' });
    await answer(backend);

    const drawer = host().querySelector('generic-drawer');
    expect(drawer?.querySelector('.history-totals generic-callout')).not.toBeNull();
    expect(drawer?.querySelector('app-staff-movements-table')).not.toBeNull();
  });

  it('opens every movement of the student of a row in a panel, for the whole course', async () => {
    await answer(backend);
    host().querySelector<HTMLButtonElement>('button.more')?.click();
    await settle();
    host().querySelector<HTMLButtonElement>('button.student-action')?.click();
    await settle();

    const asked = http.match(
      request =>
        request.url.endsWith('/economy/movements') && request.params.get('student_id') === 's1',
    );
    expect(asked.length).toBe(1);
    // Whatever the period of the page: the panel tells the whole course of the student.
    expect(asked[0].request.params.has('from')).toBe(false);
    expect(asked[0].request.params.has('to')).toBe(false);

    asked[0].flush(MOVEMENTS);
    await answer(backend);
    const drawer = host().querySelector('generic-drawer');
    expect(drawer?.textContent).toContain('Ana Real');
    expect(drawer?.textContent).toContain('accounting.staffEconomy.history.subtitleWithNumber');
    const list = drawer?.querySelector('app-staff-movements-table');
    expect(list?.textContent).toContain('151');
    expect(list?.querySelector('[id="history-more-coins-c1"]')).not.toBeNull();
    // The figures of the student over the whole course: the balance, then the same totals as the
    // period above the table, with the same names.
    expect(figures()).toEqual([
      'accounting.staffEconomy.totals.balance 931',
      'accounting.staffEconomy.totals.movements 1',
      expect.stringMatching(/totals.earned [+]1.?200$/),
      'accounting.staffEconomy.totals.spent −269',
      'accounting.staffEconomy.totals.net +931',
    ]);
    // The count is shown once, among the figures: no line repeats it under them. The status for
    // screen readers still announces it.
    expect(drawer?.querySelector('.history-count')).toBeNull();
    expect(drawer?.querySelector('[role="status"]')?.textContent).toContain(
      'accounting.staffEconomy.history.count',
    );

    // The close button of the panel takes it away, and the table behind it stays.
    drawer?.querySelector<HTMLButtonElement>('button[aria-label="common.actions.close"]')?.click();
    await settle();
    expect(drawer?.querySelector('app-staff-movements-table')).toBeNull();
    expect(host().querySelector('app-staff-movements-table')).not.toBeNull();
  });

  it('pages ten transactions on the server, whatever ledgers each one wrote', async () => {
    // Twelve purchases, each a coins debit and the item it gave: 24 entries, 12 transactions.
    const at = (index: number): string =>
      new Date(Date.UTC(2026, 9, 1, 0, 30 - index)).toISOString();
    const purchases = Array.from({ length: 12 }, (_, index) => [
      {
        ...MOVEMENTS.content[0],
        transactionRef: `order:order-${index}`,
        coins: {
          ...MOVEMENTS.content[0].coins,
          id: `c${index}`,
          sourceReferenceId: `order-${index}`,
          createdDatetime: at(index),
        },
      },
      {
        resource: 'ITEMS',
        studentId: 's1',
        coins: null,
        lives: null,
        item: {
          id: `i${index}`,
          itemInstanceId: `inst-${index}`,
          itemName: 'Escudo',
          itemType: 'SHIELD',
          movementType: 'ACQUIRED',
          remainingUsesAfter: 1,
          maxCharges: 1,
          challengeId: null,
          orderId: `ORDER-${index}`,
          createdDatetime: at(index),
        },
        requestedByRole: null,
        transactionRef: `order:order-${index}`,
      },
    ]);
    /** Answers the read of a page of movements with those transactions, and the rest as usual. */
    async function answerPage(page: number): Promise<void> {
      await settle();
      const reads = http.match(request => request.url.endsWith('/economy/movements'));
      expect(reads.map(read => read.request.params.get('page'))).toEqual([`${page}`]);
      const { params } = reads[0].request;
      expect(params.get('group')).toBe('transaction');
      expect(params.get('size')).toBe('10');
      reads[0].flush({
        content: purchases.slice(page * 10, page * 10 + 10).flat(),
        page,
        size: 10,
        totalElements: 12,
        totalPages: 2,
      });
      await answer(backend);
    }

    await answerPage(0);
    const rows = (): number => host().querySelectorAll('button.more').length;
    expect(rows()).toBe(10);
    const pager = fixture.debugElement.query(By.directive(GenericPagination))
      .componentInstance as GenericPagination;
    // The total is the server's: it counts transactions, not entries.
    expect(pager.total()).toBe(12);

    pager.page.set(1);
    await settle();
    // The pager shows the page asked for at once, while the rows of the first one wait for it,
    // and another page never asks Mercado's sales again: they are read once for the period.
    expect(pager.page()).toBe(1);
    expect(rows()).toBe(10);
    expect(http.match(request => request.url.endsWith('/sales/history')).length).toBe(0);
    await answerPage(1);
    expect(rows()).toBe(2);
  });

  it('does not cancel and repeat its first reads when the debounce applies unchanged filters', async () => {
    await settle();
    const isEconomy = (url: string): boolean =>
      url.endsWith('/economy/movements') || url.endsWith('/economy/summary');
    const first = http.match(request => isEconomy(request.url));
    expect(first.length).toBe(2);

    await new Promise(resolve => setTimeout(resolve, 350));
    await settle();

    expect(first.filter(request => request.cancelled).length).toBe(0);
    expect(http.match(request => isEconomy(request.url)).length).toBe(0);
  });

  it('asks every figure for the same course, and for the whole course by default', async () => {
    await settle();
    const urls = http.match(() => true).map(request => request.request);
    const movements = urls.find(request => request.url.endsWith('/economy/movements'));
    const summary = urls.find(request => request.url.endsWith('/economy/summary'));
    expect(movements?.url).toContain('/courses/c1/');
    // The whole course by default: a screen that opens on this month looks empty when it starts.
    // It reaches the end of today, the "to" day the bar shows.
    const tomorrow = new Date(`${argentinaDay(new Date())}T00:00:00Z`);
    tomorrow.setUTCDate(tomorrow.getUTCDate() + 1);
    for (const request of [movements, summary]) {
      expect(request?.params.has('from')).toBe(false);
      expect(request?.params.get('to')).toBe(
        `${tomorrow.toISOString().slice(0, 10)}T00:00:00-03:00`,
      );
    }
  });

  it('reads the movements and the totals again, keeping the rows, when the attempts of the course change', async () => {
    await answer(backend);
    expect(watched?.resource).toBe('course-attempts');
    expect(watched?.scope()).toEqual({ courseId: 'c1' });
    const rowsBefore = host().querySelectorAll('app-staff-movements-table tbody tr').length;
    expect(rowsBefore).toBeGreaterThan(0);

    watched?.onChange();
    await settle();
    const pending = http.match(() => true);
    const urls = pending.map(request => request.request.url);
    expect(urls.some(url => url.endsWith('/economy/movements'))).toBe(true);
    expect(urls.some(url => url.endsWith('/economy/summary'))).toBe(true);
    // Nobody asked for this read: the rows stay, reachable, with no spinner and nothing announced.
    expect(host().querySelectorAll('app-staff-movements-table tbody tr').length).toBe(rowsBefore);
    expect(host().querySelector('app-staff-movements-table')?.hasAttribute('inert')).toBe(false);
    expect(host().querySelector('.list')?.getAttribute('aria-busy')).toBe('false');
    expect(host().querySelector('.list .busy')).toBeNull();
    expect(host().querySelector('.list [role="status"]')?.textContent?.trim()).toBe('');

    // It fails: the rows and the totals stay as they were, with no error state instead.
    for (const request of pending) {
      request.flush({}, { status: 503, statusText: 'Unavailable' });
    }
    await settle();
    expect(host().querySelector('app-error-state')).toBeNull();
    expect(host().querySelectorAll('app-staff-movements-table tbody tr').length).toBe(rowsBefore);
    expect(totals()?.querySelector('generic-callout')).toBeNull();
    expect(totalsText()).toContain(String(SUMMARY.coins.earned));
  });

  it('marks busy and tells the failure of a read the teacher asks for, as before', async () => {
    await answer(backend);
    watched?.onChange();
    await settle();
    for (const request of http.match(() => true)) {
      request.flush({}, { status: 503, statusText: 'Unavailable' });
    }
    await settle();

    // The teacher reads the list again (another page, a filter, a retry): that read is theirs, so
    // its spinner and its error show again.
    (fixture.componentInstance as unknown as { movements: { reload(): void } }).movements.reload();
    await settle();
    expect(host().querySelector('.list')?.getAttribute('aria-busy')).toBe('true');
    for (const request of http.match(r => r.url.endsWith('/economy/movements'))) {
      request.flush({}, { status: 503, statusText: 'Unavailable' });
    }
    await settle();
    expect(host().querySelector('app-error-state')).not.toBeNull();
  });

  describe('filters', () => {
    // A purchase of 151 coins and a challenge that gave 40.
    const credit = {
      ...MOVEMENTS.content[0],
      transactionRef: 'attempt:attempt-1',
      coins: {
        ...MOVEMENTS.content[0].coins,
        id: 'c2',
        amount: 40,
        balanceAfter: 192,
        movementType: 'CHALLENGE_CREDIT',
        sourceReferenceId: 'attempt-1',
        createdDatetime: '2026-10-09T10:00:00Z',
      },
    };
    const twoMovements = (url: string): object | undefined =>
      url.endsWith('/economy/movements')
        ? { ...MOVEMENTS, content: [...MOVEMENTS.content, credit], totalElements: 2 }
        : backend(url);
    const rows = (): number => host().querySelectorAll('button.more').length;
    const movementReads = (): TestRequest[] =>
      http.match(request => request.url.endsWith('/economy/movements'));
    /** Answers the pending reads of the movements with the two of them; what each one asked. */
    const answerReads = (): HttpParams[] =>
      movementReads().map(read => {
        read.flush(twoMovements('/economy/movements')!);
        return read.request.params;
      });
    const multiSelect = (index: number): MultiSelectDropdownComponent =>
      parts('app-multi-select-dropdown')[index].componentInstance as MultiSelectDropdownComponent;

    beforeEach(async () => {
      await answer(twoMovements);
      await openFilters();
    });

    it('puts the period, the dates, the type, credits or debits and the amount in one panel', () => {
      expect(host().querySelector('.head-row generic-select')).toBeNull();
      expect(
        (periodSelect().componentInstance as GenericSelect).options().map(option => option.value),
      ).toEqual(['today', 'days7', 'days30', 'month', 'week', 'course', 'custom']);
      // Nothing checked is every type: "Todos" is no option.
      expect(
        multiSelect(0)
          .options()
          .map(option => option.value),
      ).not.toContain('all');
      expect(
        (directionSelect().componentInstance as GenericSelect)
          .options()
          .map(option => option.value),
      ).toEqual(['all', 'credit', 'debit']);
      expect(fields().length).toBe(4);
    });

    it('asks the server for the debits, one page at a time', async () => {
      pickDirection('debit');
      await settle();
      const [read] = movementReads();
      expect(read.request.params.get('direction')).toBe('debit');
      expect(read.request.params.get('size')).toBe('10');
      read.flush(MOVEMENTS);
      await answer(backend);
      expect(rows()).toBe(1);

      pickDirection('all');
      await settle();
      const [all] = answerReads();
      expect(all.has('direction')).toBe(false);
      expect(all.get('size')).toBe('10');
      await answer(twoMovements);
      expect(rows()).toBe(2);
      expect((directionSelect().componentInstance as GenericSelect).value()).toBe('all');
    });

    it('never filters again what the server matched by the net coins', async () => {
      // A chest of 151 that gave 40 back: a net of −111, which no part of it shows.
      const prize = {
        ...credit,
        transactionRef: 'order:order-1',
        coins: { ...credit.coins, movementType: 'CHEST_COIN_PRIZE_CREDIT' },
      };
      typeAmount('max', '120');
      await new Promise(resolve => setTimeout(resolve, 350));
      await settle();
      movementReads()[0].flush({ ...MOVEMENTS, content: [...MOVEMENTS.content, prize] });
      await answer(backend);

      expect(rows()).toBe(1);
    });

    it('asks the server for one type, and for any of them when several are checked', async () => {
      pickTypes(['purchase']);
      await settle();
      const [purchase] = answerReads();
      expect(purchase.getAll('movement_type')).toContain('DIRECT_PURCHASE_DEBIT');
      expect(purchase.has('match')).toBe(false);
      // Only Mercado tells a purchase from a chest: the whole period, filtered on screen.
      expect(purchase.get('size')).toBe('100');
      await answer(twoMovements);
      expect(rows()).toBe(1);

      pickTypes(['purchase', 'auction']);
      await settle();
      const [both] = answerReads();
      expect(both.get('match')).toBe('any');
      expect(both.getAll('movement_type')).toEqual([
        'DIRECT_PURCHASE_DEBIT',
        'AUCTION_WIN_DEBIT',
        'AUCTION_LOSING_BID_DEBIT',
      ]);
      expect(both.get('size')).toBe('100');
      await answer(twoMovements);
      expect(rows()).toBe(1);
      expect(badge()).toBe('1');
    });

    it('fills the dates from the period, and the whole course is no filter', async () => {
      pickPeriod('days7');
      await answer(twoMovements);
      await openFilters();
      expect(fields()[1].value()).toBe(argentinaDay(new Date()));
      expect(fields()[0].value()).not.toBe('');
      expect(badge()).toBe('1');

      pickPeriod('course');
      await answer(twoMovements);
      await openFilters();
      expect(fields()[0].value()).toBe('');
      expect(clearAll()).toBeNull();
    });

    it('sends the amount once typing pauses, and an invalid range filters nothing', async () => {
      typeAmount('min', '1');
      await settle();
      typeAmount('min', '100');
      await settle();
      expect(movementReads()).toEqual([]);
      await new Promise(resolve => setTimeout(resolve, 350));
      await settle();
      const [read] = movementReads();
      expect(read.request.params.get('min_amount')).toBe('100');
      expect(read.request.params.get('size')).toBe('10');
      // The totals of the period ignore the amount: they are not read again.
      expect(http.match(request => request.url.endsWith('/economy/summary'))).toEqual([]);
      read.flush(MOVEMENTS);
      await answer(backend);
      expect(rows()).toBe(1);

      typeAmount('max', '50');
      await new Promise(resolve => setTimeout(resolve, 350));
      await settle();
      const [open] = answerReads();
      expect(open.has('min_amount') || open.has('max_amount')).toBe(false);
      await answer(twoMovements);
      expect(rows()).toBe(2);
      expect(fields()[3].error()).toBe('accounting.staffEconomy.filters.amountOrder');
    });

    it('pages on the server with every filter but a purchase against a chest', async () => {
      const sizeFor = async (pick: () => void): Promise<string | null> => {
        pick();
        await settle();
        const [params] = answerReads();
        await answer(twoMovements);
        return params?.get('size') ?? null;
      };
      expect(await sizeFor(() => pickTypes(['coins']))).toBe('10');
      // A chest is paid as a purchase: only Mercado's sales tell it, on screen.
      expect(await sizeFor(() => pickTypes(['chest']))).toBe('100');
      expect(await sizeFor(() => pickTypes(['coins', 'lives']))).toBe('10');
      expect(await sizeFor(() => pickTypes(['purchase', 'chest']))).toBe('10');
      expect(await sizeFor(() => pickDirection('credit'))).toBe('10');
    });

    it('keeps the rows and the total it shows, out of reach, until the next read arrives', async () => {
      expect(rows()).toBe(2);
      pickDirection('debit');
      await settle();
      // The page of the debits is on its way: nothing of the one read before is filtered, and
      // the rows shown stay out of reach of the mouse and the keyboard, with a spinner.
      expect(rows()).toBe(2);
      expect(host().querySelector('.list')?.getAttribute('aria-busy')).toBe('true');
      expect(host().querySelector<HTMLElement>('app-staff-movements-table')?.inert).toBe(true);
      expect(host().querySelector('.table-wrap generic-spinner')).not.toBeNull();

      movementReads()[0].flush(MOVEMENTS);
      await answer(backend);
      expect(rows()).toBe(1);
      expect(host().querySelector('.list')?.getAttribute('aria-busy')).toBe('false');
      expect(host().querySelector<HTMLElement>('app-staff-movements-table')?.inert).toBe(false);
      expect(host().querySelector('.table-wrap generic-spinner')).toBeNull();
    });

    it('goes back to the last page when a reload leaves fewer pages than the one open', async () => {
      const page = (number: number, totalPages: number): object => ({
        ...MOVEMENTS,
        page: number,
        totalElements: totalPages * 10,
        totalPages,
      });
      const pager = (): GenericPagination | undefined =>
        fixture.debugElement.query(By.directive(GenericPagination))?.componentInstance as
          GenericPagination | undefined;
      /** The page open and the read of the list, as the pager and a reload reach them. */
      const list = fixture.componentInstance as unknown as {
        page: { set(page: number): void };
        movements: { reload(): void };
      };
      // Three pages: the professor opens the third one.
      list.page.set(2);
      await settle();
      movementReads()[0].flush(page(2, 3));
      await answer(twoMovements);
      expect(pager()?.page()).toBe(2);

      // After a reload there are two: the server answers the third one empty.
      list.movements.reload();
      await settle();
      movementReads()[0].flush({ ...page(2, 2), content: [] });
      await settle();
      const [again] = movementReads();
      expect(again.request.params.get('page')).toBe('1');
      again.flush(page(1, 2));
      await answer(twoMovements);
      expect(pager()?.page()).toBe(1);
      expect(rows()).toBe(1);
    });

    it('counts the filters in use on "Filtros" and clears them all', async () => {
      expect(badge()).toBe('');
      pickPeriod('days7');
      pickTypes(['coins']);
      pickDirection('credit');
      typeAmount('min', '1');
      await answer(twoMovements);
      expect(badge()).toBe('4');
      const bar = fixture.debugElement.query(By.directive(ListFilterBarComponent))
        .componentInstance as ListFilterBarComponent;
      expect(bar.activeCount()).toBe(4);

      clearAll()!.click();
      await answer(twoMovements);
      expect(clearAll()).toBeNull();
      expect(badge()).toBe('');
      expect(rows()).toBe(2);
    });

    it('counts min and max amount range together as one filter in activeCount', async () => {
      expect(badge()).toBe('');
      typeAmount('min', '10');
      await settle();
      expect(badge()).toBe('1');
      typeAmount('max', '50');
      await settle();
      expect(badge()).toBe('1');
    });

    it('sets aria-label on the popover trigger announcing active filters', async () => {
      const popover = fixture.debugElement.query(By.directive(GenericPopover))
        .componentInstance as GenericPopover;
      expect(popover.triggerLabel()).toBe('accounting.staffEconomy.filters.button');

      pickDirection('credit');
      await settle();
      expect(popover.triggerLabel()).toBe(
        'accounting.staffEconomy.filters.button, accounting.staffEconomy.filters.activeCountOne',
      );

      pickTypes(['coins']);
      await settle();
      expect(popover.triggerLabel()).toBe(
        'accounting.staffEconomy.filters.button, accounting.staffEconomy.filters.activeCountOther',
      );
    });

    it('preserves period totals from summary when list filters are active', async () => {
      const totals = fixture.debugElement.query(By.directive(StaffEconomyTotalsComponent))
        .componentInstance as StaffEconomyTotalsComponent;

      expect(totals.earned()).toBe(SUMMARY.coins.earned);
      expect(totals.spent()).toBe(SUMMARY.coins.spent);

      pickDirection('credit');
      await settle();
      expect(totals.earned()).toBe(SUMMARY.coins.earned);
      expect(totals.spent()).toBe(SUMMARY.coins.spent);
    });
  });

  describe('export', () => {
    const exportButton = (): HTMLButtonElement | null =>
      Array.from(
        host().querySelectorAll<HTMLButtonElement>('.filter-bar generic-button button'),
      ).find(button =>
        /accounting.staffEconomy.export.(button|busy)/.test(button.textContent ?? ''),
      ) ?? null;

    beforeEach(() => exporter.exportToCsv.mockClear());

    // Twelve purchases and one credit.
    const purchases = Array.from({ length: 12 }, (_, index) => ({
      ...MOVEMENTS.content[0],
      transactionRef: `order:order-${index}`,
      coins: {
        ...MOVEMENTS.content[0].coins,
        id: `c${index}`,
        sourceReferenceId: `order-${index}`,
        createdDatetime: new Date(Date.UTC(2026, 9, 8, 21, 47 - index)).toISOString(),
      },
    }));
    const credit = {
      ...MOVEMENTS.content[0],
      transactionRef: 'attempt:attempt-1',
      coins: {
        ...MOVEMENTS.content[0].coins,
        id: 'credit',
        amount: 40,
        movementType: 'CHALLENGE_CREDIT',
        sourceReferenceId: 'attempt-1',
      },
    };

    it('reads every page of the period to export when the server pages the list', async () => {
      const movements = (): TestRequest[] =>
        http.match(request => request.url.endsWith('/economy/movements'));
      await settle();
      movements()[0].flush({
        content: purchases.slice(0, 10),
        page: 0,
        size: 10,
        totalElements: 13,
        totalPages: 2,
      });
      await answer(backend);
      expect(host().querySelectorAll('button.more').length).toBe(10);

      exportButton()?.click();
      await settle();
      const whole = movements();
      expect(whole.map(read => read.request.params.get('size'))).toEqual(['100']);
      expect(whole[0].request.params.get('group')).toBe('transaction');
      // Busy: disabled, its label says so, and so does the live region.
      expect(exportButton()?.disabled).toBe(true);
      expect(exportButton()?.textContent).toContain('accounting.staffEconomy.export.busy');
      expect(host().querySelector('.list [role="status"]')?.textContent).toContain(
        'accounting.staffEconomy.export.busy',
      );
      whole[0].flush({
        content: [...purchases, credit],
        page: 0,
        size: 100,
        totalElements: 13,
        totalPages: 1,
      });
      await answer(backend);

      expect(exporter.exportToCsv).toHaveBeenCalledTimes(1);
      const [data] = exporter.exportToCsv.mock.calls[0] as [Record<string, unknown>[]];
      expect(data.length).toBe(13);
      expect(exportButton()?.disabled).toBe(false);
    });

    it('warns when the export of a paged list stopped at the most pages it reads', async () => {
      const warning = vi.spyOn(TestBed.inject(ToastService), 'warning');
      const movements = (): TestRequest[] =>
        http.match(request => request.url.endsWith('/economy/movements'));
      await settle();
      movements()[0].flush({
        content: purchases.slice(0, 10),
        page: 0,
        size: 10,
        totalElements: 13,
        totalPages: 2,
      });
      await answer(backend);

      exportButton()?.click();
      await settle();
      const pages = MAX_MOVEMENT_PAGES + 1;
      for (let page = 0; page < MAX_MOVEMENT_PAGES; page++) {
        http
          .expectOne(
            r => r.url.endsWith('/economy/movements') && r.params.get('page') === `${page}`,
          )
          .flush({
            content: page === 0 ? purchases : [],
            page,
            size: 100,
            totalElements: pages * 100,
            totalPages: pages,
          });
      }
      await answer(backend);

      expect(exporter.exportToCsv).toHaveBeenCalledTimes(1);
      expect(warning).toHaveBeenCalledWith('accounting.staffEconomy.export.cut');
    });

    /** Shows a first page of ten purchases out of thirteen, paged by the server, and exports. */
    async function exportPagedList(): Promise<TestRequest> {
      await settle();
      http
        .match(request => request.url.endsWith('/economy/movements'))[0]
        .flush({
          content: purchases.slice(0, 10),
          page: 0,
          size: 10,
          totalElements: 13,
          totalPages: 2,
        });
      await answer(backend);
      exportButton()?.click();
      await settle();
      return http.match(request => request.url.endsWith('/economy/movements'))[0];
    }

    it('says why the export failed, writes nothing and lets it be tried again', async () => {
      const error = vi.spyOn(TestBed.inject(ToastService), 'error');
      const whole = await exportPagedList();
      whole.flush({ code: 'UNAVAILABLE' }, { status: 503, statusText: 'Unavailable' });
      await settle();

      expect(exporter.exportToCsv).not.toHaveBeenCalled();
      expect(error).toHaveBeenCalledTimes(1);
      expect(exportButton()?.disabled).toBe(false);
      expect(exportButton()?.textContent).toContain('accounting.staffEconomy.export.button');
    });

    it('exports with the sales of the period, read once; without them it says so', async () => {
      const warning = vi.spyOn(TestBed.inject(ToastService), 'warning');
      await settle();
      // The sales of the period could not be read.
      for (const sales of http.match(request => request.url.endsWith('/sales/history'))) {
        sales.flush({}, { status: 500, statusText: 'Error' });
      }
      const whole = await exportPagedList();
      whole.flush({
        content: [...purchases, credit],
        page: 0,
        size: 100,
        totalElements: 13,
        totalPages: 1,
      });
      await settle();
      // The export reads no sales of its own: it takes those of the list.
      expect(http.match(request => request.url.endsWith('/sales/history')).length).toBe(0);
      await answer(backend);

      expect(exporter.exportToCsv).toHaveBeenCalledTimes(1);
      expect(warning).toHaveBeenCalledWith('accounting.staffEconomy.salesFailed');
    });

    it('exports with the filters of the click, whatever changes while it reads', async () => {
      const whole = await exportPagedList();
      // A filter of the screen picked while the pages are read: the file keeps every transaction.
      await openFilters();
      pickDirection('credit');
      await settle();
      whole.flush({
        content: [...purchases, credit],
        page: 0,
        size: 100,
        totalElements: 13,
        totalPages: 1,
      });
      await answer(backend);

      const [data] = exporter.exportToCsv.mock.calls[0] as [Record<string, unknown>[]];
      expect(data.length).toBe(13);
    });

    for (const field of ['amount', 'search', 'date'] as const) {
      for (const types of [[], ['purchase']]) {
        it(`waits for the ${field} just typed before exporting (types: ${types.join() || 'all'})`, async () => {
          await answer(backend);
          await openFilters();
          if (types.length) {
            pickTypes(types);
            await answer(backend);
          }
          expect(exportButton()?.disabled).toBe(false);

          if (field === 'amount') typeAmount('min', '100');
          if (field === 'date')
            parts('generic-input')[0].triggerEventHandler('valueChange', '2026-10-01');
          if (field === 'search') {
            fixture.debugElement
              .query(By.css('generic-search-field'))
              .triggerEventHandler('valueChange', 'ana');
          }
          await settle();
          expect(exportButton()?.disabled).toBe(true);

          await new Promise(resolve => setTimeout(resolve, 350));
          await answer(backend);
          expect(exportButton()?.disabled).toBe(false);
        });
      }
    }

    it('exports with the direction and the amount the list asked', async () => {
      await answer(backend);
      await openFilters();
      pickDirection('debit');
      typeAmount('min', '5');
      await new Promise(resolve => setTimeout(resolve, 350));
      await answer(backend);

      exportButton()?.click();
      await settle();
      const { params } = http.expectOne(request =>
        request.url.endsWith('/economy/movements'),
      ).request;
      expect([params.get('direction'), params.get('min_amount'), params.get('size')]).toEqual([
        'debit',
        '5',
        '100',
      ]);
    });

    it('exports every filtered transaction, not only the page, with translated headers', async () => {
      // Twelve purchases and one credit: the page shows ten, the purchases are twelve.
      const reply = (url: string): object | undefined =>
        url.endsWith('/economy/movements')
          ? { content: [...purchases, credit], page: 0, size: 100, totalElements: 13 }
          : backend(url);
      await answer(reply);
      await openFilters();
      // A purchase against a chest is told on screen: the list reads the whole period.
      pickTypes(['purchase']);
      await answer(reply);
      expect(host().querySelectorAll('button.more').length).toBe(10);

      exportButton()?.click();
      expect(exporter.exportToCsv).toHaveBeenCalledTimes(1);
      const [data, filename, columns] = exporter.exportToCsv.mock.calls[0] as [
        Record<string, unknown>[],
        string,
        { key: string; header: string }[],
      ];
      expect(data.length).toBe(12);
      expect(data[0]).toEqual({
        // 21:47 UTC is 18:47 in Argentina.
        date: '2026-10-08 18:47',
        student: 'Ana Real',
        legajo: '45678',
        type: 'accounting.staffEconomy.chip.purchase',
        movement: data[0]['movement'],
        amount: -151,
        balance: 152,
      });
      expect(columns.map(column => column.header)).toEqual([
        'accounting.staffEconomy.export.col.date',
        'accounting.staffEconomy.export.col.student',
        'accounting.staffEconomy.export.col.legajo',
        'accounting.staffEconomy.export.col.type',
        'accounting.staffEconomy.export.col.movement',
        'accounting.staffEconomy.export.col.amount',
        'accounting.staffEconomy.export.col.balance',
      ]);
      expect(filename).toBe(
        `accounting.staffEconomy.export.filenamePrefix-${argentinaDay(new Date())}`,
      );
      // Exporting reads nothing new.
      expect(http.match(request => request.url.endsWith('/economy/movements')).length).toBe(0);
    });

    it('cannot export without rows', async () => {
      await answer(url =>
        url.endsWith('/economy/movements')
          ? { ...MOVEMENTS, content: [], totalElements: 0 }
          : backend(url),
      );
      expect(exportButton()?.disabled).toBe(true);
      exportButton()?.click();
      expect(exporter.exportToCsv).not.toHaveBeenCalled();
    });
  });

  describe('default dates', () => {
    const dateInputs = (): HTMLInputElement[] =>
      Array.from(panel()?.querySelectorAll<HTMLInputElement>('input[type="date"]') ?? []);
    const clearButton = (): HTMLButtonElement | null =>
      host().querySelector<HTMLButtonElement>('generic-empty-state generic-button button');
    const noMovements = (url: string): object | undefined =>
      url.endsWith('/economy/movements')
        ? { ...MOVEMENTS, content: [], totalElements: 0 }
        : backend(url);

    afterEach(() => vi.useRealTimers());

    it('starts "to" on today in Argentina and leaves "from" empty', async () => {
      // 22:30 of November 3 in Argentina is already November 4 in UTC.
      vi.useFakeTimers({ toFake: ['Date'] });
      vi.setSystemTime(new Date('2026-11-04T01:30:00Z'));
      fixture.destroy();
      fixture = TestBed.createComponent(StaffEconomyPageComponent);
      fixture.componentRef.setInput('courseId', 'c1');
      await settle();
      await openFilters();

      expect(dateInputs().map(input => input.value)).toEqual(['', '2026-11-03']);
      const movements = http.match(request => request.url.endsWith('/economy/movements'))[0];
      expect(movements.request.params.has('from')).toBe(false);
      expect(movements.request.params.get('to')).toBe('2026-11-04T00:00:00-03:00');
    });

    it('does not count the default days as a filter, and clears back to them', async () => {
      await answer(noMovements);
      expect(host().querySelector('generic-empty-state')).not.toBeNull();
      expect(clearButton()).toBeNull();

      await openFilters();
      const to = dateInputs()[1];
      to.value = '2026-10-01';
      to.dispatchEvent(new Event('input'));
      await new Promise(resolve => setTimeout(resolve, 350));
      await answer(noMovements);
      clearButton()?.click();
      await openFilters();

      expect(dateInputs().map(input => input.value)).toEqual(['', argentinaDay(new Date())]);
      expect(clearButton()).toBeNull();
    });
  });
});

describe('StaffEconomyPageComponent credit adjustment', () => {
  let fixture: ComponentFixture<StaffEconomyPageComponent>;
  let http: HttpTestingController;
  const archived = signal(false);

  const POLICY = {
    allowed_targets: ['SINGLE', 'SELECTED'],
    debit_enabled: true,
    max_amount: 100,
    max_students: null,
    concepts: [
      {
        code: 'CLASS_PARTICIPATION',
        label: 'Participación en clase',
        operations: ['CREDIT'],
        requires_reason: false,
      },
    ],
  };
  const CONCEPT = {
    code: 'CLASS_PARTICIPATION',
    label: 'Participación en clase',
    operations: ['CREDIT' as const],
    requiresReason: false,
  };

  /** The page through the protected API the panel and the confirmation drive. */
  interface AdjustApi {
    canAdjust(): boolean;
    askConfirm(draft: CoinAdjustmentDraft): void;
    confirmGrant(): void;
    confirmMessage(): string;
    grantFailure(): { kind: string } | null;
    historyStudent: {
      (): { id: string } | null;
      set(value: { id: string; name: string; studentNumber: string | null }): void;
    };
    adjustHistoryStudent(): void;
    openAdjust(): void;
    adjustOpen(): boolean;
    adjustLocked(): boolean;
    adjustPreselected(): readonly string[];
    adjustStudents(): readonly { userId: string }[];
  }
  const page = (): AdjustApi => fixture.componentInstance as unknown as AdjustApi;

  const draft = (amount = 50.5): CoinAdjustmentDraft => ({
    mode: 'credit',
    recipients: { target: 'SELECTED', studentIds: ['s1', 's2'] },
    amount,
    concept: CONCEPT,
  });

  async function settle(): Promise<void> {
    TestBed.tick();
    await new Promise(resolve => setTimeout(resolve));
    TestBed.tick();
  }

  /** Answers the policy request, with its body or with a failure status. */
  async function answerPolicy(status = 200): Promise<void> {
    await settle();
    const request = http.expectOne(candidate => candidate.url.endsWith('/coin-grants/policy'));
    if (status === 200) request.flush(POLICY);
    else request.flush(null, { status, statusText: 'x' });
    await settle();
  }

  /** Confirms a draft and returns the grant it sent. */
  async function send(next: CoinAdjustmentDraft): Promise<TestRequest> {
    page().askConfirm(next);
    page().confirmGrant();
    await settle();
    return http.expectOne(request => request.url.endsWith('/coin-grants'));
  }

  const bodyOf = (request: TestRequest): Record<string, unknown> =>
    request.request.body as Record<string, unknown>;

  beforeEach(async () => {
    archived.set(false);
    await TestBed.configureTestingModule({
      imports: [StaffEconomyPageComponent],
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideRouter([]),
        provideFakeI18n(),
        { provide: PermissionsService, useValue: { can: (): boolean => true } },
        { provide: ResourceInvalidationService, useValue: invalidation },
        {
          provide: CohortContextFacade,
          useValue: { cohort: signal({ id: 'c1' }), isArchived: archived },
        },
      ],
    }).compileComponents();
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(StaffEconomyPageComponent);
    fixture.componentRef.setInput('courseId', 'c1');
  });

  it('shows the adjustment when Accounting answers the policy', async () => {
    await answerPolicy();
    expect(page().canAdjust()).toBe(true);
  });

  it('hides it when the policy answers 403', async () => {
    await answerPolicy(403);
    expect(page().canAdjust()).toBe(false);
  });

  it('hides it on an archived cohort, without asking the policy', async () => {
    archived.set(true);
    await settle();
    expect(http.match(request => request.url.endsWith('/coin-grants/policy'))).toEqual([]);
    expect(page().canAdjust()).toBe(false);
  });

  it('goes from the history of a student to the adjustment, for that student only', async () => {
    await answerPolicy();
    page().historyStudent.set({ id: 's1', name: 'Ana Real', studentNumber: null });
    page().adjustHistoryStudent();
    expect(page().historyStudent()).toBeNull();
    expect(page().adjustOpen()).toBe(true);
    expect(page().adjustPreselected()).toEqual(['s1']);
    expect(page().adjustLocked()).toBe(true);

    page().openAdjust();
    expect(page().adjustLocked()).toBe(false);
  });

  it('confirms with the label of the concept', async () => {
    await answerPolicy();
    page().askConfirm(draft());
    expect(page().confirmMessage()).toContain('accounting.coinAdjustment.confirm.message.credit');
  });

  it('retries a lost grant with the same grant id, and a changed one with a new id', async () => {
    await answerPolicy();
    const first = await send(draft());
    const id = bodyOf(first)['grantId'];
    expect(id).toMatch(/^[0-9a-f-]{36}$/);
    expect([
      bodyOf(first)['operation'],
      bodyOf(first)['concept'],
      bodyOf(first)['target'],
      bodyOf(first)['studentIds'],
      'reason' in bodyOf(first),
    ]).toEqual(['CREDIT', 'CLASS_PARTICIPATION', 'SELECTED', ['s1', 's2'], false]);
    first.flush(null, { status: 503, statusText: 'Unavailable' });
    await settle();
    expect(page().grantFailure()).toEqual({ kind: 'retry' });

    const retry = await send(draft());
    expect(bodyOf(retry)['grantId']).toBe(id);
    retry.flush(null, { status: 503, statusText: 'Unavailable' });
    await settle();

    const changed = await send(draft(60));
    expect(bodyOf(changed)['grantId']).not.toBe(id);
  });

  it('reads the policy again when the cap was lowered under the panel', async () => {
    await answerPolicy();
    const grant = await send(draft());
    grant.flush(
      { status: 422, code: 'ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED' },
      { status: 422, statusText: 'Unprocessable' },
    );
    await settle();
    expect(http.match(request => request.url.endsWith('/coin-grants/policy')).length).toBe(1);
  });

  it('offers only the students with an active account in the course', async () => {
    await settle();
    // In camelCase, as the case-converter interceptor hands it over: the panel renders with it.
    http
      .expectOne(candidate => candidate.url.endsWith('/coin-grants/policy'))
      .flush({
        allowedTargets: ['SINGLE', 'SELECTED'],
        debitEnabled: true,
        maxAmount: 100,
        maxStudents: null,
        concepts: [CONCEPT],
      });
    await settle();
    page().openAdjust();
    await settle();
    for (const request of http.match(
      candidate =>
        candidate.url.endsWith('/participants') && candidate.params.get('role') === 'STUDENT',
    )) {
      request.flush({
        content: [
          { userId: 's1', fullName: 'Ana Real', studentNumber: '1' },
          { userId: 's2', fullName: 'Luis Gómez', studentNumber: '2' },
        ],
        page: 0,
        size: 100,
        totalElements: 2,
        totalPages: 1,
      });
    }
    const accounts = http.expectOne(request =>
      request.url.endsWith('/courses/c1/accounts/balances'),
    );
    expect(accounts.request.params.get('status')).toBe('ACTIVE');
    accounts.flush({ content: [{ studentId: 's2' }], totalPages: 1 });
    await settle();
    expect(
      page()
        .adjustStudents()
        .map(student => student.userId),
    ).toEqual(['s2']);
  });
});
