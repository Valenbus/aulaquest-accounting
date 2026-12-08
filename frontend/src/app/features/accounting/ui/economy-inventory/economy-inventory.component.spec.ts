import { signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { provideRouter } from '@angular/router';
import { vi } from 'vitest';

import {
  GenericFilter,
  GenericPagination,
  GenericSearchField,
  GenericSelect,
} from '@2026-p4-fe/ui';

import { COURSES_FIXTURE } from '../../data-access/accounting.fixtures';
import type { BackendEquipSelectionItem } from '../../data-access/accounting-http/backend-accounting.dto';
import type { AccountingItem, CourseAccounting } from '../../data-access/accounting.models';
import { unitIds, type BagRow } from '../../data-access/equip-layout';
import type { WalletMovement } from '../../data-access/accounting-movements';
import { EconomyInventoryComponent } from './economy-inventory.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import { OverlayFocusDirective } from '../../../../core/a11y/overlay-focus.directive';
import { MascotVisibilityService } from '../../../../core/mascot/mascot-visibility.service';
import type { MascotKind } from '../../../../core/mascot/mascot.models';

/** One movement of the items, so the panel has something to open the full list for. */
const LEDGER_ENTRY: WalletMovement = {
  id: 'm-1',
  resource: 'items',
  amount: 1,
  title: 'Escudo',
  auction: false,
  reversed: false,
  orderId: 'o-1',
  item: {
    id: 'm-1',
    kindKey: 'accounting.itemLedger.kinds.ACQUIRED',
    purchase: true,
    itemName: 'Escudo',
    art: { kind: 'shield', tier: 2 },
    amount: 1,
    unit: 'unit',
    orderId: 'o-1',
    usesLeft: 2,
    maxUses: 2,
    occurredAt: new Date('2026-10-27T10:15:00Z'),
  },
  occurredAt: new Date('2026-10-27T10:15:00Z'),
};

describe('EconomyInventoryComponent', () => {
  let fixture: ComponentFixture<EconomyInventoryComponent>;
  let host: HTMLElement;
  let selection: ReturnType<typeof vi.fn<(items: BackendEquipSelectionItem[]) => void>>;
  const [course] = COURSES_FIXTURE;
  const appMascot = signal<MascotKind>('ROBOT');

  const show = (value: CourseAccounting): void => {
    fixture.componentRef.setInput('course', value);
    fixture.detectChanges();
  };
  /** The popup of the picked item; the overlay draws it outside the component. */
  const popup = (): HTMLElement | null => document.querySelector<HTMLElement>('.popup');
  const popupText = (): string => (popup()?.textContent ?? '').replace(/\s+/g, ' ');
  /** What the screen shows, the popup included. */
  const text = (): string => `${(host.textContent ?? '').replace(/\s+/g, ' ')} ${popupText()}`;
  /** Names of the tiles, without the exam line every item that goes into exams adds. */
  const titles = (selector: string): string[] =>
    Array.from(host.querySelectorAll(`${selector} app-accounting-item-slot button`)).map(tile =>
      (tile.getAttribute('title') ?? '').replace(' · También sirve en exámenes', ''),
    );
  const rows = (): Element[] => Array.from(host.querySelectorAll('.compartment'));
  const poolTile = (name: string): HTMLButtonElement | null =>
    host.querySelector<HTMLButtonElement>(
      `.catalog app-accounting-item-slot button[title^="${name}"]`,
    );
  const press = (label: string): void => {
    Array.from(document.querySelectorAll<HTMLButtonElement>('.popup generic-button button'))
      .find(button => button.textContent?.includes(label))
      ?.click();
    fixture.detectChanges();
  };
  const click = (element: HTMLElement | null | undefined): void => {
    element?.click();
    fixture.detectChanges();
  };
  /** Fires an output of the nth kit component of a type, as a user of it would. */
  const emit = (type: unknown, output: string, value: unknown, index = 0): void => {
    fixture.debugElement
      .queryAll(By.directive(type as never))
      [index].triggerEventHandler(output, value);
    fixture.detectChanges();
  };
  const poolNames = (): string[] =>
    Array.from(host.querySelectorAll('.pool app-accounting-item-slot button')).map(
      tile => (tile.getAttribute('title') ?? '').split(':')[0].split(' · ')[0],
    );
  const filterButton = (): HTMLButtonElement | null =>
    host.querySelector<HTMLButtonElement>('app-inventory-filters .tpi-popover-trigger');
  /** Opens the panel of the filter button, if it is closed, as the student does. */
  const openFilters = (): void => {
    if (filterButton()?.getAttribute('aria-expanded') !== 'true') click(filterButton());
  };
  /** The nth titled group of the filter panel: 0 is "Dónde sirve", 1 is "Tipo". The overlay draws
   * the panel outside the component. */
  const group = (index: number): Element | undefined => {
    openFilters();
    return document.querySelectorAll('.panel fieldset.group')[index];
  };
  /** The options of a group as "label (count)", in order. */
  const options = (index: number): string[] =>
    Array.from(group(index)?.querySelectorAll('generic-checkbox') ?? []).map(box =>
      (box.textContent ?? '').replace(/\s+/g, ' ').trim(),
    );
  /** Checks or unchecks the option of the filter panel that starts with `label`. */
  const check = (label: string): void => {
    openFilters();
    const box = Array.from(
      document.querySelectorAll('.panel fieldset.group generic-checkbox'),
    ).find(element => (element.textContent ?? '').trim().startsWith(label));
    click(box?.querySelector<HTMLInputElement>('input'));
  };
  const filterComponent = (): GenericFilter =>
    fixture.debugElement.query(By.directive(GenericFilter)).componentInstance as GenericFilter;
  const sortSelect = (): GenericSelect =>
    fixture.debugElement.query(By.directive(GenericSelect)).componentInstance as GenericSelect;
  const searchField = (): GenericSearchField =>
    fixture.debugElement.query(By.directive(GenericSearchField))
      .componentInstance as GenericSearchField;
  /** The "Limpiar" button inside the open panel of the filter button. */
  const panelClear = (): HTMLButtonElement | null => {
    openFilters();
    return document.querySelector<HTMLButtonElement>('.panel .footer generic-button button');
  };
  /** What the bar says about how many items are left. */
  const resultCount = (): string =>
    host.querySelector('app-inventory-filters [role="status"]')?.textContent?.trim() ?? '';
  const freeSlots = (row: number): HTMLButtonElement[] =>
    Array.from(rows()[row].querySelectorAll<HTMLButtonElement>('generic-item-slot button'));
  const doubleClick = (element: HTMLElement | null): void => {
    element?.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
    fixture.detectChanges();
  };
  const item = (id: string, extra: Partial<AccountingItem> = {}): AccountingItem => ({
    id,
    name: id,
    art: { kind: 'chest', tier: 1 },
    scope: 'ALL',
    quantity: 1,
    ...extra,
  });
  /** An item as Accounting reports it EQUIPPED: every unit in `row`. */
  const equippedIn = (equipped: AccountingItem, row: BagRow): AccountingItem => ({
    ...equipped,
    instanceRows: Object.fromEntries(unitIds(equipped).map(id => [id, row])),
  });

  beforeEach(async () => {
    localStorage.clear();
    await TestBed.configureTestingModule({
      providers: [
        provideRouter([{ path: 'accounting/movements', children: [] }]),
        provideSpanishI18n(),
        { provide: MascotVisibilityService, useValue: { appMascot } },
      ],
      imports: [EconomyInventoryComponent],
    }).compileComponents();
    appMascot.set('ROBOT');
    fixture = TestBed.createComponent(EconomyInventoryComponent);
    host = fixture.nativeElement as HTMLElement;
    selection = vi.fn<(items: BackendEquipSelectionItem[]) => void>();
    fixture.componentInstance.selectionChange.subscribe(selection);
    show(course);
  });

  it('with nothing to equip, leads to the store and shows the slots as a glance', () => {
    show({ ...course, equippedItems: [], unlockedItems: [] });

    const store = host.querySelector<HTMLAnchorElement>('.empty a[genericButton]');
    expect(store?.textContent?.trim()).toBe('Ir a la tienda');
    expect(store?.getAttribute('href')).toBe(`/courses/${course.courseId}/market`);
    expect(host.querySelectorAll('generic-item-slot button').length).toBe(0);
    expect(host.querySelector('.suitcase .target')?.textContent).toContain(
      'Todavía no tenés ítems para equipar',
    );
  });

  it('keeps the slots usable when there are items to equip', () => {
    expect(host.querySelectorAll('generic-item-slot button').length).toBeGreaterThan(0);
    expect(host.querySelector('.suitcase .target')?.textContent ?? '').not.toContain(
      'Todavía no tenés ítems para equipar',
    );
  });

  it('explains how to equip by the backpack and the border colours by the list title', () => {
    const help = (selector: string): string | null =>
      host
        .querySelector(`${selector} app-help-hint button[aria-haspopup]`)
        ?.getAttribute('aria-label') ?? null;

    // The equip help sits beside the meter of the slots, next to the name of the backpack.
    expect(help('.suitcase .pack-meta .title-row')).toBe('Ayuda: Cómo equipar');
    expect(
      host
        .querySelector('.catalog-heading app-help-hint button[aria-haspopup]')
        ?.getAttribute('aria-label'),
    ).toBe('Ayuda: Ítems disponibles');
  });

  it('has the mascot peek up in the item popup, happy with the pick and startled by an error', () => {
    const mood = (): string | null =>
      popup()?.querySelector('.peek generic-mascot [data-mood]')?.getAttribute('data-mood') ?? null;
    expect(host.querySelector('generic-mascot')).toBeNull();

    click(poolTile('Libro de Signals'));
    expect(mood()).toBe('happy');

    fixture.componentRef.setInput('saveError', 'accounting.inventory.saveFailed');
    fixture.detectChanges();
    expect(mood()).toBe('oops');
  });

  it('leaves no empty strip at the bottom of the item popup when the organization has no mascot', () => {
    appMascot.set('NONE');

    click(poolTile('Libro de Signals'));

    expect(popup()).not.toBeNull();
    expect(popup()?.querySelector('.peek')).toBeNull();
    expect(popup()?.querySelector('app-platform-mascot')).toBeNull();
  });

  it('keeps the real course suitcase with the available catalog below it in menu mode', () => {
    fixture.componentRef.setInput('menuLayout', true);
    fixture.detectChanges();
    expect(host.querySelector('app-inventory-suitcase')).not.toBeNull();
    expect(host.querySelector('.catalog')).not.toBeNull();
    expect(host.querySelector('.catalog generic-card')).toBeNull();
  });

  describe('the menu of items of a chosen slot', () => {
    const menu = (): HTMLElement | null =>
      document.querySelector<HTMLElement>('app-slot-item-menu');
    const choices = (): string[] =>
      Array.from(document.querySelectorAll('app-slot-item-menu .choice .name')).map(
        name => name.textContent?.trim() ?? '',
      );
    const settle = async (): Promise<void> => {
      fixture.detectChanges();
      await fixture.whenStable();
      fixture.detectChanges();
      await fixture.whenStable();
    };

    beforeEach(() =>
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [
          item('General', { quantity: 2 }),
          item('Signals', { scope: 'THEORETICAL_ONLY', remainingUses: 2, maxCharges: 2 }),
          item('Terminal', { scope: 'PRACTICAL_ONLY' }),
        ],
      }),
    );

    it('opens under a free slot with only the items that fit its row, titled after the row', async () => {
      click(freeSlots(1)[0]);
      await settle();

      expect(menu()?.querySelector('.title')?.textContent?.trim()).toBe(
        'Elegí un ítem para Teóricos',
      );
      expect(menu()?.querySelector('.subtitle')?.textContent?.trim()).toBe(
        'Solo se muestran los que entran en esta ranura.',
      );
      expect(choices()).toEqual(['General', 'Signals']);
      expect(menu()?.querySelector('.choice:nth-child(2) .uses')?.textContent?.trim()).toBe(
        '2 de 2 usos',
      );
    });

    it('draws the chosen slot as chosen', async () => {
      click(freeSlots(1)[0]);
      await settle();

      expect(host.querySelector('.compartment:nth-child(2) .drop.chosen')).not.toBeNull();
    });

    it('puts the item pressed in the chosen slot, lets the slot go and closes the menu', async () => {
      click(freeSlots(1)[0]);
      await settle();

      document.querySelector<HTMLButtonElement>('app-slot-item-menu .choice:nth-child(2)')?.click();
      await settle();

      expect(
        titles('.compartment:nth-child(2)').map(title => title.split(/[:·]/)[0].trim()),
      ).toEqual(['Signals']);
      expect(selection).toHaveBeenCalledTimes(1);
      expect(menu()).toBeNull();
      expect(host.querySelector('.drop.chosen')).toBeNull();
    });

    it('puts the focus on the item given to the slot after one is chosen from the menu', async () => {
      click(freeSlots(1)[0]);
      await settle();

      const choice = document.querySelector<HTMLButtonElement>(
        'app-slot-item-menu .choice:nth-child(2)',
      );
      choice?.focus();
      choice?.click();
      await settle();

      const equipped = host.querySelector('.compartment:nth-child(2) .tpi-slot.tpi-filled');
      expect(equipped).not.toBeNull();
      expect(equipped?.contains(document.activeElement)).toBe(true);
    });

    it('lets the slot go and puts the focus back on it with Tab', async () => {
      click(freeSlots(1)[0]);
      await settle();
      const slot = host.querySelector('.compartment:nth-child(2) .drop.chosen button');

      const choice = document.querySelector<HTMLElement>('app-slot-item-menu .choice');
      choice?.focus();
      choice?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true }));
      await settle();

      expect(menu()).toBeNull();
      expect(host.querySelector('.drop.chosen')).toBeNull();
      expect(document.activeElement).toBe(slot);
      expect(selection).not.toHaveBeenCalled();
    });

    it('lets the slot go and closes the menu with Escape', async () => {
      click(freeSlots(1)[0]);
      await settle();

      menu()?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      await settle();

      expect(menu()).toBeNull();
      expect(host.querySelector('.drop.chosen')).toBeNull();
      expect(selection).not.toHaveBeenCalled();
    });

    it('lets the slot go and closes the menu with a click elsewhere on the page', async () => {
      click(freeSlots(1)[0]);
      await settle();
      expect(menu()).not.toBeNull();

      document.body.click();
      await settle();

      expect(menu()).toBeNull();
      expect(host.querySelector('.drop.chosen')).toBeNull();
      expect(selection).not.toHaveBeenCalled();
    });

    it('lets the slot go when the click lands elsewhere on this screen, like the search or the filters', async () => {
      click(freeSlots(1)[0]);
      await settle();

      host.querySelector<HTMLElement>('.panel-heading')?.click();
      await settle();

      expect(menu()).toBeNull();
      expect(host.querySelector('.drop.chosen')).toBeNull();
    });

    it('keeps the slot and the menu when the click lands on the list of items', async () => {
      click(freeSlots(1)[0]);
      await settle();

      host.querySelector<HTMLElement>('.pool')?.click();
      await settle();

      expect(menu()).not.toBeNull();
      expect(host.querySelector('.drop.chosen')).not.toBeNull();
    });

    it('does not bring the menu back when the popup of a picked item closes', async () => {
      click(freeSlots(1)[0]);
      await settle();

      const tile = host.querySelector<HTMLButtonElement>('.pool app-accounting-item-slot button');
      click(tile);
      await settle();
      expect(popup()).not.toBeNull();
      expect(menu()).toBeNull();

      click(tile);
      await settle();

      expect(popup()).toBeNull();
      expect(menu()).toBeNull();
      expect(host.querySelector('.drop.chosen')).toBeNull();
    });

    it('moves the focus to the menu when another free slot is chosen while it is open', async () => {
      click(freeSlots(1)[0]);
      await settle();
      const other = freeSlots(0)[0];
      other.focus();
      click(other);
      await settle();

      expect(menu()?.contains(document.activeElement)).toBe(true);
    });

    it('says nothing fits when no available item goes in the row', async () => {
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [item('Terminal', { scope: 'PRACTICAL_ONLY' })],
      });
      click(freeSlots(1)[0]);
      await settle();

      expect(choices()).toEqual([]);
      expect(menu()?.querySelector('.empty')?.textContent?.trim()).toBe(
        'No tenés ítems que entren en esta ranura.',
      );
    });

    describe('with nothing that fits the row', () => {
      beforeEach(async () => {
        show({
          ...course,
          equippedItems: [],
          unlockedItems: [item('Terminal', { scope: 'PRACTICAL_ONLY' })],
        });
        click(freeSlots(1)[0]);
        await settle();
      });

      it('lets the slot go with Escape pressed on the slot, where the focus stays', async () => {
        const slot = host.querySelector<HTMLElement>('.drop.chosen button');
        slot?.focus();
        slot?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
        await settle();

        expect(menu()).toBeNull();
        expect(host.querySelector('.drop.chosen')).toBeNull();
        expect(document.activeElement).toBe(slot);
      });

      it('leaves Tab and Escape alone when the focus is on the list', async () => {
        const tile = host.querySelector<HTMLElement>('.pool button, .pool [tabindex]');
        tile?.focus();
        tile?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true }));
        tile?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
        await settle();

        expect(host.querySelector('.drop.chosen')).not.toBeNull();
        expect(document.activeElement).toBe(tile);
      });

      it('lets the slot go with Escape when no element holds the focus, as in Safari after a click', async () => {
        (document.activeElement as HTMLElement | null)?.blur();
        document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
        await settle();

        expect(menu()).toBeNull();
        expect(host.querySelector('.drop.chosen')).toBeNull();
      });

      it('lets the slot go with Tab pressed on the slot', async () => {
        const slot = host.querySelector<HTMLElement>('.drop.chosen button');
        slot?.focus();
        slot?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true }));
        await settle();

        expect(menu()).toBeNull();
        expect(host.querySelector('.drop.chosen')).toBeNull();
        // The menu closes with the focus on its slot, so the key goes on from there.
        expect(document.activeElement).toBe(slot);
      });
    });

    it('does not open in the map menu, which keeps its own text for the chosen slot', async () => {
      fixture.componentRef.setInput('menuLayout', true);
      await settle();
      click(freeSlots(1)[0]);
      await settle();

      expect(menu()).toBeNull();
      expect(host.querySelector('.target')?.textContent).toContain('Ranura de Teóricos elegida');
    });
  });

  describe('a backpack with no items', () => {
    beforeEach(() => show({ ...course, equippedItems: [], unlockedItems: [] }));

    it('draws a plain message with an inbox icon, with no dashed box, in the middle of the list', () => {
      const empty = host.querySelector('.pool .empty generic-empty-state');

      expect(empty?.classList).toContain('is-plain');
      expect(empty?.querySelector('generic-icon[name="inbox"]')).not.toBeNull();
      expect(empty?.textContent).toContain('No tenés ítems disponibles en este curso.');
      // The search, the filters and the order stay, as in the design.
      expect(host.querySelector('app-inventory-filters generic-search-field')).not.toBeNull();
    });

    it('says there is nothing to equip yet, instead of how to equip', () => {
      expect(host.querySelector('.target')?.textContent?.trim()).toBe(
        'Todavía no tenés ítems para equipar: conseguilos en la tienda del curso.',
      );
      expect(host.querySelector('.suitcase .meta')?.textContent?.trim()).toBe('0 ranuras ocupadas');
    });

    it('keeps the boxed message in the map menu', () => {
      fixture.componentRef.setInput('menuLayout', true);
      fixture.detectChanges();

      const empty = host.querySelector('.pool .empty generic-empty-state');
      expect(empty?.classList).not.toContain('is-plain');
      expect(empty?.querySelector('generic-icon[name="bag"]')).not.toBeNull();
    });
  });

  it('does not show the slot hint under the backpack on full screen', () => {
    expect(host.querySelector('.target')).toBeNull();
  });

  it('opens the item movements in the kit panel, with the subtitle of the design and a primary footer to the full list', async () => {
    fixture.componentRef.setInput('ledgerEntries', [LEDGER_ENTRY]);
    fixture.componentInstance.ledgerOpen.set(true);
    fixture.detectChanges();
    await fixture.whenStable();

    const panel = document.querySelector('.ledger-drawer [role="dialog"]');
    expect(panel?.querySelector('.tpi-drawer-head h2')?.textContent?.trim()).toBe(
      'Movimientos de ítems',
    );
    expect(panel?.querySelector('.tpi-drawer-head p')?.textContent?.trim()).toBe(
      'Lo último que compraste, ganaste o usaste en este curso.',
    );
    const more = panel?.querySelector<HTMLAnchorElement>('.tpi-drawer-foot a');
    expect(more?.textContent?.trim()).toBe('Ver todos los movimientos');
    expect(more?.getAttribute('href')).toContain('/accounting/movements?course=');
    expect(more?.getAttribute('href')).toContain('resource=items');
    // The list has no card of its own: the panel gives the title.
    expect(panel?.querySelector('app-item-ledger generic-card')).toBeNull();
  });

  it('keeps the way back to the challenge in the footer of the panel', async () => {
    fixture.componentRef.setInput('ledgerEntries', [LEDGER_ENTRY]);
    fixture.componentRef.setInput('returnTo', '/o/tup/roadmap/play/c-1');
    fixture.componentInstance.ledgerOpen.set(true);
    fixture.detectChanges();
    await fixture.whenStable();

    const href = document
      .querySelector<HTMLAnchorElement>('.ledger-drawer .tpi-drawer-foot a')
      ?.getAttribute('href');
    expect(href).toContain('resource=items');
    expect(href).toContain('returnTo=%2Fo%2Ftup%2Froadmap%2Fplay%2Fc-1');
  });

  it('has no footer to the full list when there is no movement to see', async () => {
    fixture.componentInstance.ledgerOpen.set(true);
    fixture.detectChanges();
    await fixture.whenStable();

    expect(document.querySelector('.ledger-drawer .tpi-drawer-foot a')).toBeNull();
  });

  it('mounts the overlay focus directive on the movements panel', () => {
    const drawer = fixture.debugElement.query(By.css('generic-drawer.ledger-drawer'));
    expect(drawer.injector.get(OverlayFocusDirective, null)).not.toBeNull();
  });

  it('closes the panel when the footer leads to the full list', async () => {
    fixture.componentRef.setInput('ledgerEntries', [LEDGER_ENTRY]);
    fixture.componentInstance.ledgerOpen.set(true);
    fixture.detectChanges();
    await fixture.whenStable();

    document.querySelector<HTMLAnchorElement>('.ledger-drawer .tpi-drawer-foot a')?.click();
    fixture.detectChanges();
    // The link navigates: wait for it, or the router answers after the test has torn down.
    await fixture.whenStable();

    expect(fixture.componentInstance.ledgerOpen()).toBe(false);
  });

  it('shows the backpack in 3D with no robot, under the "Ítems equipados" title, named after the course', () => {
    expect(host.querySelector('.suitcase generic-mascot')).toBeNull();
    expect(host.querySelector('.suitcase h2')?.textContent?.trim()).toBe('Ítems equipados');
    expect(host.querySelector('.suitcase app-item-viewer-3d')).not.toBeNull();
    expect(host.querySelector('.suitcase')?.getAttribute('aria-label')).toBe(
      'Mochila de Angular Avanzado',
    );
  });

  it('counts the slots in use, without the total the meter already shows', () => {
    expect(host.querySelector('.suitcase .meta')?.textContent?.trim()).toBe('3 ranuras ocupadas');
  });

  it('says "1 ranura ocupada" in singular with a single equipped unit', () => {
    show({
      ...course,
      reservedItems: [],
      equippedItems: [
        equippedIn(
          item('shield', { name: 'Escudo', quantity: 1, instanceIds: ['only'] }),
          'PRACTICAL',
        ),
      ],
    });

    expect(host.querySelector('.suitcase .meta')?.textContent?.trim()).toBe('1 ranura ocupada');
  });

  it('has three rows of three slots: Prácticos, Teóricos and Todos los desafíos', () => {
    expect(rows().map(row => row.querySelector('.comp-name')?.textContent?.trim())).toEqual([
      'Prácticos',
      'Teóricos',
      'Todos los desafíos',
    ]);
    expect(rows().map(row => row.querySelectorAll('.drop').length)).toEqual([3, 3, 3]);
  });

  it('explains under each row badge where its items work', () => {
    expect(rows().map(row => row.querySelector('.comp-label small')?.textContent?.trim())).toEqual([
      'Ítems para desafíos prácticos.',
      'Ítems para desafíos teóricos.',
      'Ítems para desafíos prácticos y teóricos.',
    ]);
  });

  it('puts each equipped unit in a slot of a row it fits', () => {
    expect(titles('.compartment:nth-child(1)')).toEqual([
      'Pergamino de pistas',
      'Medalla de oratoria',
    ]);
    expect(titles('.compartment:nth-child(2)')).toEqual(['Reloj de prórroga']);
    expect(titles('.compartment:nth-child(3)')).toEqual([]);
  });

  it('leaves out the items a challenge in progress reserved', () => {
    expect(text()).not.toContain('En uso en un desafío');
    expect(titles('').some(title => title.startsWith('Escudo'))).toBe(false);
  });

  it('equips one unit of the picked item and leaves the rest in the list', () => {
    click(poolTile('Caja de herramientas'));
    expect(text()).toContain('2 libres');

    press('Equipar');

    expect(titles('.compartment:nth-child(1)')).toContain('Caja de herramientas');
    expect(poolTile('Caja de herramientas')?.textContent).not.toContain('×');
    expect(selection).toHaveBeenCalledTimes(1);
    const [items] = selection.mock.calls[0];
    expect(items.length).toBe(4);
    expect(items.filter(item => item.itemInstanceId.startsWith('ang-11#'))).toEqual([
      { itemInstanceId: 'ang-11#0', row: 'PRACTICAL' },
    ]);
  });

  it('places the picked item in the free slot the student presses', () => {
    click(poolTile('Libro de Signals'));
    const theory = rows()[1];
    const practice = rows()[0];

    expect(
      practice.querySelector<HTMLButtonElement>('generic-item-slot button.tpi-off'),
    ).not.toBeNull();
    click(theory.querySelector<HTMLButtonElement>('generic-item-slot button.tpi-ready'));

    expect(
      titles('.compartment:nth-child(2)').some(title => title.startsWith('Libro de Signals')),
    ).toBe(true);
    expect(selection).toHaveBeenCalledTimes(1);
  });

  it('does not place the picked item in a free slot while the page saves', () => {
    click(poolTile('Libro de Signals'));
    fixture.componentRef.setInput('saving', true);
    fixture.detectChanges();

    click(rows()[1].querySelector<HTMLButtonElement>('generic-item-slot button.tpi-ready'));

    expect(
      titles('.compartment:nth-child(2)').some(title => title.startsWith('Libro de Signals')),
    ).toBe(false);
    expect(selection).not.toHaveBeenCalled();
  });

  it('equips the double-clicked item in the slot the student chose, then the next free one', () => {
    show({
      ...course,
      equippedItems: [],
      unlockedItems: [
        item('General', { quantity: 2 }),
        item('Signals', { scope: 'THEORETICAL_ONLY' }),
      ],
    });
    click(freeSlots(1)[1]);

    expect(host.querySelector('.compartment:nth-child(2) .drop.chosen')).not.toBeNull();
    expect(freeSlots(1)[1].getAttribute('aria-label')).toBe('Ranura elegida de Teóricos');
    // On the full screen the chosen slot opens a menu, and the idle hint under the slots is omitted.
    expect(host.querySelector('.target')).toBeNull();

    doubleClick(poolTile('General'));

    expect(titles('.compartment:nth-child(2)')).toEqual(['General']);
    expect(freeSlots(1).map(slot => slot.classList.contains('tpi-ready'))).toEqual([false, true]);

    doubleClick(poolTile('Signals'));

    expect(titles('.compartment:nth-child(2)').map(title => title.split(':')[0])).toEqual([
      'General',
      'Signals',
    ]);
    expect(titles('.compartment:nth-child(1)')).toEqual([]);
    expect(selection).toHaveBeenCalledTimes(2);
  });

  it('glows every item in its type colour and fades the ones a chosen slot cannot take', () => {
    show({
      ...course,
      equippedItems: [],
      unlockedItems: [item('Práctico', { scope: 'PRACTICAL_ONLY' }), item('General')],
    });
    const tile = (name: string): HTMLElement | null | undefined =>
      poolTile(name)?.closest<HTMLElement>('.drag');

    expect(tile('Práctico')?.dataset['glow']).toBe('practice');
    expect(tile('General')?.dataset['glow']).toBe('general');
    expect(host.querySelectorAll('.pool .drag.glow').length).toBe(2);

    click(freeSlots(1)[0]);

    expect(tile('Práctico')?.classList).toContain('off-target');
    expect(tile('Práctico')?.classList).not.toContain('glow');
    expect(tile('General')?.classList).toContain('glow');
  });

  it('leaves an item that does not fit the chosen row in the list and says why', () => {
    show({
      ...course,
      equippedItems: [],
      unlockedItems: [item('Práctico', { scope: 'PRACTICAL_ONLY' })],
    });
    click(freeSlots(1)[0]);

    doubleClick(poolTile('Práctico'));

    expect(titles('.catalog')).toEqual(['Práctico']);
    expect(host.querySelector('.target')?.textContent).toContain(
      'Práctico no entra en la fila de Teóricos que elegiste.',
    );
    expect(selection).not.toHaveBeenCalled();

    click(poolTile('Práctico'));
    expect(popupText()).toContain('no entra en la fila de Teóricos');
  });

  it('releases the chosen slot when pressed again, and double click then uses the first free slot', () => {
    show({ ...course, equippedItems: [], unlockedItems: [item('General')] });
    click(freeSlots(1)[2]);
    click(freeSlots(1)[2]);

    expect(host.querySelector('.drop.chosen')).toBeNull();

    doubleClick(poolTile('General'));

    // A general item goes to Todos los desafíos first, where it enters every challenge.
    expect(titles('.compartment:nth-child(3)')).toEqual(['General']);
  });

  it('keeps a general item in Todos los desafíos with the row of the challenge the student came from (issue #2436)', () => {
    show({
      ...course,
      equippedItems: [],
      unlockedItems: [item('General'), item('Práctico', { scope: 'PRACTICAL_ONLY' })],
    });
    fixture.componentRef.setInput('preferredRow', 'THEORETICAL');
    fixture.detectChanges();

    doubleClick(poolTile('General'));
    doubleClick(poolTile('Práctico'));

    // Todos los desafíos serves the theoretical challenge too, and every other one: it stays first.
    expect(titles('.compartment:nth-child(3)')).toEqual(['General']);
    // An item that has no place in that row still goes to its own.
    expect(titles('.compartment:nth-child(1)').map(title => title.split(':')[0])).toEqual([
      'Práctico',
    ]);
  });

  it('takes an equipped item back to the list with a double click, but not while saving', () => {
    const reloj = (): HTMLElement | null =>
      host.querySelector<HTMLElement>('.compartment:nth-child(2) app-accounting-item-slot button');

    fixture.componentRef.setInput('saving', true);
    fixture.detectChanges();
    doubleClick(reloj());
    expect(selection).not.toHaveBeenCalled();

    fixture.componentRef.setInput('saving', false);
    fixture.detectChanges();
    doubleClick(reloj());

    expect(titles('.compartment:nth-child(2)')).toEqual([]);
    expect(poolTile('Reloj de prórroga')).not.toBeNull();
    expect(selection).toHaveBeenCalledTimes(1);
  });

  it('marks no shield as a spare, even with two of the same effect', () => {
    show({
      ...course,
      unlockedItems: [],
      equippedItems: [
        equippedIn(
          item('shields', {
            name: 'Escudo',
            effect: 'ABSORB_FAILURE',
            quantity: 2,
            remainingUses: 1,
            instanceIds: ['new', 'old'],
            instanceCreated: { new: '2026-10-20T10:00:00Z', old: '2026-10-19T10:00:00Z' },
          }),
          'PRACTICAL',
        ),
      ],
    });
    const filled = Array.from(host.querySelectorAll<HTMLElement>('.tpi-slot.tpi-filled'));

    expect(filled.length).toBe(2);
    expect(filled.some(slot => slot.classList.contains('spare'))).toBe(false);
    expect(filled.every(slot => !slot.getAttribute('aria-label')?.includes('de repuesto'))).toBe(
      true,
    );

    click(filled[0].querySelector<HTMLButtonElement>('app-accounting-item-slot button'));

    expect(popupText()).not.toContain('De repuesto');
  });

  it('removes an item from its slot with "Quitar", without a remove button on the slot', () => {
    expect(host.querySelector('.tpi-slot-x')).toBeNull();

    click(
      host.querySelector<HTMLButtonElement>(
        '.compartment:nth-child(2) app-accounting-item-slot button',
      ),
    );
    expect(text()).toContain('En la mochila');

    press('Quitar');

    expect(titles('.compartment:nth-child(2)')).toEqual([]);
    expect(poolTile('Reloj de prórroga')).not.toBeNull();

    click(
      host.querySelector<HTMLButtonElement>(
        '.compartment:nth-child(1) app-accounting-item-slot button',
      ),
    );
    press('Quitar');

    expect(titles('.compartment:nth-child(1)')).toEqual(['Medalla de oratoria']);
    expect(selection).toHaveBeenCalledTimes(2);
    expect(selection.mock.calls[1][0]).toEqual([{ itemInstanceId: 'ang-5#0', row: 'PRACTICAL' }]);
  });

  it('tells the uses left of a multi-use item in its detail, not on its tile', () => {
    show({
      ...course,
      unlockedItems: [
        {
          id: 'sh',
          name: 'Escudo triple',
          art: { kind: 'shield', tier: 3 },
          scope: 'ALL',
          quantity: 1,
          remainingUses: 3,
          maxCharges: 3,
        },
      ],
    });
    expect(text()).not.toContain('3/3');

    click(poolTile('Escudo triple'));

    expect(popupText()).toContain('3 de 3 usos disponibles');
  });

  it('tells in the popup where the items of the picked scope work, and whether they go into exams', () => {
    click(poolTile('Cofre sorpresa'));

    const badges = Array.from(popup()?.querySelectorAll('generic-badge') ?? []).map(badge =>
      badge.textContent?.trim(),
    );
    expect(badges).toEqual(['Todos los desafíos']);
    expect(popup()?.querySelector('.exam-mark')).toBeNull();
    expect(popupText()).toContain('No se usa en exámenes: en un examen se queda en la mochila.');

    click(poolTile('Libro de Signals'));

    expect(
      Array.from(popup()?.querySelectorAll('generic-badge') ?? []).map(badge =>
        badge.textContent?.trim(),
      ),
    ).toEqual(['Teóricos', 'Exámenes']);
    expect(popup()?.querySelector('.exam-mark')?.textContent?.trim()).toBe('E');
    expect(popupText()).toContain('Desafíos teóricos.');
    expect(popupText()).toContain('La E indica que también sirve en exámenes.');
  });

  it('describes the picked item by its type when Accounting sends no description', () => {
    show({ ...course, unlockedItems: [item('Escudo', { kind: 'SHIELD' })] });

    click(poolTile('Escudo'));

    expect(popupText()).toContain('Absorbe fallos en desafíos.');
  });

  it('says so when no free slot fits the picked item', () => {
    const units = (id: string, n: number): AccountingItem => ({
      id,
      name: `Práctico ${id}`,
      art: { kind: 'chest', tier: 1 },
      scope: 'PRACTICAL_ONLY',
      quantity: n,
    });
    show({
      ...course,
      equippedItems: [equippedIn(units('full', 3), 'PRACTICAL')],
      unlockedItems: [units('more', 1)],
    });

    click(poolTile('Práctico more'));

    expect(text()).toContain('No queda una ranura libre');
  });

  it('lists every available item in one section, by name, instead of a group per scope', () => {
    expect(host.querySelectorAll('.catalog .pool').length).toBe(1);
    expect(poolNames()).toEqual([
      'Caja de herramientas',
      'Checklist',
      'Cofre sorpresa',
      'Estrella de bonus',
      'Libro de Signals',
    ]);
    expect(resultCount()).toBe('5 resultados');
    expect(host.querySelector('.catalog .results')).toBeNull();
  });

  it('opens the picked item and its action in a popup, and closes it on a second tap', () => {
    expect(popup()).toBeNull();

    click(poolTile('Libro de Signals'));

    expect(popup()?.getAttribute('role')).toBe('dialog');
    expect(popupText()).toContain('Ítem seleccionado');
    expect(popupText()).toContain('Libro de Signals');
    expect(popupText()).toContain('Teóricos');
    expect(popupText()).toContain('Equipar');

    click(poolTile('Libro de Signals'));

    expect(popup()).toBeNull();
  });

  it('closes the popup with its close button and with Escape', () => {
    click(poolTile('Libro de Signals'));
    click(popup()?.querySelector<HTMLButtonElement>('.popup-close button'));
    expect(popup()).toBeNull();

    click(poolTile('Libro de Signals'));
    popup()?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    fixture.detectChanges();
    expect(popup()).toBeNull();
  });

  it('follows the last unit into its slot once equipped, still picked, offering "Quitar"', () => {
    click(poolTile('Libro de Signals'));
    press('Equipar');
    fixture.detectChanges();

    expect(selection).toHaveBeenCalledTimes(1);
    expect(popupText()).toContain('En la mochila');
    expect(popupText()).toContain('Quitar');

    press('Quitar');
    fixture.detectChanges();

    expect(popup()).toBeNull();
    expect(selection).toHaveBeenCalledTimes(2);
  });

  it('closes the popup when its tile leaves the page: another page, filter or order', () => {
    const many = Array.from({ length: 25 }, (_, i) =>
      item(`General ${String(i).padStart(2, '0')}`),
    );
    show({ ...course, unlockedItems: many, equippedItems: [] });
    click(poolTile('General 00'));
    expect(popup()).not.toBeNull();

    emit(GenericPagination, 'pageChange', 1);
    expect(popup()).toBeNull();

    click(poolTile('General 20'));
    emit(GenericSearchField, 'valueChange', 'General 2');
    expect(popup()).toBeNull();
  });

  it('lets the picked item go when a smaller page leaves its tile out, as a resized window does', () => {
    const many = Array.from({ length: 25 }, (_, i) =>
      item(`General ${String(i).padStart(2, '0')}`),
    );
    show({ ...course, unlockedItems: many, equippedItems: [] });
    click(poolTile('General 05'));
    expect(popup()).not.toBeNull();

    // What fitPageToList does when the window shrinks; jsdom has no layout to resize.
    const screen = fixture.componentInstance as unknown as {
      pageSize: { set(size: number): void };
      picked: () => unknown;
    };
    screen.pageSize.set(4);
    fixture.detectChanges();
    fixture.detectChanges();

    expect(popup()).toBeNull();
    expect(screen.picked()).toBeNull();
  });

  it('marks the popup as a non-modal dialog, since the tiles behind it still respond', () => {
    click(poolTile('Libro de Signals'));

    expect(popup()?.getAttribute('role')).toBe('dialog');
    expect(popup()?.hasAttribute('aria-modal')).toBe(false);
  });

  it('moves focus into the popup and back to the tile when its close button is pressed', async () => {
    click(poolTile('Libro de Signals'));
    await fixture.whenStable();

    expect(popup()?.contains(document.activeElement)).toBe(true);

    click(popup()?.querySelector<HTMLButtonElement>('.popup-close button'));

    expect(document.activeElement).toBe(poolTile('Libro de Signals'));
  });

  it('pages the available items with the kit pager and focuses the list', () => {
    const many = Array.from({ length: 25 }, (_, i) =>
      item(`General ${String(i).padStart(2, '0')}`),
    );
    show({ ...course, unlockedItems: many, equippedItems: [] });

    expect(poolNames().length).toBe(20);

    emit(GenericPagination, 'pageChange', 1);

    expect(poolNames()).toEqual([
      'General 20',
      'General 21',
      'General 22',
      'General 23',
      'General 24',
    ]);
    expect(document.activeElement).toBe(host.querySelector('.pool'));
  });

  it('narrows the list by name as the student types', () => {
    emit(GenericSearchField, 'valueChange', 'caja');

    expect(poolNames()).toEqual(['Caja de herramientas']);
    expect(resultCount()).toBe('1 resultado');

    emit(GenericSearchField, 'valueChange', '');

    expect(poolNames().length).toBe(5);
  });

  it('clears the checked options from the panel, leaving the search as it is', () => {
    emit(GenericSearchField, 'valueChange', 'Caja');
    check('Prácticos');
    check('Otros');
    expect(poolNames()).toEqual(['Caja de herramientas']);

    click(panelClear());

    expect(poolNames()).toEqual(['Caja de herramientas']);
    expect(filterComponent().value()).toEqual({ scopes: [], kinds: [] });
    expect(searchField().value()).toBe('Caja');
  });

  it('has no "Limpiar filtros" button in the bar, only the one of the empty state', () => {
    check('Prácticos');

    expect(host.querySelector('app-inventory-filters .clear')).toBeNull();
  });

  it('offers to clear the filters when nothing matches', () => {
    emit(GenericSearchField, 'valueChange', 'zzz');

    expect(text()).toContain('Ningún ítem coincide con tus filtros');
    expect(resultCount()).toBe('0 resultados');

    Array.from(host.querySelectorAll<HTMLButtonElement>('.empty generic-button button'))
      .find(button => button.textContent?.includes('Limpiar filtros'))
      ?.click();
    fixture.detectChanges();

    expect(poolNames().length).toBe(5);
  });

  it('filters by "Dónde sirve" with the three scopes, counting items and not their units', () => {
    // Caja de herramientas has two units: Prácticos counts it once.
    expect(options(0)).toEqual(['Todos los desafíos (2)', 'Prácticos (2)', 'Teóricos (1)']);
    expect(group(0)?.querySelector('legend')?.textContent?.trim()).toBe('Dónde sirve');

    check('Prácticos');
    check('Teóricos');

    expect(poolNames()).toEqual(['Caja de herramientas', 'Checklist', 'Libro de Signals']);
    expect(resultCount()).toBe('3 resultados');

    check('Prácticos');
    check('Teóricos');

    expect(poolNames().length).toBe(5);
  });

  it('has no "Todos los…" option and no "only what fits the backpack" option', () => {
    const labels = [...options(0), ...options(1)].join();

    expect(labels).not.toContain('Todos los alcances');
    expect(labels).not.toContain('Todos los tipos');
    expect(labels).not.toContain('entran en la mochila');
  });

  it('adds another scope to "Todos los desafíos" instead of locking the rest out', () => {
    show({
      ...course,
      equippedItems: [item('full', { scope: 'THEORETICAL_ONLY', quantity: 3 })],
      unlockedItems: [item('General'), item('Práctico', { scope: 'PRACTICAL_ONLY' })],
    });

    check('Todos los desafíos');
    expect(poolNames()).toEqual(['General']);

    check('Prácticos');
    expect(poolNames()).toEqual(['General', 'Práctico']);

    const boxes = Array.from(
      group(0)?.querySelectorAll<HTMLInputElement>('generic-checkbox input') ?? [],
    );
    expect(boxes.every(box => !box.disabled)).toBe(true);
  });

  it('filters by "Tipo": the Tienda types and Otros always, the rest only when owned, no lives', () => {
    show({
      ...course,
      equippedItems: [],
      unlockedItems: [
        item('Escudo', { kind: 'SHIELD' }),
        item('Racha', { kind: 'STREAK_FREEZE' }),
        item('Vida', { kind: 'LIFE', quantity: 2 }),
        item('Raro', { kind: 'SOMETHING_NEW' }),
      ],
    });

    expect(options(1)).toEqual([
      'Escudos (1)',
      'Boost de XP (0)',
      'Boost de monedas (0)',
      'Rachas (1)',
      'Otros (2)',
    ]);
    expect(group(1)?.querySelector('legend')?.textContent?.trim()).toBe('Tipo');

    check('Escudos');
    check('Otros');

    expect(poolNames()).toEqual(['Escudo', 'Raro', 'Vida']);
  });

  it('counts each type with the checked scopes and shows the filtered-empty state for a (0) one', () => {
    show({
      ...course,
      equippedItems: [],
      unlockedItems: [
        item('Escudo práctico', { kind: 'SHIELD', scope: 'PRACTICAL_ONLY' }),
        item('Escudo general', { kind: 'SHIELD' }),
        item('Boost', { kind: 'BOOST_XP' }),
      ],
    });
    check('Prácticos');

    expect(options(1)).toEqual([
      'Escudos (1)',
      'Boost de XP (0)',
      'Boost de monedas (0)',
      'Otros (0)',
    ]);

    check('Boost de XP');

    expect(poolNames()).toEqual([]);
    expect(text()).toContain('Ningún ítem coincide con tus filtros');
  });

  it('lists the orders as name, fewest uses left, most units and challenge type, each saying "Ordenar por" inside the selector', () => {
    expect(
      sortSelect()
        .options()
        .map(option => option.value),
    ).toEqual(['name', 'usesLeft', 'units', 'scope']);
    expect(sortSelect().label()).toBe('');
    expect(sortSelect().ariaLabel()).toBe('Ordenar por');
    expect(sortSelect().options()[0].label).toBe('Ordenar por: Nombre');
  });

  it('orders the list as the student picks, without counting the order as a filter', () => {
    emit(GenericSelect, 'valueChange', 'units');

    expect(sortSelect().value()).toBe('units');
    expect(poolNames().slice(0, 2)).toEqual(['Caja de herramientas', 'Estrella de bonus']);
  });

  it('blocks the actions while the page saves and explains a failed save', () => {
    fixture.componentRef.setInput('saving', true);
    click(poolTile('Caja de herramientas'));

    const equip = Array.from(
      document.querySelectorAll<HTMLButtonElement>('.popup generic-button button'),
    ).find(button => button.textContent?.includes('Equipar'));
    expect(equip?.disabled).toBe(true);
    expect(text()).not.toContain('Guardando tu mochila');

    fixture.componentRef.setInput('saving', false);
    fixture.componentRef.setInput('saveError', 'accounting.inventory.saveFailed');
    fixture.detectChanges();

    expect(host.querySelector('[role="alert"]')?.textContent).toContain(
      'No pudimos guardar tu mochila',
    );
  });

  it('sends the new row of a general item moved to Teóricos and draws it where Accounting says', () => {
    click(
      host.querySelector<HTMLButtonElement>(
        '.compartment:nth-child(1) app-accounting-item-slot button',
      ),
    );
    press('Quitar');
    click(poolTile('Pergamino de pistas'));
    click(rows()[1].querySelector<HTMLButtonElement>('generic-item-slot button.tpi-ready'));

    const [sent] = selection.mock.calls[selection.mock.calls.length - 1];
    const moved = sent.find(unit => unit.itemInstanceId.startsWith('ang-1#'));
    expect(moved?.row).toBe('THEORETICAL');

    // The row lives in Accounting: the next read draws what it answered, nothing kept here.
    show({
      ...course,
      equippedItems: course.equippedItems.map(equipped =>
        equipped.id === 'ang-1' ? equippedIn(equipped, 'THEORETICAL') : equipped,
      ),
    });

    expect(titles('.compartment:nth-child(2)')).toContain('Pergamino de pistas');
    expect(titles('.compartment:nth-child(1)')).not.toContain('Pergamino de pistas');
  });

  describe('a unit in use in a challenge', () => {
    const inUse = equippedIn(
      item('shield', { name: 'Escudo en uso', quantity: 1, instanceIds: ['in-use'] }),
      'PRACTICAL',
    );
    const locked = (): HTMLElement | null =>
      host.querySelector<HTMLElement>('.compartment .tpi-slot.locked');

    it('holds its slot and counts as used', () => {
      show({ ...course, equippedItems: [], reservedItems: [inUse] });

      expect(locked()).not.toBeNull();
      expect(host.querySelector('.suitcase .meta')?.textContent?.trim()).toBe('1 ranura ocupada');
    });

    it('shows a visible "En uso" mark and a screen reader hears it once, on the tile', () => {
      show({ ...course, equippedItems: [], reservedItems: [inUse] });

      expect(locked()?.querySelector('.in-use')?.textContent?.trim()).toBe('En uso');
      expect(locked()?.querySelector('button')?.getAttribute('aria-label')).toContain(
        'en uso en un desafío',
      );
      expect(locked()?.getAttribute('aria-label')).toBe('Escudo en uso en Prácticos');
    });

    it('opens no popup and says why, so the student cannot take it out', () => {
      show({ ...course, equippedItems: [], reservedItems: [inUse] });

      click(locked()?.querySelector('button'));

      expect(popup()).toBeNull();
      expect(text()).toContain('Este ítem está en uso en un desafío');
    });

    it('drops the "in use" notice once the student does something else', () => {
      show({ ...course, equippedItems: [], reservedItems: [inUse] });

      click(locked()?.querySelector('button'));
      click(poolTile('Caja de herramientas'));
      press('Equipar');

      expect(text()).not.toContain('Este ítem está en uso en un desafío');
    });

    it('stays in the selection when another item is equipped', () => {
      show({ ...course, equippedItems: [], reservedItems: [inUse] });

      click(poolTile('Caja de herramientas'));
      press('Equipar');

      const saved = selection.mock.lastCall?.[0] ?? [];
      expect(saved.find(unit => unit.itemInstanceId === 'in-use')?.row).toBe('PRACTICAL');
    });
  });

  it('warns when a row holds more units than its slots', () => {
    const ids = ['a', 'b', 'c', 'd'];
    show({
      ...course,
      reservedItems: [],
      equippedItems: [
        equippedIn(item('shield', { name: 'Escudo', quantity: 4, instanceIds: ids }), 'PRACTICAL'),
      ],
    });

    expect(text()).toContain('Tenés más ítems equipados de los que entran');
  });

  describe('duplicate effects in row', () => {
    const stashMove = (): unknown =>
      (fixture.componentInstance as unknown as { stashMove: () => unknown }).stashMove();

    it('does not equip an item into a row that already has its effect, sets the notice and does not animate', () => {
      const shieldEquipped = equippedIn(
        item('shield-1', { name: 'Escudo 1', effect: 'ABSORB_FAILURE', scope: 'PRACTICAL_ONLY' }),
        'PRACTICAL',
      );
      const shield2 = item('shield-2', {
        name: 'Escudo 2',
        effect: 'ABSORB_FAILURE',
        scope: 'PRACTICAL_ONLY',
      });
      show({
        ...course,
        equippedItems: [shieldEquipped],
        unlockedItems: [shield2],
      });

      doubleClick(poolTile('Escudo 2'));

      expect(host.querySelector('.target')?.textContent).toContain(
        'Esa fila ya tiene un ítem de ese efecto. Usá otra fila.',
      );
      expect(stashMove()).toBeNull();
      expect(selection).not.toHaveBeenCalled();
    });

    it('rejects placing into a chosen slot that already has that effect without triggering animation', () => {
      const shieldEquipped = equippedIn(
        item('shield-1', { name: 'Escudo 1', effect: 'ABSORB_FAILURE', scope: 'ALL' }),
        'ALL_CHALLENGES',
      );
      const shield2 = item('shield-2', {
        name: 'Escudo 2',
        effect: 'ABSORB_FAILURE',
        scope: 'ALL',
      });
      show({
        ...course,
        equippedItems: [shieldEquipped],
        unlockedItems: [shield2],
      });

      click(freeSlots(2)[0]);
      expect(host.querySelector('.drop.chosen')).not.toBeNull();

      click(poolTile('Escudo 2'));
      expect(popupText()).toContain('Esa fila ya tiene un ítem de ese efecto. Usá otra fila.');
      const equipBtn = Array.from(
        document.querySelectorAll<HTMLButtonElement>('.popup generic-button button'),
      ).find(b => b.textContent?.includes('Equipar'));
      expect(equipBtn?.disabled).toBe(true);
      expect(stashMove()).toBeNull();
    });

    it('equips into another row that does not have that effect', () => {
      const shieldEquipped = equippedIn(
        item('shield-1', { name: 'Escudo 1', effect: 'ABSORB_FAILURE', scope: 'ALL' }),
        'ALL_CHALLENGES',
      );
      const shield2 = item('shield-2', {
        name: 'Escudo 2',
        effect: 'ABSORB_FAILURE',
        scope: 'ALL',
      });
      show({
        ...course,
        equippedItems: [shieldEquipped],
        unlockedItems: [shield2],
      });

      doubleClick(poolTile('Escudo 2'));

      expect(titles('.compartment:nth-child(1)')).toEqual(['Escudo 2']);
      expect(stashMove()).toEqual({
        direction: 'in',
        art: shield2.art,
      });
      expect(selection).toHaveBeenCalledTimes(1);
    });
  });

  describe('timed boost (TTL) item equipping and activation', () => {
    const ttlItem = (overrides: Partial<AccountingItem> = {}): AccountingItem =>
      item('Poción de XP', {
        name: 'Poción de XP',
        art: { kind: 'xp-boost', tier: 1 },
        durationMinutes: 60,
        expiresAt: null,
        ...overrides,
      });

    const confirmModal = (): HTMLElement | null =>
      host.querySelector('generic-confirm-modal [role="alertdialog"]');

    const modalButtons = (): HTMLButtonElement[] =>
      Array.from(host.querySelectorAll<HTMLButtonElement>('generic-confirm-modal button'));

    it('shows not-activated text in popup for a TTL item without expiresAt', () => {
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [ttlItem()],
      });

      click(poolTile('Poción de XP'));
      expect(popupText()).toContain('Se activa al equiparlo · dura 60 minutos');
    });

    it('shows activated text in popup for a TTL item with expiresAt', () => {
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [ttlItem({ expiresAt: '2026-11-22T20:00:00Z' })],
      });

      click(poolTile('Poción de XP'));
      expect(popupText()).toContain('Vence');
    });

    it('prompts confirmation when equipping a not-activated TTL item for the first time', () => {
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [ttlItem()],
      });

      doubleClick(poolTile('Poción de XP'));

      expect(confirmModal()).not.toBeNull();
      expect(confirmModal()?.textContent).toContain('¿Equipar Poción de XP?');
      expect(confirmModal()?.textContent).toContain(
        'Empieza a correr ahora y dura 60 min; no se pausa aunque lo desequipes.',
      );
      expect(titles('.compartment:nth-child(1)')).toEqual([]);
      expect(selection).not.toHaveBeenCalled();
    });

    it('cancels equipping when cancel button in modal is pressed', () => {
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [ttlItem()],
      });

      doubleClick(poolTile('Poción de XP'));
      expect(confirmModal()).not.toBeNull();

      const buttons = modalButtons();
      buttons[0].click();
      fixture.detectChanges();

      expect(confirmModal()).toBeNull();
      expect(titles('.compartment:nth-child(1)')).toEqual([]);
      expect(selection).not.toHaveBeenCalled();
    });

    it('equips item when confirm button in modal is pressed', () => {
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [ttlItem()],
      });

      doubleClick(poolTile('Poción de XP'));
      expect(confirmModal()).not.toBeNull();

      const buttons = modalButtons();
      buttons[buttons.length - 1].click();
      fixture.detectChanges();

      expect(confirmModal()).toBeNull();
      expect(titles('.compartment:nth-child(3)').map(t => t.split(/[:·]/)[0].trim())).toEqual([
        'Poción de XP',
      ]);
      expect(selection).toHaveBeenCalledTimes(1);
    });

    it('equips directly without modal for already activated TTL item', () => {
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [ttlItem({ expiresAt: '2026-11-22T20:00:00Z' })],
      });

      doubleClick(poolTile('Poción de XP'));

      expect(confirmModal()).toBeNull();
      expect(titles('.compartment:nth-child(3)').map(t => t.split(/[:·]/)[0].trim())).toEqual([
        'Poción de XP',
      ]);
      expect(selection).toHaveBeenCalledTimes(1);
    });

    it('equips directly without modal for items with charges', () => {
      const chargeItem = item('Escudo', {
        name: 'Escudo',
        maxCharges: 3,
        remainingUses: 3,
        durationMinutes: null,
        expiresAt: null,
      });
      show({
        ...course,
        equippedItems: [],
        unlockedItems: [chargeItem],
      });

      doubleClick(poolTile('Escudo'));

      expect(confirmModal()).toBeNull();
      expect(titles('.compartment:nth-child(3)').map(t => t.split(/[:·]/)[0].trim())).toEqual([
        'Escudo',
      ]);
      expect(selection).toHaveBeenCalledTimes(1);
    });
  });
});
