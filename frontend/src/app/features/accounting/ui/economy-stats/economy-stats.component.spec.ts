import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { vi } from 'vitest';

import { COURSES_FIXTURE } from '../../data-access/accounting.fixtures';
import type { AccountingItem, CourseAccounting } from '../../data-access/accounting.models';
import { EconomyStatsComponent } from './economy-stats.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';

describe('EconomyStatsComponent', () => {
  let fixture: ComponentFixture<EconomyStatsComponent>;
  let host: HTMLElement;
  const [course] = COURSES_FIXTURE;

  const item = (
    id: string,
    kind: string,
    art: AccountingItem['art'],
    quantity: number,
  ): AccountingItem => ({
    id,
    name: id,
    art,
    kind,
    scope: 'ALL',
    quantity,
  });
  const show = (value: CourseAccounting): void => {
    fixture.componentRef.setInput('course', value);
    fixture.detectChanges();
  };
  const text = (): string => (host.textContent ?? '').replace(/\s+/g, ' ');
  /** The button of the filter of a cell (the help button of the name is another one). */
  const filterButton = (cell: string): HTMLButtonElement | null =>
    host.querySelector<HTMLButtonElement>(`.res.${cell} generic-button button`);

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n(), provideRouter([])],
      imports: [EconomyStatsComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(EconomyStatsComponent);
    host = fixture.nativeElement as HTMLElement;
    show(course);
  });

  it('shows the lives and the XP left to the next level, and leaves the coins to their own card', () => {
    expect(text()).toContain('4/5');
    expect(text()).toContain('4.540');
    expect(text()).toContain('340 / 700');
    expect(text()).toContain('Nivel 8 · faltan 360 XP para el 9');
    expect(text()).not.toContain('Monedas');
  });

  describe('the cells of the row', () => {
    it('are the lives and the XP, in that order', () => {
      expect(
        Array.from(host.querySelectorAll('.strip .res')).map(cell => cell.classList[1]),
      ).toEqual(['lives', 'xp']);
    });

    it('add the AI credits of LLM last, with a link to their screen instead of a filter', () => {
      fixture.componentRef.setInput('aiCredits', {
        shown: '37.400',
        full: '37.400',
        capped: false,
      });
      fixture.componentRef.setInput('aiCreditsLink', ['/courses', 'c1', 'my-ai-credits']);
      fixture.detectChanges();

      expect(
        Array.from(host.querySelectorAll('.strip .res')).map(cell => cell.classList[1]),
      ).toEqual(['lives', 'xp', 'ai']);
      const cell = host.querySelector('.res.ai');
      expect(cell?.textContent).toContain('Créditos de IA');
      expect(cell?.textContent).toContain('37.400');
      expect(cell?.querySelector('a')?.getAttribute('href')).toBe('/courses/c1/my-ai-credits');
      expect(cell?.querySelector('generic-button')).toBeNull();
      // Only the name and the figure, like the lives: no caption under the value.
      expect(cell?.querySelector('.res-sub')).toBeNull();
    });

    it('leave the AI credits out while LLM gives no figure', () => {
      fixture.componentRef.setInput('aiCredits', null);
      fixture.detectChanges();

      expect(host.querySelector('.res.ai')).toBeNull();
      expect(text()).not.toContain('Créditos de IA');
    });

    it('show the XP with the same name and total', () => {
      const xp = host.querySelector('.res.xp');

      expect(xp?.textContent).toContain('XP');
      expect(xp?.textContent).toContain('4.540');
    });

    it('filter the movements by lives or by XP', () => {
      const emitted = vi.fn();
      fixture.componentInstance.filter.subscribe(emitted);

      filterButton('lives')?.click();
      filterButton('xp')?.click();

      expect(emitted.mock.calls).toEqual([['lives'], ['xp']]);
    });

    it('mark the cell of the active filter and offer to clear it', () => {
      const emitted = vi.fn();
      fixture.componentInstance.filter.subscribe(emitted);
      fixture.componentRef.setInput('active', 'xp');
      fixture.detectChanges();

      expect(host.querySelector('.res.xp')?.classList).toContain('active');
      expect(host.querySelector('.res.lives')?.classList).not.toContain('active');
      expect(filterButton('xp')?.textContent?.trim()).toBe('Quitar filtro');

      filterButton('xp')?.click();

      expect(emitted).toHaveBeenCalledWith('all');
    });
  });

  describe('help', () => {
    const triggers = (): HTMLButtonElement[] =>
      Array.from(host.querySelectorAll<HTMLButtonElement>('app-help-hint button[aria-haspopup]'));

    it('explains the lives next to their name, and leaves the XP without help', () => {
      expect(triggers().map(button => button.getAttribute('aria-label'))).toEqual(['Ayuda: Vidas']);
      expect(host.querySelector('.lives .res-name app-help-hint')).not.toBeNull();
      expect(host.querySelector('.xp app-help-hint')).toBeNull();
    });

    it('does not take over the filter button of the lives', () => {
      const emitted = vi.fn();
      fixture.componentInstance.filter.subscribe(emitted);

      triggers()[0].click();

      expect(emitted).not.toHaveBeenCalled();
    });
  });

  it('says the last level is the maximum instead of pointing to a next one', () => {
    show({ ...course, level: 10, currentXp: 1000, levelXp: 1000 });

    expect(text()).toContain('Nivel 10 · nivel máximo');
    expect(text()).not.toContain('para el 11');
  });

  it('says the XP is unavailable instead of showing a level it does not know', () => {
    show({ ...course, xpUnavailable: true });

    expect(text()).toContain('XP no disponible');
    expect(text()).not.toContain('Nivel');
    expect(host.querySelector('[role="progressbar"]')).toBeNull();
  });

  it('does not talk about life potions: buying a life credits lives, it creates no item', () => {
    show({ ...course, unlockedItems: [item('potion', 'LIFE', { kind: 'heart', tier: 1 }, 2)] });

    expect(text()).not.toContain('poción');
    expect(text()).not.toContain('pociones');
  });

  describe('a figure past the cap', () => {
    it('shows "999.999+" for the XP, and the whole total to screen readers and on hover', () => {
      show({ ...course, totalXp: 12_345_678 });

      const num = host.querySelector('.res.xp .res-num');
      const figure = num?.querySelector('app-shown-figure');
      expect(num?.querySelector('[aria-hidden="true"]')?.textContent).toBe('999.999+');
      expect(num?.querySelector('.tpi-sr-only')?.textContent).toBe('12.345.678');
      expect(figure?.getAttribute('title')).toBe('12.345.678');
    });

    it('writes the XP whole, with no title, under the cap', () => {
      show({ ...course, totalXp: 999_999 });

      const figure = host.querySelector('.res.xp app-shown-figure');
      expect(figure?.textContent?.trim()).toBe('999.999');
      expect(figure?.hasAttribute('title')).toBe(false);
      expect(figure?.querySelector('.tpi-sr-only')).toBeNull();
    });

    it('shows the capped AI credits the same way', () => {
      fixture.componentRef.setInput('aiCredits', {
        shown: '999.999+',
        full: '1.234.567',
        capped: true,
      });
      fixture.detectChanges();

      const figure = host.querySelector('.res.ai app-shown-figure');
      expect(figure?.querySelector('[aria-hidden="true"]')?.textContent).toBe('999.999+');
      expect(figure?.querySelector('.tpi-sr-only')?.textContent).toBe('1.234.567');
      expect(figure?.getAttribute('title')).toBe('1.234.567');
    });
  });
});
