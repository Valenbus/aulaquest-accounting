import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';

import {
  GenericInput,
  GenericPagination,
  GenericSearchField,
  GenericSegmented,
  GenericSelect,
} from '@2026-p4-fe/ui';

import type {
  BackendCoinsMovement,
  BackendLivesMovement,
} from '../../data-access/accounting-http/backend-accounting.dto';
import {
  itemsToWalletMovements,
  joinWalletTransactions,
  toWalletMovements,
} from '../../data-access/accounting-movements';
import type { CustomRangeProblem, WalletMovement } from '../../data-access/accounting-movements';
import type { BackendXpMovement } from '../../data-access/roadmap-http/roadmap-xp-api.service';
import { WalletMovementsComponent } from './wallet-movements.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import { translateEs } from '../../data-access/accounting.fixtures';

const AT = '2026-10-07T10:00:00';

const coin = (id: string, amount: number, description: string): BackendCoinsMovement => ({
  id,
  amount,
  balanceAfter: 0,
  movementType: amount >= 0 ? 'CHALLENGE_CREDIT' : 'DIRECT_PURCHASE_DEBIT',
  sourceReferenceId: null,
  description,
  createdDatetime: AT,
  reversionOfId: null,
  reversedByEntryId: null,
});

const life = (id: string, quantity: number): BackendLivesMovement => ({
  id,
  quantity,
  livesAfter: 0,
  movementType: 'CHALLENGE_DEDUCT',
  sourceReferenceId: null,
  description: null,
  createdDatetime: AT,
  reversionOfId: null,
  reversedByEntryId: null,
});

describe('WalletMovementsComponent', () => {
  let fixture: ComponentFixture<WalletMovementsComponent>;
  let host: HTMLElement;

  const show = (coins: BackendCoinsMovement[], lives: BackendLivesMovement[] = []): void => {
    fixture.componentRef.setInput('movements', toWalletMovements(coins, lives, translateEs));
    fixture.detectChanges();
  };
  const totals = (coinsEarned: number, coinsSpent: number, livesLost = 0): void => {
    fixture.componentRef.setInput('totals', { coinsEarned, coinsSpent, livesLost });
    fixture.detectChanges();
  };
  const itemMovement = (): WalletMovement[] =>
    itemsToWalletMovements(
      [
        {
          id: 'i-1',
          kindKey: 'accounting.itemLedger.kinds.RESOLVED',
          purchase: false,
          itemName: 'Escudo',
          art: { kind: 'shield', tier: 2 },
          amount: -1,
          unit: 'use',
          orderId: null,
          usesLeft: 1,
          maxUses: 2,
          occurredAt: new Date(),
        },
      ],
      translateEs,
    );

  describe('item movements', () => {
    it('offers the filter and shows the item and its uses in the detail', async () => {
      fixture.componentRef.setInput('movements', itemMovement());
      await fixture.whenStable();
      const element = fixture.nativeElement as HTMLElement;

      element.querySelector<HTMLElement>('.more')?.click();
      await fixture.whenStable();

      expect(element.querySelector('.ico.items')).not.toBeNull();
      expect(element.querySelector('.amount .tpi-sr-only')?.textContent).toContain('uso');
      // The unit is read, not written: the sprite of the item says what moved.
      expect(element.querySelector('.amount generic-item-icon')).not.toBeNull();
      expect(element.querySelector('.detail')?.textContent).toContain('Escudo');
    });
  });

  /** The totals of the period: the coins figures and the summary of lives and XP. */
  const summary = (): string =>
    (host.querySelector('.period')?.textContent ?? '').replace(/\s+/g, ' ').trim();
  const rows = (): number => host.querySelectorAll('li.row').length;
  const emit = (
    directive:
      | typeof GenericInput
      | typeof GenericSearchField
      | typeof GenericSegmented
      | typeof GenericSelect,
    index: number,
    value: string,
  ): void => {
    fixture.debugElement
      .queryAll(By.directive(directive))
      [index].triggerEventHandler('valueChange', value);
    fixture.detectChanges();
  };

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n()],
      imports: [WalletMovementsComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(WalletMovementsComponent);
    host = fixture.nativeElement as HTMLElement;
  });

  it('explains the movements from a help button beside the title, not inside it', () => {
    show([coin('a', 20, 'Quiz')]);

    const trigger = host.querySelector<HTMLButtonElement>('app-help-hint button[aria-haspopup]');

    expect(trigger?.getAttribute('aria-label')).toBe('Ayuda: Movimientos');
    expect(host.querySelector('.title-row #wallet-movements-title')).not.toBeNull();
    expect(host.querySelector('.title-row app-help-hint')).not.toBeNull();
    expect(host.querySelector('h2 app-help-hint')).toBeNull();
  });

  it('shows the period totals of coins and lives', () => {
    show([coin('a', 20, 'Quiz')]);
    totals(120, 500, 1);

    // The totals of Accounting, not the sum of the page.
    expect(summary()).toContain('+120');
    expect(summary()).toContain('−500');
    expect(summary()).toContain('1 vida perdida');
  });

  it('marks a movement worth 0 as "Sin cambios" and only that one', () => {
    show([coin('a', 0, 'Corrección'), coin('b', 20, 'Quiz')]);

    expect(host.querySelectorAll('.row .unchanged').length).toBe(1);
    expect(host.querySelector('.row .unchanged')?.textContent?.trim()).toBe('Sin cambios');
  });

  it('writes a plain zero, not "−-0", when nothing was spent', () => {
    show([coin('a', 20, 'Quiz')]);
    totals(20, 0);

    expect(summary()).toContain('−0');
    expect(summary()).not.toContain('-0');
  });

  it('keeps the period totals when the list is narrowed by the name search', () => {
    show([coin('a', 20, 'Quiz'), coin('b', -500, 'Poción')]);

    totals(20, 500);
    emit(GenericSearchField, 0, 'compra');

    expect(rows()).toBe(1);
    expect(summary()).toContain('+20');
    expect(summary()).toContain('−500');
  });

  it('keeps the period totals when the list is narrowed by resource', () => {
    show([coin('a', 20, 'Quiz'), coin('b', -500, 'Poción')], [life('c', -1)]);

    totals(20, 500, 1);
    emit(GenericSelect, 0, 'lives');

    expect(rows()).toBe(1);
    expect(summary()).toContain('+20');
    expect(summary()).toContain('−500');
  });

  it('only accepts a known resource from the select', () => {
    show([coin('a', 20, 'Quiz')]);

    emit(GenericSelect, 0, 'coins');
    expect(fixture.componentInstance.resource()).toBe('coins');

    emit(GenericSelect, 0, 'gems');
    expect(fixture.componentInstance.resource()).toBe('coins');
  });

  describe('balance of each row', () => {
    const balances = (): string[] =>
      Array.from(host.querySelectorAll('li.row .line .balance')).map(
        balance => balance.textContent?.trim() ?? '',
      );

    it('shows the total balance under each coins movement, 0 included', () => {
      show(
        [
          { ...coin('a', 20, 'Quiz'), balanceAfter: 180, createdDatetime: '2026-10-07T11:00:00' },
          { ...coin('b', -160, 'Poción'), balanceAfter: 0 },
        ],
        [life('c', -1)],
      );

      expect(balances()).toEqual(['Saldo total 180', 'Saldo total 0']);
    });

    it('shows no balance on a movement of lives', () => {
      show([], [life('c', -1)]);

      expect(rows()).toBe(1);
      expect(balances()).toEqual([]);
    });

    it('keeps the balance in the open detail as its own term, not as one more amount', () => {
      show([{ ...coin('a', 20, 'Quiz'), balanceAfter: 180 }]);

      host.querySelector<HTMLElement>('.more')?.click();
      fixture.detectChanges();

      const balance = host.querySelector('.detail dd.balance');
      expect(balance?.textContent?.trim()).toBe('180');
      expect(balance?.parentElement?.querySelector('dt')?.textContent?.trim()).toBe('Saldo total');
    });

    it('announces the coins figures with the rest of the period', () => {
      show([{ ...coin('a', 20, 'Quiz'), balanceAfter: 180 }]);

      const live = host.querySelector('.period[aria-live="polite"]');
      expect(live?.querySelector('.stats')).not.toBeNull();
      expect(live?.querySelector('.summary')).not.toBeNull();
    });

    it('puts the direction last among the filters, so the fields keep their row', () => {
      show([{ ...coin('a', 20, 'Quiz'), balanceAfter: 180 }]);

      expect(host.querySelector('.filters')?.lastElementChild?.tagName.toLowerCase()).toBe(
        'generic-segmented',
      );
    });
  });

  describe('coins figures', () => {
    const stat = (label: string): string =>
      Array.from(host.querySelectorAll('.stats li'))
        .map(item => (item.textContent ?? '').replace(/\s+/g, ' ').trim())
        .find(text => text.startsWith(label)) ?? '';

    it('shows the credited and spent coins of the period, and the reserved ones of today', () => {
      show([coin('a', 20, 'Quiz'), coin('b', -500, 'Poción')]);
      totals(20, 500);
      fixture.componentRef.setInput('reservedCoins', 120);
      fixture.detectChanges();

      expect(stat('Acreditados')).toBe('Acreditados +20 en el período elegido');
      expect(stat('Gastados')).toBe('Gastados −500 en el período elegido');
      expect(stat('Reservados')).toBe('Reservados 120 hoy');
    });

    it('shows 0 reserved coins, and no figure when the course does not say', () => {
      show([coin('a', 20, 'Quiz')]);
      expect(stat('Reservados')).toBe('');

      fixture.componentRef.setInput('reservedCoins', 0);
      fixture.detectChanges();
      expect(stat('Reservados')).toBe('Reservados 0 hoy');
    });

    it('shows zeros for an empty period', () => {
      show([]);
      totals(0, 0);

      expect(stat('Acreditados')).toContain('+0');
      expect(stat('Gastados')).toContain('−0');
    });
  });

  describe('totals of Accounting', () => {
    it('reads a dash, never a 0, while they are not known', () => {
      show([coin('a', 20, 'Quiz')]);

      expect(summary()).toContain('Acreditados —');
      expect(summary()).toContain('Gastados —');
    });

    it('writes the sign of a side an older reversal left below zero', () => {
      show([]);
      totals(-10, -30, -1);

      expect(summary()).toContain('Acreditados −10');
      expect(summary()).toContain('Gastados +30');
      expect(summary()).toContain('0 vidas perdidas');
    });

    it('tells a failure in place, keeps the rows and asks to retry', () => {
      show([coin('a', 20, 'Quiz')]);
      fixture.componentRef.setInput('totalsError', true);
      fixture.detectChanges();
      let retried = 0;
      fixture.componentInstance.totalsRetry.subscribe(() => retried++);

      expect(rows()).toBe(1);
      expect(summary()).not.toContain('Acreditados');
      host.querySelector<HTMLButtonElement>('.totals-failed button')?.click();
      expect(retried).toBe(1);
    });

    it('has none in a list that is not of every movement', () => {
      show([coin('a', -20, 'Subasta')]);
      fixture.componentRef.setInput('showTotals', false);
      fixture.detectChanges();

      expect(host.querySelector('.summary')).toBeNull();
      expect(summary()).not.toContain('Acreditados');
    });
  });

  describe('direction filter', () => {
    const count = (): string => host.querySelector('.count')?.textContent?.trim() ?? '';

    it('offers all, credits and uses, in that order', () => {
      show([coin('a', 20, 'Quiz')]);
      const segmented = fixture.debugElement.query(By.directive(GenericSegmented))
        .componentInstance as GenericSegmented;

      expect(segmented.options().map(option => option.label)).toEqual([
        'Todos',
        'Acreditaciones',
        'Usos',
      ]);
      expect(segmented.label()).toBe('Tipo de operación');
    });

    it('leaves the filtering to who reads the list, as the net coins are of Accounting', () => {
      show([coin('a', 20, 'Quiz'), coin('b', -500, 'Poción')]);

      emit(GenericSegmented, 0, 'credit');

      expect(fixture.componentInstance.direction()).toBe('credit');
      expect(rows()).toBe(2);
      expect(count()).toBe('2 movimientos');
    });

    it('is cleared with the other filters', () => {
      show([coin('a', 20, 'Quiz'), coin('b', -500, 'Poción')]);
      emit(GenericSegmented, 0, 'debit');

      Array.from(host.querySelectorAll<HTMLButtonElement>('.period generic-button button'))
        .find(button => button.textContent?.includes('Limpiar filtros'))
        ?.click();
      fixture.detectChanges();

      expect(fixture.componentInstance.direction()).toBe('all');
      expect(rows()).toBe(2);
    });

    it('only accepts a known direction', () => {
      show([coin('a', 20, 'Quiz')]);

      emit(GenericSegmented, 0, 'credit');
      emit(GenericSegmented, 0, 'gifts');

      expect(fixture.componentInstance.direction()).toBe('credit');
    });
  });

  describe('pagination', () => {
    const many = (count: number): BackendCoinsMovement[] =>
      Array.from({ length: count }, (_, i) => coin(`c${i}`, 1, `Quiz ${i}`));
    const pager = (): GenericPagination | undefined =>
      fixture.debugElement.query(By.directive(GenericPagination))?.componentInstance as
        GenericPagination | undefined;
    const goTo = (page: number): void => {
      fixture.debugElement
        .query(By.directive(GenericPagination))
        .triggerEventHandler('pageChange', page);
      fixture.detectChanges();
    };

    it('shows one page of 20 and pages the rest', () => {
      show(many(25));

      expect(rows()).toBe(20);
      expect(pager()?.total()).toBe(25);

      goTo(1);

      expect(rows()).toBe(5);
    });

    it('keeps the period totals while paging', () => {
      show(many(25));
      totals(25, 0);
      goTo(1);

      expect(summary()).toContain('+25');
    });

    it('has no pager when everything fits in the smallest page', () => {
      show(many(10));

      expect(rows()).toBe(10);
      expect(pager()).toBeUndefined();
    });

    it('goes back to the first page when a filter changes', () => {
      show(many(45));
      goTo(2);

      emit(GenericSearchField, 0, 'desafio');

      expect(pager()?.page()).toBe(0);
      expect(rows()).toBe(20);
    });

    it('keeps the page when the same movements arrive again, as after a reload', () => {
      show(many(45));
      goTo(2);

      show(many(45));

      expect(pager()?.page()).toBe(2);
      expect(rows()).toBe(5);
    });

    it('keeps the page when more movements arrive, as when the XP of Roadmap lands later', () => {
      show(many(45));
      goTo(2);

      show([...many(45), coin('new', 5, 'Bonus')]);

      expect(pager()?.page()).toBe(2);
      expect(rows()).toBe(6);
    });

    it('goes to the last page when the list gets shorter', () => {
      show(many(45));
      goTo(2);

      show(many(30));

      expect(pager()?.page()).toBe(1);
      expect(rows()).toBe(10);
    });

    it('goes back to the first page when the period changes', () => {
      show(many(45));
      goTo(2);

      emit(GenericSelect, 1, '12');

      expect(pager()?.page()).toBe(0);
    });

    it('starts another list (another course or scope) on its first page', () => {
      fixture.componentRef.setInput('listId', 'course-a:all');
      show(many(45));
      goTo(2);

      fixture.componentRef.setInput('listId', 'course-b:all');
      show(many(45));

      expect(pager()?.page()).toBe(0);
    });

    it('says which movements it shows and lets the student pick the page size', () => {
      show(many(25));
      const pagerHost = host.querySelector('generic-pagination')!;

      expect(pagerHost.textContent).toContain('Mostrando');
      expect(pagerHost.textContent).toContain('25');
      // The page-size picker is a generic-select since kit 0.19, not a native <select>.
      expect(pagerHost.querySelector('generic-select')).not.toBeNull();
    });

    it('pages with the size the student picked', () => {
      show(many(25));
      (
        fixture.debugElement.query(By.directive(GenericPagination))
          .componentInstance as GenericPagination
      ).pickPageSize('10');
      fixture.detectChanges();

      expect(rows()).toBe(10);
    });
  });

  describe('a page of the server', () => {
    const serve = (index: number, total: number, count = 20): void => {
      fixture.componentRef.setInput('serverPage', { index, total });
      show(Array.from({ length: count }, (_, i) => coin(`p${index}-${i}`, 1, 'Quiz')));
    };

    it('shows the page as it came and counts what the server counts', () => {
      serve(2, 57, 17);

      const pager = fixture.debugElement.query(By.directive(GenericPagination))
        .componentInstance as GenericPagination;
      expect(rows()).toBe(17);
      expect([pager.page(), pager.total()]).toEqual([2, 57]);
      expect(host.querySelector('.count')?.textContent).toContain('57');
    });

    it('never cuts a page that also lists XP of its stretch of time', () => {
      serve(0, 57, 23);

      expect(rows()).toBe(23);
    });

    it('counts its rows when it is the only page', () => {
      serve(0, 3, 4);

      expect(host.querySelector('.count')?.textContent).toContain('4');
    });

    it('asks for the page the student goes to', () => {
      serve(0, 57);
      const asked: number[] = [];
      fixture.componentInstance.pageRequested.subscribe(page => asked.push(page));

      fixture.debugElement
        .query(By.directive(GenericPagination))
        .triggerEventHandler('pageChange', 1);

      expect(asked).toEqual([1]);
    });

    it('keeps the rows out of reach and the pager in reach while the next one arrives', () => {
      serve(0, 57);
      fixture.componentRef.setInput('refreshing', true);
      fixture.detectChanges();

      expect(rows()).toBe(20);
      expect(host.querySelector<HTMLElement>('ul.list')?.inert).toBe(true);
      expect(host.querySelector('generic-pagination')?.closest('[inert]')).toBeNull();
      expect(host.querySelector('.body')?.getAttribute('aria-busy')).toBe('true');
    });
  });

  describe('custom range', () => {
    const pickCustom = (): void => emit(GenericSelect, 1, 'custom');
    const dateInputs = (): number =>
      fixture.debugElement
        .queryAll(By.directive(GenericInput))
        .filter(input => (input.componentInstance as GenericInput).type() === 'date').length;

    it('offers a custom period with "from" and "to" days', () => {
      show([coin('a', 20, 'Quiz')]);
      expect(dateInputs()).toBe(0);

      pickCustom();

      expect(dateInputs()).toBe(2);
    });

    const problem = (value: CustomRangeProblem): void => {
      fixture.componentRef.setInput('rangeProblem', value);
      fixture.detectChanges();
    };

    it('asks for both days before showing anything', () => {
      show([coin('a', 20, 'Quiz')]);
      pickCustom();
      problem('incomplete');

      expect(host.querySelector('.notice')?.textContent).toContain('Elegí las dos fechas');
      expect(rows()).toBe(0);
      expect(host.querySelector('.summary')).toBeNull();
    });

    it('explains an inverted range', () => {
      show([coin('a', 20, 'Quiz')]);
      pickCustom();
      problem('invalid');

      expect(host.querySelector('.notice')?.textContent).toContain('anterior o igual');
      expect(rows()).toBe(0);
    });

    it('explains a range that ends after today', () => {
      show([coin('a', 20, 'Quiz')]);
      pickCustom();
      problem('future');

      expect(host.querySelector('.notice')?.textContent).toContain('posterior a hoy');
      expect(rows()).toBe(0);
    });

    it('only accepts a known period from the select', () => {
      show([coin('a', 20, 'Quiz')]);
      emit(GenericSelect, 1, '12');
      expect(fixture.componentInstance.period()).toBe('12');

      emit(GenericSelect, 1, '6');
      expect(fixture.componentInstance.period()).toBe('12');
    });

    it('shows the movements of a valid range', () => {
      show([coin('a', 20, 'Quiz')]);
      pickCustom();
      emit(GenericInput, 0, '2026-10-01');
      emit(GenericInput, 1, '2026-10-07');

      expect(fixture.componentInstance.rangeFrom()).toBe('2026-10-01');
      expect(fixture.componentInstance.rangeTo()).toBe('2026-10-07');
      expect(host.querySelector('.notice')).toBeNull();
      expect(rows()).toBe(1);
    });
  });

  describe('truncation notice', () => {
    it('explains that totals and list are incomplete when the movements were cut', () => {
      show([coin('a', 20, 'Quiz')]);
      fixture.componentRef.setInput('truncatedAt', 200);
      fixture.detectChanges();

      expect(host.querySelector('.notice')?.textContent).toContain('200');
    });

    it('shows nothing when nothing was cut', () => {
      show([coin('a', 20, 'Quiz')]);

      expect(host.querySelector('.notice')).toBeNull();
    });
  });

  describe('detail and filters', () => {
    const more = (): HTMLButtonElement | null =>
      host.querySelector<HTMLButtonElement>('li.row button[genericButton]');

    it('groups the movements by day with the net change of the day', () => {
      show([coin('a', 30, 'Quiz'), coin('b', -10, 'Compra')], [life('l', -1)]);

      const day = host.querySelector('.day')?.textContent?.replace(/\s+/g, ' ');
      expect(day).toContain('+20 monedas');
      expect(day).toContain('−1 vida');
    });

    const open = (): void => {
      more()?.click();
      fixture.detectChanges();
    };
    /** Value of a detail line by its label, or undefined when the detail has no such line. */
    const field = (label: string): string | undefined =>
      Array.from(host.querySelectorAll('.detail dt'))
        .find(term => term.textContent?.trim() === label)
        ?.nextElementSibling?.textContent?.replace(/\s+/g, ' ')
        .trim();

    it('opens the detail of a movement with its date and amount', () => {
      show([coin('mov-1', -150, 'Quiz')]);

      open();

      expect(more()?.getAttribute('aria-expanded')).toBe('true');
      // The title already names the kind and where it comes from ("Compra en la tienda"): the
      // detail does not repeat them.
      expect(field('Tipo')).toBeUndefined();
      expect(field('Origen')).toBeUndefined();
      expect(field('Fecha y hora')).toContain('2026');
      expect(field('Monto')).toContain('−150');
      expect(field('Estado')).toBeUndefined();

      open();

      expect(host.querySelector('.detail')).toBeNull();
    });

    it('keeps the detail open when more movements arrive', () => {
      show([coin('mov-1', -150, 'Quiz')]);
      open();

      show([coin('mov-2', 20, 'Bonus'), coin('mov-1', -150, 'Quiz')]);

      expect(host.querySelector('.detail')).not.toBeNull();
      expect(field('Monto')).toContain('−150');
    });

    it('closes the detail when its movement is no longer listed', () => {
      show([coin('mov-1', -150, 'Quiz')]);
      open();

      show([coin('mov-2', 20, 'Bonus')]);

      expect(host.querySelector('.detail')).toBeNull();
    });

    it('tells the page which movement is opened and closed', () => {
      const opened: (string | null)[] = [];
      fixture.componentInstance.opened.subscribe(movement =>
        opened.push(movement?.orderId ?? null),
      );
      show([{ ...coin('p', -150, 'Compra'), sourceReferenceId: 'order-1' }]);

      open();
      open();

      expect(opened).toEqual(['order-1', null]);
    });

    it('shows the item a purchase bought, with its icon and name', () => {
      show([{ ...coin('p', -150, 'Compra'), sourceReferenceId: 'order-1' }]);
      fixture.componentRef.setInput('openItem', { name: 'Escudo épico', kind: 'shield' });
      open();

      expect(field('Ítem adquirido')).toBe('Escudo épico');
      expect(host.querySelector('.detail .item generic-item-icon')).not.toBeNull();
    });

    it('names the item generically when Tienda sends no name', () => {
      show([{ ...coin('p', -150, 'Compra'), sourceReferenceId: 'order-1' }]);
      fixture.componentRef.setInput('openItem', { name: null, kind: 'chest' });
      open();

      expect(field('Ítem adquirido')).toBe('Ítem de la tienda');
    });

    it('holds the place of the item while it loads, and leaves it out when it cannot be read', () => {
      show([{ ...coin('p', -150, 'Compra'), sourceReferenceId: 'order-1' }]);
      fixture.componentRef.setInput('openItemLoading', true);
      open();

      expect(host.querySelector('.detail .item generic-skeleton')).not.toBeNull();

      fixture.componentRef.setInput('openItemLoading', false);
      fixture.detectChanges();

      expect(field('Ítem adquirido')).toBeUndefined();
    });

    it('says the item could not be read instead of leaving the row out', () => {
      show([{ ...coin('p', -150, 'Compra'), sourceReferenceId: 'order-1' }]);
      fixture.componentRef.setInput('openItemFailed', true);
      open();

      expect(field('Ítem adquirido')).toBe('No pudimos leer el ítem');
    });

    it('keeps showing the item when it was read, even if a later read failed', () => {
      show([{ ...coin('p', -150, 'Compra'), sourceReferenceId: 'order-1' }]);
      fixture.componentRef.setInput('openItem', { name: 'Escudo épico', kind: 'shield' });
      fixture.componentRef.setInput('openItemFailed', true);
      open();

      expect(field('Ítem adquirido')).toBe('Escudo épico');
    });

    it('shows a purchase joined with its item as one row, with both amounts', () => {
      const debit = toWalletMovements(
        [{ ...coin('p', -150, 'Compra'), sourceReferenceId: 'order-1' }],
        [],
        translateEs,
      );
      const item = itemsToWalletMovements(
        [
          {
            id: 'i-1',
            kindKey: 'accounting.itemLedger.kinds.ACQUIRED',
            purchase: true,
            itemName: 'Escudo',
            art: { kind: 'shield', tier: 2 },
            amount: 1,
            unit: 'unit',
            orderId: 'ORDER-1',
            transactionRef: 'order:order-1',
            usesLeft: 2,
            maxUses: 2,
            occurredAt: new Date(AT),
          },
        ],
        translateEs,
      );
      fixture.componentRef.setInput(
        'movements',
        joinWalletTransactions([...debit, ...item], translateEs),
      );
      fixture.detectChanges();

      expect(host.querySelectorAll('li.row').length).toBe(1);
      expect(host.querySelector('.name')?.textContent).toContain('Compra en la tienda - Escudo');
      const parts = Array.from(host.querySelectorAll('.line .amount .part')).map(part =>
        part.textContent?.replace(/\s+/g, ' ').trim(),
      );
      expect(parts).toEqual(['−150 monedas', '+1 unidad']);

      open();

      // The item comes from the ledger: no Mercado answer is needed to name it.
      expect(field('Ítem adquirido')).toBe('Escudo');
      // One amount per part; the total balance goes under them.
      expect(host.querySelectorAll('.amount-field dd:not(.balance)').length).toBe(2);
    });

    it('names each bonus beside its amount and explains it in the detail', () => {
      const xp: BackendXpMovement = {
        idAttempt: 'a-1',
        challengeId: 'ch-1',
        nodeId: 'n-1',
        sectionId: 's-1',
        roadmapId: 'r-1',
        xp: 251,
        bonusXp: 1,
        countedInCourse: true,
        resultRevision: 1,
        previousResultRevision: null,
        postPassRepeat: false,
        status: 'APPROVED',
        attemptNumber: 1,
        score: null,
        maxScore: null,
        requiredMinimumsMet: null,
        recordedAt: AT,
      };
      const coins: BackendCoinsMovement[] = [
        { ...coin('c1', 100, 'Quiz'), sourceReferenceId: 'a-1' },
        {
          ...coin('c2', 114, 'Bonus'),
          movementType: 'CHALLENGE_BONUS_CREDIT',
          sourceReferenceId: 'a-1',
        },
      ];
      fixture.componentRef.setInput(
        'movements',
        joinWalletTransactions(
          toWalletMovements(coins, [], translateEs, new Map(), [xp]),
          translateEs,
        ),
      );
      fixture.detectChanges();

      expect(host.querySelectorAll('li.row').length).toBe(1);
      const text = (element: Element | null): string | undefined =>
        element?.textContent?.replace(/\s+/g, ' ').trim();
      const rowParts = Array.from(host.querySelectorAll('.line .amount .part'));
      // What a screen reader hears: the amount and its unit.
      expect(rowParts.map(part => text(part.querySelector('app-resource-amount')))).toEqual([
        '+250 XP',
        '+1 XP de bono',
        '+100 monedas',
        '+114 monedas de bono',
      ]);
      // What the eye sees: a "Bono" tag beside each bonus, hidden from a screen reader.
      expect(rowParts.map(part => text(part.querySelector('.bonus-tag')) ?? null)).toEqual([
        null,
        'Bono',
        null,
        'Bono',
      ]);
      expect(host.querySelector('.bonus-tag')?.getAttribute('aria-hidden')).toBe('true');
      // The tag goes before its amount, so the amounts stay aligned on the right.
      expect(rowParts[1].firstElementChild?.classList.contains('bonus-tag')).toBe(true);

      open();

      expect(field('Bono')).toBe('Por meta diaria o racha');
      const detailTags = Array.from(host.querySelectorAll('.amount-field dd:not(.balance)')).map(
        amount => text(amount.querySelector('.bonus-tag')) ?? null,
      );
      expect(detailTags).toEqual([null, 'Bono', null, 'Bono']);
    });

    it('says nothing about a bonus when the challenge gave none', () => {
      show([coin('credit', 30, 'Quiz')]);
      open();

      expect(field('Bono')).toBeUndefined();
      expect(host.querySelector('.bonus-tag')).toBeNull();
    });

    it('shows no item for a movement that bought nothing', () => {
      show([coin('credit', 30, 'Quiz')]);
      fixture.componentRef.setInput('openItem', { name: 'Escudo épico', kind: 'shield' });
      open();

      expect(field('Ítem adquirido')).toBeUndefined();
    });

    it('colors the amount of the detail green for a credit', () => {
      show([coin('credit', 30, 'Quiz')]);
      open();

      expect(
        host.querySelector('.detail app-resource-amount .amount')?.classList.contains('up'),
      ).toBe(true);
    });

    it('colors every debit red, coins included, in the row and in the detail', () => {
      show([coin('debit', -150, 'Compra')]);
      open();

      expect(
        host.querySelector('.detail app-resource-amount .amount')?.classList.contains('down'),
      ).toBe(true);
      expect(
        host.querySelector('li.row .line app-resource-amount .amount')?.classList.contains('down'),
      ).toBe(true);
    });

    it('marks the row as open, so its own amount gives way to the one in the detail', () => {
      show([coin('mov-1', -150, 'Quiz')]);
      const row = (): Element | null => host.querySelector('li.row');

      const amount = (): Element => row()!.querySelector('.amount')!;

      expect(row()?.classList.contains('open')).toBe(false);
      expect(getComputedStyle(amount()).visibility).toBe('visible');

      open();

      // Hidden, not removed: the line keeps its height and the detail shows the amount instead.
      expect(row()?.classList.contains('open')).toBe(true);
      expect(getComputedStyle(amount()).visibility).toBe('hidden');
    });

    it('shows no id and no backend description, in the row or in the detail', () => {
      show([coin('mov-1', -150, 'Coin hold 3cd62bbc-fd1f-4ab9-abdd confirmed')]);
      open();

      const text = host.textContent ?? '';

      expect(text).not.toContain('mov-1');
      expect(text).not.toContain('3cd62bbc');
      expect(text).not.toContain('Coin hold');
      expect(host.querySelector('code')).toBeNull();
    });

    it('shows the state only when the movement was reverted', () => {
      show([{ ...coin('a', -150, 'Quiz'), reversedByEntryId: 'entry-1' }]);
      open();

      expect(field('Estado')).toBe('Revertido');
    });

    it('opens the detail of the starting lives with no origin', () => {
      show([], [{ ...life('l', 3), movementType: 'INITIAL_CREDIT' }]);
      open();

      expect(field('Origen')).toBeUndefined();
      expect(field('Fecha y hora')).toContain('2026');
    });

    it('shows only the time under the title, since the day heads its group', () => {
      show([coin('mov-1', -150, 'Quiz')]);

      const meta = host.querySelector('li.row .meta')?.textContent?.trim() ?? '';
      expect(meta).not.toContain('·');
      expect(meta).toMatch(/\d{1,2}:\d{2}/);
    });

    it('offers to clear the filters only while a filter narrows the list', () => {
      show([coin('a', 30, 'Quiz')], [life('l', -1)]);
      const clear = (): HTMLButtonElement | undefined =>
        Array.from(host.querySelectorAll<HTMLButtonElement>('.period generic-button button')).find(
          button => button.textContent?.includes('Limpiar filtros'),
        );
      expect(clear()).toBeUndefined();

      emit(GenericSelect, 0, 'lives');
      clear()?.click();
      fixture.detectChanges();

      expect(fixture.componentInstance.resource()).toBe('all');
      expect(rows()).toBe(2);
    });
  });
});
