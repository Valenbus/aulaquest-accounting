import { ComponentFixture, TestBed } from '@angular/core/testing';
import { vi } from 'vitest';

import type { AccountingItem } from '../../data-access/accounting.models';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import { SlotItemMenuComponent } from './slot-item-menu.component';
import type { SlotChoice } from './slot-item-menu.component';

const item = (id: string, extra: Partial<AccountingItem> = {}): AccountingItem => ({
  id,
  name: id,
  art: { kind: 'xp-boost', tier: 1 },
  scope: 'THEORETICAL_ONLY',
  quantity: 1,
  ...extra,
});

/**
 * The styles the component put in the document, as text and in one line: for the rules a test
 * environment cannot compute, like how a disabled button looks.
 */
const css = (): string =>
  Array.from(document.querySelectorAll('style'))
    .map(style => style.textContent ?? '')
    .join('\n')
    .replace(/\[_ng(?:content|host)-[^\]]+\]/g, '')
    .replace(/\s+/g, ' ');

describe('SlotItemMenuComponent', () => {
  let fixture: ComponentFixture<SlotItemMenuComponent>;
  let host: HTMLElement;
  const choices: SlotChoice[] = [
    { item: item('Potenciador de XP', { remainingUses: 2, maxCharges: 2 }), free: 1 },
    { item: item('Cofre'), free: 3 },
  ];
  const buttons = (): HTMLButtonElement[] =>
    Array.from(host.querySelectorAll<HTMLButtonElement>('[role="menuitem"]'));

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n()],
      imports: [SlotItemMenuComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(SlotItemMenuComponent);
    host = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput('scope', 'Teóricos');
    fixture.componentRef.setInput('choices', choices);
    fixture.detectChanges();
  });

  it('is titled after the row of the slot and says only the items that fit are shown', () => {
    expect(host.querySelector('.title')?.textContent?.trim()).toBe('Elegí un ítem para Teóricos');
    expect(host.querySelector('.subtitle')?.textContent?.trim()).toBe(
      'Solo se muestran los que entran en esta ranura.',
    );
  });

  it('lists each item with its sprite, its name and its uses, or its free units when it has none', () => {
    expect(buttons().length).toBe(2);
    expect(buttons()[0].querySelector('generic-item-icon')).not.toBeNull();
    expect(buttons()[0].querySelector('.name')?.textContent?.trim()).toBe('Potenciador de XP');
    expect(buttons()[0].querySelector('.uses')?.textContent?.trim()).toBe('2 de 2 usos');
    expect(buttons()[1].querySelector('.uses')?.textContent?.trim()).toBe('3 libres');
    expect(buttons()[0].getAttribute('aria-label')).toBe('Potenciador de XP, 2 de 2 usos');
  });

  it('shows TTL text for unactivated and activated items', () => {
    fixture.componentRef.setInput('choices', [
      { item: item('Poción de XP', { durationMinutes: 15, expiresAt: null }), free: 1 },
      {
        item: item('Poción Activa', { durationMinutes: 15, expiresAt: '2026-11-22T18:00:00Z' }),
        free: 1,
      },
    ]);
    fixture.detectChanges();

    expect(buttons()[0].querySelector('.uses')?.textContent?.trim()).toBe(
      'Se activa al equiparlo · dura 15 minutos',
    );
    expect(buttons()[1].querySelector('.uses')?.textContent?.trim()).toContain('Vence');
  });

  it('reports the item pressed', () => {
    const chosen = vi.fn();
    fixture.componentInstance.chosen.subscribe(chosen);

    buttons()[1].click();

    expect(chosen).toHaveBeenCalledTimes(1);
    expect(chosen).toHaveBeenCalledWith('Cofre');
  });

  it('moves the focus with the arrow keys, wrapping around, and starts on the first item', () => {
    document.body.append(host);
    fixture.componentInstance.focus();
    expect(document.activeElement).toBe(buttons()[0]);

    buttons()[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true }));
    expect(document.activeElement).toBe(buttons()[1]);

    buttons()[1].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true }));
    expect(document.activeElement).toBe(buttons()[0]);

    buttons()[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowUp', bubbles: true }));
    expect(document.activeElement).toBe(buttons()[1]);
    host.remove();
  });

  it('goes to the first and the last item with Home and End', () => {
    const press = (key: string): void => {
      host.dispatchEvent(new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true }));
    };

    press('End');
    expect(document.activeElement).toBe(buttons()[1]);

    press('Home');
    expect(document.activeElement).toBe(buttons()[0]);
  });

  it('keeps the items from being pressed while the page saves', () => {
    const chosen = vi.fn();
    fixture.componentInstance.chosen.subscribe(chosen);
    fixture.componentRef.setInput('saving', true);
    fixture.detectChanges();

    expect(buttons().every(button => button.disabled)).toBe(true);
    buttons()[0].click();
    expect(chosen).not.toHaveBeenCalled();

    fixture.componentRef.setInput('saving', false);
    fixture.detectChanges();
    expect(buttons().some(button => button.disabled)).toBe(false);
  });

  it('dims the items and drops the hand while the page saves', () => {
    expect(css()).toMatch(/\.choice:disabled \{[^}]*cursor: default;[^}]*opacity: 0\.6/);
  });

  it('asks to close with Tab and lets the key go on', () => {
    const closed = vi.fn();
    fixture.componentInstance.closed.subscribe(closed);
    const tab = new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true });
    host.querySelector('.choice')?.dispatchEvent(tab);

    expect(closed).toHaveBeenCalledTimes(1);
    expect(tab.defaultPrevented).toBe(false);
  });

  it('asks to close with Escape', () => {
    const closed = vi.fn();
    fixture.componentInstance.closed.subscribe(closed);

    buttons()[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));

    expect(closed).toHaveBeenCalledTimes(1);
  });

  it('says nothing fits when there are no items', () => {
    fixture.componentRef.setInput('choices', []);
    fixture.detectChanges();

    expect(host.querySelector('[role="menu"]')).toBeNull();
    expect(host.querySelector('.empty')?.textContent?.trim()).toBe(
      'No tenés ítems que entren en esta ranura.',
    );
  });
});
