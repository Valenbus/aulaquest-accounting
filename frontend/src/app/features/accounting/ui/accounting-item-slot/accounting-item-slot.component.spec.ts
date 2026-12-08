import { ComponentFixture, TestBed } from '@angular/core/testing';
import { vi } from 'vitest';

import type { AccountingItem } from '../../data-access/accounting.models';
import { AccountingItemSlotComponent, DOUBLE_CLICK_MS } from './accounting-item-slot.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';

describe('AccountingItemSlotComponent', () => {
  let fixture: ComponentFixture<AccountingItemSlotComponent>;
  let host: HTMLElement;

  const show = (item: AccountingItem, quantity = 1): void => {
    fixture.componentRef.setInput('item', item);
    fixture.componentRef.setInput('quantity', quantity);
    fixture.detectChanges();
  };
  const tile = (): HTMLButtonElement | null => host.querySelector('generic-item-tile button');

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n()],
      imports: [AccountingItemSlotComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(AccountingItemSlotComponent);
    host = fixture.nativeElement as HTMLElement;
  });

  it('draws the item with its pixel-art sprite inside a kit item tile', () => {
    show({
      id: 'i1',
      scope: 'ALL',
      name: 'Escudo',
      art: { kind: 'shield', tier: 3 },
      quantity: 1,
    });

    expect(
      host.querySelector('generic-item-tile app-item-icon-3d, generic-item-tile generic-item-icon'),
    ).not.toBeNull();
    expect(tile()?.getAttribute('aria-label')).toBe(
      'Escudo · También sirve en exámenes, Todos los desafíos, 1 unidades',
    );
  });

  it('marks with an E the icon of an item that also goes into exams, and not the others', () => {
    const shield: AccountingItem = {
      id: 'i1',
      scope: 'ALL',
      name: 'Escudo',
      art: { kind: 'shield', tier: 1 },
      quantity: 1,
    };
    show(shield);

    expect(host.querySelector('.exam-mark')?.textContent?.trim()).toBe('E');

    show({ ...shield, usableInExams: false });

    expect(host.querySelector('.exam-mark')).toBeNull();
    expect(tile()?.getAttribute('aria-label')).toBe('Escudo, Todos los desafíos, 1 unidades');
  });

  it('names the scope of the item, so the marker shape and colour are not the only clue', () => {
    show({
      id: 'i4',
      scope: 'PRACTICAL_ONLY',
      name: 'Cofre',
      art: { kind: 'chest', tier: 1 },
      quantity: 1,
      usableInExams: false,
    });

    expect(tile()?.getAttribute('aria-label')).toBe('Cofre, Prácticos, 1 unidades');
  });

  it('paints the scope marker of the item', () => {
    show({
      id: 'i1',
      scope: 'PRACTICAL_ONLY',
      name: 'Cofre',
      art: { kind: 'chest', tier: 1 },
      quantity: 1,
    });

    expect(tile()?.classList).toContain('scope-practice');
  });

  it('shows the units when there is more than one', () => {
    show(
      { id: 'i1', scope: 'ALL', name: 'Estrella', art: { kind: 'xp-boost', tier: 1 }, quantity: 2 },
      2,
    );

    expect(host.querySelector('.tpi-qty')?.textContent?.trim()).toBe('×2');
  });

  it('adds the charges left of a multi-use item to its name, not to the tile', () => {
    show({
      id: 'i2',
      scope: 'ALL',
      name: 'Escudo',
      art: { kind: 'shield', tier: 2 },
      quantity: 1,
      remainingUses: 1,
      maxCharges: 2,
    });

    expect(tile()?.getAttribute('aria-label')).toBe(
      'Escudo · También sirve en exámenes · 1/2 usos disponibles, Todos los desafíos, 1 unidades',
    );
    expect(host.textContent).not.toContain('1/2');
  });

  it('adds to its name that the item is in use in a challenge', () => {
    fixture.componentRef.setInput('inUse', true);
    show({ id: 'i3', scope: 'ALL', name: 'Escudo', art: { kind: 'shield', tier: 1 }, quantity: 1 });

    expect(tile()?.getAttribute('aria-label')).toBe(
      'Escudo · También sirve en exámenes · en uso en un desafío, Todos los desafíos, 1 unidades',
    );
  });

  describe('with the mouse', () => {
    const COFRE: AccountingItem = {
      id: 'i1',
      scope: 'ALL',
      name: 'Cofre',
      art: { kind: 'chest', tier: 1 },
      quantity: 1,
    };
    const mouseClick = (): void => {
      host.dispatchEvent(new PointerEvent('pointerdown', { bubbles: true }));
      tile()?.click();
    };

    beforeEach(() => vi.useFakeTimers());
    afterEach(() => vi.useRealTimers());

    it('picks the item once the double-click wait is over', () => {
      const picked = vi.fn();
      fixture.componentInstance.picked.subscribe(picked);
      show(COFRE);

      mouseClick();
      expect(picked).not.toHaveBeenCalled();

      vi.advanceTimersByTime(DOUBLE_CLICK_MS);
      expect(picked).toHaveBeenCalledTimes(1);
    });

    it('picks nothing on a double click, so the popup does not open on the way', () => {
      const picked = vi.fn();
      fixture.componentInstance.picked.subscribe(picked);
      show(COFRE);

      mouseClick();
      mouseClick();
      tile()?.dispatchEvent(new MouseEvent('dblclick', { bubbles: true }));
      vi.advanceTimersByTime(DOUBLE_CLICK_MS);

      expect(picked).not.toHaveBeenCalled();
    });
  });

  it('picks the item at once when pressed with a key', () => {
    const picked = vi.fn();
    fixture.componentInstance.picked.subscribe(picked);
    show({ id: 'i1', scope: 'ALL', name: 'Cofre', art: { kind: 'chest', tier: 1 }, quantity: 1 });

    host.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    tile()?.click();

    expect(picked).toHaveBeenCalledTimes(1);
  });

  it('marks the picked item and tells the view when it is pressed', () => {
    const picked = vi.fn();
    fixture.componentInstance.picked.subscribe(picked);
    fixture.componentRef.setInput('selected', true);
    show({ id: 'i1', scope: 'ALL', name: 'Cofre', art: { kind: 'chest', tier: 1 }, quantity: 1 });

    tile()?.click();

    expect(tile()?.getAttribute('aria-pressed')).toBe('true');
    expect(picked).toHaveBeenCalledTimes(1);
  });
});
