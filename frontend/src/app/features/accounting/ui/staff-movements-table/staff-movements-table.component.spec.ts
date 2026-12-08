import { ComponentFixture, TestBed } from '@angular/core/testing';
import { vi } from 'vitest';

import { provideFakeI18n } from '../../../../core/i18n/i18n-testing';
import { FakeResizeObserver } from '../../../../core/testing/fake-resize-observer';
import { toStaffMovements, type BackendStaffMovement } from '../../data-access/staff-economy';
import {
  StaffMovementsTableComponent,
  type StaffMovementRow,
} from './staff-movements-table.component';

const coins = (
  id: string,
  over: Partial<NonNullable<BackendStaffMovement['coins']>>,
  requestedByRole: string | null = null,
): BackendStaffMovement => ({
  resource: 'COINS',
  studentId: 's1',
  coins: {
    id,
    amount: 150,
    balanceAfter: 1180,
    movementType: 'CHALLENGE_CREDIT',
    sourceReferenceId: 'ATTEMPT-1',
    description: 'internal 3cd62bbc',
    createdDatetime: '2026-10-08T21:47:00Z',
    reversionOfId: null,
    reversedByEntryId: null,
    ...over,
  },
  lives: null,
  item: null,
  requestedByRole,
});

const rows = (movements: BackendStaffMovement[]): StaffMovementRow[] =>
  toStaffMovements(movements).map(movement => ({
    ...movement,
    student: 'Pérez, J.',
    studentNumber: '45678',
    title: 'Desafío resuelto',
    sale: null,
  }));

describe('StaffMovementsTableComponent', () => {
  let fixture: ComponentFixture<StaffMovementsTableComponent>;

  async function render(movements: StaffMovementRow[]): Promise<HTMLElement> {
    await TestBed.configureTestingModule({
      imports: [StaffMovementsTableComponent],
      providers: [provideFakeI18n({ 'accounting.staffEconomy.legajo': 'Legajo {{ number }}' })],
    }).compileComponents();
    fixture = TestBed.createComponent(StaffMovementsTableComponent);
    fixture.componentRef.setInput('movements', movements);
    fixture.componentRef.setInput('challengeTitles', new Map([['attempt-1', 'Práctico 3']]));
    await fixture.whenStable();
    return fixture.nativeElement as HTMLElement;
  }

  const moreButtons = (host: HTMLElement): HTMLButtonElement[] =>
    Array.from(host.querySelectorAll<HTMLButtonElement>('button.more'));

  async function open(host: HTMLElement, index: number): Promise<void> {
    moreButtons(host)[index].click();
    await fixture.whenStable();
  }

  it('shows who and what, with no action besides opening the detail', async () => {
    const host = await render(rows([coins('c1', {})]));
    const text = host.textContent ?? '';
    expect(text).toContain('Pérez, J.');
    expect(text).toContain('Legajo 45678');
    expect(text).toContain('+150');
    expect(host.querySelectorAll('tbody button').length).toBe(1);
    expect(moreButtons(host)[0].getAttribute('aria-expanded')).toBe('false');
  });

  it('puts a decorative avatar beside the name, and the legajo under it only when there is one', async () => {
    const [withNumber] = rows([coins('c1', {})]);
    const host = await render([withNumber, { ...withNumber, id: 'row-2', studentNumber: null }]);
    const cells = Array.from(host.querySelectorAll('.who'));
    expect(cells.length).toBe(2);
    for (const cell of cells) {
      expect(cell.querySelector('generic-avatar')?.getAttribute('aria-hidden')).toBe('true');
      expect(cell.querySelector('.student')?.textContent?.trim()).toBe('Pérez, J.');
    }
    expect(cells[0].querySelector('.file-number')?.textContent?.trim()).toBe('Legajo 45678');
    expect(cells[1].querySelector('.file-number')).toBeNull();
  });

  it('shows the chip and the title of a movement in one column', async () => {
    const host = await render(rows([coins('c1', {})]));
    const headers = Array.from(host.querySelectorAll('thead th')).map(
      th => th.textContent?.trim() ?? '',
    );
    expect(headers).toContain('accounting.staffEconomy.col.movement');
    expect(headers).not.toContain('accounting.staffEconomy.col.type');
    expect(headers).not.toContain('accounting.staffEconomy.col.detail');
    const cell = host.querySelector('.movement');
    expect(cell?.querySelector('generic-badge')?.textContent).toContain(
      'accounting.staffEconomy.chip.challenge',
    );
    expect(cell?.querySelector('.title')?.textContent).toContain('Desafío resuelto');
  });

  it('shows the coins balance after each transaction, and says when it has none', async () => {
    const itemRow: BackendStaffMovement = {
      resource: 'ITEMS',
      studentId: 's1',
      coins: null,
      lives: null,
      requestedByRole: null,
      item: {
        id: 'i1',
        itemInstanceId: 'x-1',
        itemName: 'Escudo',
        itemType: 'SHIELD',
        movementType: 'ACQUIRED',
        remainingUsesAfter: 1,
        maxCharges: 1,
        challengeId: null,
        orderId: 'o-9',
        createdDatetime: '2026-10-08T21:47:00Z',
      },
    };
    const host = await render(rows([coins('c1', {}), coins('c2', { balanceAfter: 0 }), itemRow]));
    const headers = Array.from(host.querySelectorAll('thead th')).map(
      th => th.textContent?.trim() ?? '',
    );
    expect(headers.indexOf('accounting.staffEconomy.col.balance')).toBe(
      headers.indexOf('accounting.staffEconomy.col.out') + 1,
    );
    const balances = Array.from(host.querySelectorAll('tbody tr')).map(
      tr => tr.querySelector('.balance')?.textContent?.trim() ?? '',
    );
    expect(balances).toEqual(['1.180', '0', '—']);
    const none = host.querySelectorAll('tbody tr')[2];
    expect(none.querySelector('.balance')?.getAttribute('aria-hidden')).toBe('true');
    expect(none.querySelector('.balance + .tpi-sr-only')?.textContent).toContain(
      'accounting.staffEconomy.balanceNone',
    );
  });

  it('stacks the amounts of a row in two lines, the coins on top, whatever came first', async () => {
    const [debit] = toStaffMovements([
      coins('c1', { amount: -50, movementType: 'DIRECT_PURCHASE_DEBIT', sourceReferenceId: 'o-1' }),
    ]);
    const itemRow: BackendStaffMovement = {
      resource: 'ITEMS',
      studentId: 's1',
      coins: null,
      lives: null,
      requestedByRole: null,
      item: {
        id: 'i1',
        itemInstanceId: 'x-1',
        itemName: 'Escudo',
        itemType: 'SHIELD',
        movementType: 'ACQUIRED',
        remainingUsesAfter: 1,
        maxCharges: 1,
        challengeId: null,
        orderId: 'o-1',
        createdDatetime: '2026-10-08T21:47:00Z',
      },
    };
    // The item heads this row and the coins are its leg: the coins still go on top.
    const [joined, single] = rows([itemRow, coins('c2', {})]);
    const host = await render([
      { ...joined, id: 'row-1', legs: [debit] },
      { ...single, id: 'row-2' },
    ]);
    const side = (id: string, which: 'in' | 'out'): string[] =>
      Array.from(
        host.querySelectorAll(`tr:has([id="more-${id}"]) [data-side="${which}"] .amount-line`),
      ).map(line => line.textContent?.replace(/\s+/g, ' ').trim() ?? '');
    const dash = (id: string, which: 'in' | 'out'): string =>
      host
        .querySelector(`tr:has([id="more-${id}"]) [data-side="${which}"]`)
        ?.textContent?.replace(/\s+/g, ' ')
        .trim() ?? '';

    // The purchase: the item came in, the coins went out.
    expect(side('row-1', 'in').join('|')).toContain('+1');
    expect(side('row-1', 'in').length).toBe(1);
    expect(side('row-1', 'out').join('|')).toContain('−50');
    expect(side('row-1', 'out').length).toBe(1);
    // A credit: the coins came in, and nothing went out.
    expect(side('row-2', 'in').join('|')).toContain('+150');
    expect(side('row-2', 'out')).toEqual([]);
    expect(dash('row-2', 'out')).toContain('—');
    expect(dash('row-2', 'out')).toContain('accounting.staffEconomy.amountNone.out');
  });

  it('stacks the amounts of one side in two lines, the coins on top', async () => {
    const [lifeCredit] = toStaffMovements([
      {
        resource: 'LIVES',
        studentId: 's1',
        coins: null,
        requestedByRole: null,
        item: null,
        lives: {
          id: 'l1',
          quantity: 1,
          livesAfter: 3,
          movementType: 'LIFE_PURCHASE_CREDIT',
          sourceReferenceId: 'o-1',
          description: null,
          createdDatetime: '2026-10-08T21:47:00Z',
          reversionOfId: null,
          reversedByEntryId: null,
        },
      },
    ]);
    const [single] = rows([coins('c2', {})]);
    const host = await render([{ ...single, id: 'row-1', legs: [lifeCredit] }]);
    const lines = Array.from(host.querySelectorAll('[data-side="in"] .amount-line')).map(
      line => line.textContent?.replace(/\s+/g, ' ').trim() ?? '',
    );
    expect(lines.length).toBe(2);
    expect(lines[0]).toContain('+150');
    expect(lines[1]).toContain('+1');
  });

  it('shows the time of Argentina on a 24-hour clock, whatever the zone of the browser', async () => {
    const host = await render(rows([coins('c1', {})]));
    expect(host.querySelector('.date')?.textContent?.trim()).toBe('08/10/2026 18:47');
  });

  it('never shows an id or the free text of a movement that is not a reversal', async () => {
    const host = await render(rows([coins('c1', {})]));
    await open(host, 0);
    const text = host.textContent ?? '';
    expect(text).not.toContain('3cd62bbc');
    expect(text).not.toContain('ATTEMPT-1');
    expect(text).not.toContain('coins-c1');
  });

  it('opens one detail at a time, named by the button, with the challenge from Motor', async () => {
    const host = await render(rows([coins('c1', {}), coins('c2', {})]));
    const opened: (StaffMovementRow | null)[] = [];
    fixture.componentInstance.opened.subscribe(row => opened.push(row));

    await open(host, 0);
    expect(moreButtons(host)[0].getAttribute('aria-expanded')).toBe('true');
    const panel = moreButtons(host)[0].getAttribute('aria-controls') ?? '';
    expect(host.querySelector(`[id="${panel}"]`)?.textContent).toContain('Práctico 3');

    await open(host, 1);
    expect(moreButtons(host)[0].getAttribute('aria-expanded')).toBe('false');
    expect(opened.map(row => row?.id)).toEqual(['coins-c1', 'coins-c2']);
  });

  it('shows "Entrada", "Salida" and "Saldo" in the detail grid, as the columns do', async () => {
    const host = await render(rows([coins('c1', {})]));
    await open(host, 0);
    const panel = moreButtons(host)[0].getAttribute('aria-controls') ?? '';
    const detail = host.querySelector(`[id="${panel}"]`);
    const text = detail?.querySelector('generic-data-list')?.textContent ?? '';
    const labels = ['in', 'out', 'balance'].map(key => `accounting.staffEconomy.col.${key}`);
    expect(labels.map(label => text.indexOf(label))).toEqual(
      [...labels.map(label => text.indexOf(label))].sort((a, b) => a - b),
    );
    expect(labels.every(label => text.includes(label))).toBe(true);
    expect(text).toContain('+150');
    expect(text).toContain('accounting.staffEconomy.amountNone.out');
    expect(text).toContain('1.180');
    expect(text).not.toContain('accounting.movements.detail.amount');
    expect(text).not.toContain('accounting.staffEconomy.detail.balanceAfter');
    // "Ver historial" is a bordered button that closes the line under the data, on the right.
    const button = detail?.querySelector('.detail-foot > button.student-action');
    expect(button?.getAttribute('variant')).toBe('secondary');
    expect(detail?.querySelector('.detail-foot')?.lastElementChild).toBe(button);
    expect(detail?.querySelector('generic-data-list button')).toBeNull();
  });

  it('reads the item of a plain purchase once, and the chest apart from what it gave', async () => {
    const [debit] = toStaffMovements([
      coins('c1', { amount: -50, movementType: 'DIRECT_PURCHASE_DEBIT', sourceReferenceId: 'o-1' }),
    ]);
    const [shield] = toStaffMovements([
      {
        resource: 'ITEMS',
        studentId: 's1',
        coins: null,
        lives: null,
        requestedByRole: null,
        item: {
          id: 'i1',
          itemInstanceId: 'x-1',
          itemName: 'Escudo',
          itemType: 'SHIELD',
          movementType: 'ACQUIRED',
          remainingUsesAfter: 1,
          maxCharges: 1,
          challengeId: null,
          orderId: 'o-1',
          createdDatetime: '2026-10-08T21:47:00Z',
        },
      },
    ]);
    const [purchase] = rows([coins('c1', {})]);
    const host = await render([
      {
        ...purchase,
        ...debit,
        id: 'row-1',
        sale: { itemName: 'Escudo', units: 1 },
        legs: [shield],
      },
      {
        ...purchase,
        ...debit,
        id: 'row-2',
        sale: { itemName: 'Cofre de hierro', units: 1, orderKind: 'CHEST' },
        legs: [shield],
      },
    ]);
    const count = (index: number, key: string): number => {
      const panel = moreButtons(host)[index].getAttribute('aria-controls') ?? '';
      const text = host.querySelector(`[id="${panel}"]`)?.textContent ?? '';
      return text.split(key).length - 1;
    };

    await open(host, 0);
    expect(count(0, 'accounting.movements.detail.item')).toBe(1);
    // A chest: "Cofre" for what was bought, "Ítem obtenido" for what it gave; never "adquirido".
    await open(host, 1);
    expect(count(1, 'accounting.movements.detail.item')).toBe(0);
    expect(count(1, 'accounting.staffEconomy.detail.chest')).toBe(1);
    expect(count(1, 'accounting.staffEconomy.detail.obtained')).toBe(1);
  });

  it('shows an entry of 0 in the detail, which neither side of the row shows', async () => {
    const zeroLife: BackendStaffMovement = {
      resource: 'LIVES',
      studentId: 's1',
      coins: null,
      requestedByRole: null,
      item: null,
      lives: {
        id: 'l0',
        quantity: 0,
        livesAfter: 3,
        movementType: 'CHALLENGE_LOSS_ADJUSTMENT_CREDIT',
        sourceReferenceId: 'ATTEMPT-1',
        description: null,
        createdDatetime: '2026-10-08T21:47:00Z',
        reversionOfId: null,
        reversedByEntryId: null,
      },
    };
    const host = await render(rows([zeroLife, coins('c1', {})]));
    expect(host.querySelectorAll('tbody tr [data-side] .amount-line').length).toBe(1);

    await open(host, 0);
    const panel = moreButtons(host)[0].getAttribute('aria-controls') ?? '';
    const text = host.querySelector(`[id="${panel}"]`)?.textContent ?? '';
    expect(text).toContain('accounting.staffEconomy.detail.unchanged');
    expect(text.replace(/\s+/g, ' ')).toContain('0 accounting.movements.units.lifeOther');

    // A movement that moved something has nothing to add there.
    await open(host, 1);
    const other = moreButtons(host)[1].getAttribute('aria-controls') ?? '';
    expect(host.querySelector(`[id="${other}"]`)?.textContent).not.toContain(
      'accounting.staffEconomy.detail.unchanged',
    );
  });

  it('puts the reason of a manual adjustment last, so no datum is left alone in its row', async () => {
    const [manual] = rows([
      coins('m1', { movementType: 'MANUAL_GRANT_CREDIT', description: 'Participación' }),
    ]);
    const host = await render([{ ...manual, reason: 'Participación en clase' }]);
    await open(host, 0);
    const panel = moreButtons(host)[0].getAttribute('aria-controls') ?? '';
    const text = host.querySelector(`[id="${panel}"]`)?.textContent ?? '';
    const reason = text.indexOf('accounting.staffEconomy.detail.reason');
    expect(reason).toBeGreaterThan(text.indexOf('accounting.movements.detail.date'));
    expect(reason).toBeGreaterThan(text.indexOf('Pérez, J.'));
  });

  it('keeps the detail open when the same movements arrive again', async () => {
    const movements = rows([coins('c1', {}), coins('c2', {})]);
    const host = await render(movements);
    await open(host, 0);

    fixture.componentRef.setInput(
      'movements',
      movements.map(movement => ({ ...movement, title: 'Escudo ×2' })),
    );
    await fixture.whenStable();
    expect(moreButtons(host)[0].getAttribute('aria-expanded')).toBe('true');

    fixture.componentRef.setInput('movements', rows([coins('c3', {})]));
    await fixture.whenStable();
    expect(moreButtons(host)[0].getAttribute('aria-expanded')).toBe('false');
  });

  it('names the author of a manual adjustment, or their role when they are not in the course', async () => {
    const manual = (id: string): BackendStaffMovement => ({
      ...coins(id, { movementType: 'MANUAL_GRANT_CREDIT', description: 'Participación' }, 'ADMIN'),
      requestedBy: 'p-1',
    });
    const [named, unnamed] = rows([manual('m1'), manual('m2')]);
    const host = await render([{ ...named, requester: 'Docente, Ana' }, unnamed]);
    const detail = (index: number): string => {
      const panel = moreButtons(host)[index].getAttribute('aria-controls') ?? '';
      return host.querySelector(`[id="${panel}"]`)?.textContent ?? '';
    };

    await open(host, 0);
    expect(detail(0)).toContain('Participación');
    expect(detail(0)).toContain('accounting.staffEconomy.detail.madeBy');
    expect(detail(0)).toContain('Docente, Ana');
    expect(detail(0)).not.toContain('p-1');

    await open(host, 1);
    expect(detail(1)).toContain('accounting.staffEconomy.detail.role.ADMIN');
  });

  it('jumps from a reversal to its original when both are on the page', async () => {
    const host = await render(
      rows([
        coins(
          'r1',
          {
            movementType: 'COINS_REVERSAL',
            amount: -150,
            description: 'Entrega duplicada',
            reversionOfId: 'c1',
          },
          'PROFESSOR',
        ),
        coins('c1', { reversedByEntryId: 'r1' }),
      ]),
    );
    await open(host, 0);
    expect(host.textContent).toContain('Entrega duplicada');

    const link = Array.from(host.querySelectorAll<HTMLButtonElement>('.linked button'))[0];
    link.click();
    await fixture.whenStable();
    expect(moreButtons(host)[1].getAttribute('aria-expanded')).toBe('true');
  });

  it('keeps the text without the link when the other end is on another page', async () => {
    const host = await render(rows([coins('c1', { reversedByEntryId: 'elsewhere' })]));
    await open(host, 0);
    expect(host.querySelector('.linked')).not.toBeNull();
    expect(host.querySelector('.linked button')).toBeNull();
  });

  it('asks for every movement of the student from the detail of a row', async () => {
    const host = await render(rows([coins('c1', {})]));
    const picked: StaffMovementRow[] = [];
    fixture.componentInstance.studentPicked.subscribe(row => picked.push(row));
    await open(host, 0);

    const button = host.querySelector<HTMLButtonElement>('button.student-action');
    expect(button?.textContent).toContain('accounting.staffEconomy.history.open');
    expect(button?.getAttribute('aria-haspopup')).toBe('dialog');
    button?.click();
    expect(picked.map(row => row.studentId)).toEqual(['s1']);
  });

  describe('by the width of the table', () => {
    /** The kit table makes observers of its own: keep them all, to find the one of the host. */
    const observers: FakeResizeObserver[] = [];

    class TrackedResizeObserver extends FakeResizeObserver {
      constructor(callback: ResizeObserverCallback) {
        super(callback);
        observers.push(this);
      }
    }

    beforeEach(() => {
      observers.length = 0;
      vi.stubGlobal('ResizeObserver', TrackedResizeObserver);
    });

    afterEach(() => vi.unstubAllGlobals());

    async function resize(host: HTMLElement, width: number): Promise<void> {
      Object.defineProperty(host, 'clientWidth', { configurable: true, value: width });
      for (const observer of observers.filter(o => o.observed.includes(host))) observer.report();
      await fixture.whenStable();
    }

    const headers = (host: HTMLElement): string[] =>
      Array.from(host.querySelectorAll('thead th')).map(th => th.textContent?.trim() ?? '');

    it('splits the date in two lines, the day over the time', async () => {
      const host = await render(rows([coins('c1', {})]));
      expect(host.querySelector('.date .time')?.textContent?.trim()).toBe('18:47');
    });

    it('shows every column while there is room', async () => {
      const host = await render(rows([coins('c1', {})]));
      await resize(host, 1200);
      expect(headers(host)).toContain('accounting.staffEconomy.col.in');
      expect(headers(host)).toContain('accounting.staffEconomy.col.out');
      expect(moreButtons(host)[0].querySelector('.tpi-sr-only')).toBeNull();
    });

    it('keeps "Entrada" and "Salida" apart beside the cards of a desktop, the chevron alone', async () => {
      const host = await render(rows([coins('c1', {})]));
      // About what the table gets in a 1400px window, beside the column of the cards.
      await resize(host, 850);
      expect(headers(host)).toContain('accounting.staffEconomy.col.in');
      expect(headers(host)).toContain('accounting.staffEconomy.col.out');
      expect(headers(host)).not.toContain('accounting.staffEconomy.col.amount');
      // The button still says what it does, to a screen reader.
      expect(moreButtons(host)[0].querySelector('.tpi-sr-only')?.textContent).toContain(
        'accounting.movements.more',
      );
    });

    it('drops the avatar with the same width the columns follow', async () => {
      const host = await render(rows([coins('c1', {})]));
      await resize(host, 900);
      expect(host.classList.contains('no-avatar')).toBe(false);
      await resize(host, 750);
      expect(host.classList.contains('no-avatar')).toBe(true);
      expect(host.classList.contains('narrow')).toBe(false);
    });

    it('in the list of one student styles the layout its columns use, not the width of the box', async () => {
      const host = await render(rows([coins('c1', {})]));
      fixture.componentRef.setInput('showStudent', false);
      // 450px of box is a phone for the page, but without the student column it holds the tablet
      // layout: the stylesheet must not give the title the width of a phone.
      await resize(host, 450);
      expect(headers(host)).toContain('accounting.staffEconomy.col.amount');
      expect(headers(host)).toContain('accounting.staffEconomy.col.date');
      expect(host.classList.contains('narrow')).toBe(false);
      await resize(host, 300);
      expect(host.classList.contains('narrow')).toBe(true);
    });

    it('on a tablet joins what came in and what went out in one column', async () => {
      const host = await render(rows([coins('c1', {}), coins('c2', { amount: -40 })]));
      await resize(host, 600);
      expect(headers(host)).toContain('accounting.staffEconomy.col.amount');
      expect(headers(host)).not.toContain('accounting.staffEconomy.col.in');
      expect(headers(host)).toContain('accounting.staffEconomy.col.date');
      expect(headers(host)).toContain('accounting.staffEconomy.col.movement');
      const text = host.querySelector('tbody')?.textContent ?? '';
      expect(text).toContain('+150');
      expect(text).toContain('−40');
    });

    it('on a phone puts the day under the student and keeps the movement column', async () => {
      const host = await render(rows([coins('c1', {})]));
      await resize(host, 360);
      expect(headers(host)).toEqual([
        'accounting.staffEconomy.col.student',
        'accounting.staffEconomy.col.movement',
        'accounting.staffEconomy.col.amount',
        '',
      ]);
      const summary = host.querySelector('.summary');
      expect(summary?.querySelector('.summary-head')?.textContent?.trim()).toBe('Pérez, J.');
      expect(summary?.querySelector('.summary-date')?.textContent?.trim()).toBe('08/10/2026');
      expect(host.querySelector('.movement generic-badge')).not.toBeNull();
      expect(host.querySelector('.movement .title')?.textContent).toContain('Desafío resuelto');

      await open(host, 0);
      const detail = host.querySelector('[id="movement-coins-c1"]')?.textContent ?? '';
      expect(detail).toContain('Desafío resuelto');
      expect(detail).toContain('08/10/2026 18:47');
      expect(detail).toContain('1.180');
    });
  });

  it('leaves the student out of a list of one student, with its own ids', async () => {
    await TestBed.configureTestingModule({
      imports: [StaffMovementsTableComponent],
      providers: [provideFakeI18n()],
    }).compileComponents();
    fixture = TestBed.createComponent(StaffMovementsTableComponent);
    fixture.componentRef.setInput('movements', rows([coins('c1', {})]));
    fixture.componentRef.setInput('showStudent', false);
    fixture.componentRef.setInput('idPrefix', 'history-');
    await fixture.whenStable();
    const host = fixture.nativeElement as HTMLElement;

    expect(host.textContent).not.toContain('Pérez, J.');
    await open(host, 0);
    expect(moreButtons(host)[0].id).toBe('history-more-coins-c1');
    expect(host.querySelector('[id="history-movement-coins-c1"]')).not.toBeNull();
    expect(host.querySelector('.student-action')).toBeNull();
    expect(host.textContent).not.toContain('Pérez, J.');
  });
});
