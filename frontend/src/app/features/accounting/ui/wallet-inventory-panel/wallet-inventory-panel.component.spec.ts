import { ComponentFixture, TestBed } from '@angular/core/testing';
import { vi } from 'vitest';

import { COURSES_FIXTURE } from '../../data-access/accounting.fixtures';
import type { CourseAccounting } from '../../data-access/accounting.models';
import { WalletInventoryPanelComponent } from './wallet-inventory-panel.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';

describe('WalletInventoryPanelComponent', () => {
  let fixture: ComponentFixture<WalletInventoryPanelComponent>;
  let host: HTMLElement;
  const [first] = COURSES_FIXTURE;

  const showCourse = (course: CourseAccounting): void => {
    fixture.componentRef.setInput('course', course);
    fixture.detectChanges();
  };
  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n()],
      imports: [WalletInventoryPanelComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(WalletInventoryPanelComponent);
    host = fixture.nativeElement as HTMLElement;
    showCourse(first);
  });

  it('explains the item statuses from a help button beside the title, not inside it', () => {
    const trigger = host.querySelector<HTMLButtonElement>('app-help-hint button[aria-haspopup]');

    expect(trigger?.getAttribute('aria-label')).toBe('Ayuda: Ítems');
    expect(host.querySelector('.title-row #wallet-inventory-title')).not.toBeNull();
    expect(host.querySelector('h2 app-help-hint')).toBeNull();
  });

  it('puts Tienda first and Ver mochila last', () => {
    const labels = Array.from(host.querySelectorAll('footer generic-button')).map(b =>
      b.textContent?.trim(),
    );

    expect(labels).toEqual(['Tienda', 'Ver mochila']);
  });

  it('asks the page to open the market and the inventory instead of linking by itself', () => {
    const market = vi.fn<() => void>();
    const manage = vi.fn<() => void>();
    fixture.componentInstance.market.subscribe(market);
    fixture.componentInstance.manage.subscribe(manage);
    const press = (label: string): void =>
      Array.from(host.querySelectorAll<HTMLElement>('footer generic-button'))
        .find(button => button.textContent?.includes(label))
        ?.click();

    press('Tienda');
    press('Ver mochila');

    expect(market).toHaveBeenCalledTimes(1);
    expect(manage).toHaveBeenCalledTimes(1);
    expect(host.querySelector('footer [href]')).toBeNull();
  });

  it('shows the backpack rows with the equipped units, the free slots and the reserved count', () => {
    const names = Array.from(host.querySelectorAll('.compartment .comp-name')).map(name =>
      name.textContent?.trim(),
    );
    const marks = Array.from(host.querySelectorAll('.comp-title .scope-mark')).map(mark =>
      Array.from(mark.classList).find(name => name.startsWith('tpi-scope-')),
    );

    // Named like the rows of the backpack: the scope marker and the name, no colour badge.
    expect(names).toEqual(['Prácticos', 'Teóricos', 'Todos los desafíos']);
    expect(marks).toEqual(['tpi-scope-practice', 'tpi-scope-theory', 'tpi-scope-general']);
    expect(host.querySelector('.comp-label generic-badge')).toBeNull();
    // Angular Avanzado: 3 equipped units fill 3 of the 9 slots.
    expect(host.querySelectorAll('.compartment .tpi-slot.tpi-filled').length).toBe(3);
    expect(host.querySelectorAll('.compartment .tpi-slot:not(.tpi-filled)').length).toBe(6);
    expect(host.querySelector('.reserved')?.textContent).toContain('1 en uso en un desafío');
  });

  it('shows only the equipped items, without the available ones nor a detail line', () => {
    expect(host.textContent).not.toContain('Disponibles');
    expect(host.textContent).not.toContain('Tocá un ítem');
    expect(
      host.querySelectorAll('.compartment app-item-icon-3d, .compartment generic-item-icon').length,
    ).toBe(3);
  });

  it('only shows the backpack: no slot is a button, has a "+" or a hover tile', () => {
    const slots = Array.from(host.querySelectorAll<HTMLElement>('.compartment .tpi-slot'));

    expect(slots.length).toBe(9);
    expect(host.querySelector('.compartments button, .compartments svg.plus')).toBeNull();
    expect(host.querySelector('.compartments generic-item-tile')).toBeNull();
    expect(slots.every(slot => slot.getAttribute('role') === 'img')).toBe(true);
    expect(slots.every(slot => slot.getAttribute('aria-label'))).toBe(true);
  });

  it('makes every equipped unit glow in the colour of its scope', () => {
    const filled = Array.from(host.querySelectorAll<HTMLElement>('.tpi-slot.tpi-filled'));
    const free = Array.from(host.querySelectorAll<HTMLElement>('.tpi-slot:not(.tpi-filled)'));

    expect(filled.length).toBeGreaterThan(0);
    expect(filled.every(slot => slot.classList.contains('glow'))).toBe(true);
    expect(
      filled.every(slot => ['general', 'practice', 'theory'].includes(slot.dataset['glow'] ?? '')),
    ).toBe(true);
    expect(free.some(slot => slot.classList.contains('glow'))).toBe(false);
  });

  it('keeps the slot of a unit in use in a challenge', () => {
    showCourse({
      ...first,
      equippedItems: [],
      reservedItems: [
        {
          id: 'shields',
          name: 'Escudo',
          art: { kind: 'shield', tier: 1 },
          scope: 'PRACTICAL_ONLY',
          quantity: 1,
          instanceIds: ['in-use'],
          instanceRows: { 'in-use': 'PRACTICAL' },
        },
      ],
    });

    const slot = host.querySelector<HTMLElement>('.compartment .tpi-slot.tpi-filled');
    expect(host.querySelectorAll('.compartment .tpi-slot.tpi-filled').length).toBe(1);
    // Marked as in use, and counted with what is drawn.
    expect(slot?.classList).toContain('in-use');
    expect(slot?.querySelector('.in-use-mark')?.textContent?.trim()).toBe('En uso');
    expect(slot?.getAttribute('aria-label')).toBe('Escudo · en uso en un desafío');
    expect(host.querySelector('.subhead .muted')?.textContent?.trim()).toBe('1 ítem');
  });

  it('marks no unit as a spare, even with two of the same effect', () => {
    showCourse({
      ...first,
      reservedItems: [],
      equippedItems: [
        {
          id: 'shields',
          name: 'Escudo',
          art: { kind: 'shield', tier: 1 },
          scope: 'PRACTICAL_ONLY',
          effect: 'ABSORB_FAILURE',
          quantity: 2,
          remainingUses: 1,
          instanceIds: ['new', 'old'],
          instanceCreated: { new: '2026-10-20T10:00:00Z', old: '2026-10-19T10:00:00Z' },
          instanceRows: { new: 'PRACTICAL', old: 'PRACTICAL' },
        },
      ],
    });
    const filled = Array.from(host.querySelectorAll<HTMLElement>('.tpi-slot.tpi-filled'));

    expect(filled.map(slot => slot.getAttribute('aria-label'))).toEqual(['Escudo', 'Escudo']);
    expect(filled.some(slot => slot.classList.contains('spare'))).toBe(false);
    expect(filled.some(slot => slot.hasAttribute('title'))).toBe(false);
    expect(filled.map(slot => slot.dataset['glow'])).toEqual(['practice', 'practice']);
  });

  it('shows the item count once, for the equipped units only', () => {
    // Angular Avanzado: 7 available, 3 equipped, 1 reserved. The total (11) is not shown.
    expect(host.querySelector('header generic-badge')).toBeNull();
    expect(host.textContent?.match(/\d+ ítems/g)).toEqual(['3 ítems']);
    expect(host.querySelector('.subhead')?.textContent).toContain('3 ítems');
  });

  it('says "1 ítem" for a single equipped unit, not "1 ítems"', () => {
    const [one] = first.equippedItems;
    showCourse({ ...first, equippedItems: [{ ...one, quantity: 1 }] });

    expect(host.querySelector('.subhead')?.textContent).toContain('1 ítem');
    expect(host.querySelector('.subhead')?.textContent).not.toContain('1 ítems');
  });
});
