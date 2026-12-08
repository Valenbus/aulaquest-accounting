import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { GenericTooltip } from '@2026-p4-fe/ui';

import { HttpGenericService } from '../../../../core/http';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import type { BackendInventoryItem } from '../../data-access/accounting-http/backend-accounting.dto';
import { readAttemptItems, saveAttemptItems } from '../../data-access/attempt-items';
import { AttemptItemsComponent } from './attempt-items.component';

const ITEMS_URL = '/api/accounting/courses/c-1/accounts/me/items';

function unit(
  id: string,
  name: string,
  status: BackendInventoryItem['status'],
  extra: Partial<BackendInventoryItem> = {},
): BackendInventoryItem {
  return {
    itemInstanceId: id,
    itemName: name,
    itemType: 'SHIELD',
    applicableChallengeScope: 'ALL',
    usableInExams: true,
    status,
    createdDatetime: '2026-10-19T10:00:00Z',
    ...extra,
  };
}

describe('AttemptItemsComponent', () => {
  let fixture: ComponentFixture<AttemptItemsComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [AttemptItemsComponent],
      providers: [
        provideSpanishI18n(),
        provideHttpClient(),
        provideHttpClientTesting(),
        HttpGenericService,
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(AttemptItemsComponent);
  });

  afterEach(() => {
    http.verify();
    sessionStorage.clear();
    vi.useRealTimers();
  });

  function render(inputs: { courseId?: string | null; settled?: boolean } = {}): void {
    fixture.componentRef.setInput(
      'courseId',
      inputs.courseId === undefined ? 'c-1' : inputs.courseId,
    );
    fixture.componentRef.setInput('challengeId', 'chal-1');
    fixture.componentRef.setInput('attemptId', 'att-1');
    fixture.componentRef.setInput('settled', inputs.settled ?? false);
    fixture.detectChanges();
  }

  async function answer(items: BackendInventoryItem[]): Promise<void> {
    http.expectOne(ITEMS_URL).flush({ items });
    await fixture.whenStable();
    fixture.detectChanges();
  }

  const box = (): HTMLElement | null =>
    (fixture.nativeElement as HTMLElement).querySelector('[data-testid="attempt-items"]');
  const text = (): string => box()?.textContent?.replace(/\s+/g, ' ').trim() ?? '';
  const toggle = (): HTMLButtonElement | null =>
    box()?.querySelector<HTMLButtonElement>('.toggle button') ?? null;
  /** What the "?" next to the hide button explains right now. */
  const helpText = (): string =>
    (
      fixture.debugElement.query(By.directive(GenericTooltip))?.componentInstance as
        GenericTooltip | undefined
    )?.text() ?? '';
  const rowsText = (): (string | undefined)[] =>
    [...(box()?.querySelectorAll('li') ?? [])].map(li =>
      li.textContent?.replace(/\s+/g, ' ').trim(),
    );

  /** The items the student agreed to enter with, as the roadmap keeps them. */
  function enteredWith(...names: [string, string][]): void {
    saveAttemptItems('att-1', {
      items: names.map(([id, name]) => ({ id, name })),
      courseId: 'c-1',
      challengeId: 'chal-1',
    });
  }

  it('shows, closed, the confirmed items and whether the Motor took each while in progress', async () => {
    enteredWith(['a', 'Escudo'], ['b', 'Poción']);
    render();
    await answer([
      unit('a', 'Escudo', 'RESERVED'),
      unit('b', 'Poción', 'EQUIPPED'),
      unit('stale', 'Bomba', 'RESERVED'),
    ]);

    expect(text()).toContain('Entraste con estos ítems');
    expect(rowsText()).toEqual(['Escudo', 'Poción No se usó todavía']);
    // The explanations live in the "?", not under the list.
    expect(text()).not.toContain('se gastan según el resultado');
    expect(helpText()).toBe(
      'Quedan reservados para este intento y se gastan según el resultado. ' +
        'Los ítems marcados «No se usó todavía» siguen equipados y no se gastan.',
    );
    expect(toggle()?.getAttribute('aria-expanded')).toBe('false');
  });

  it('keeps showing the items the challenge did not take, with no button to read again', async () => {
    enteredWith(['a', 'Escudo']);
    render();
    await answer([unit('a', 'Escudo', 'EQUIPPED')]);

    expect(rowsText()).toEqual(['Escudo No se usó todavía']);
    expect(text()).not.toContain('Actualizar');
  });

  it('reads the course and challenge kept on entry when the address does not bring them', async () => {
    enteredWith(['a', 'Escudo']);
    fixture.componentRef.setInput('courseId', null);
    fixture.componentRef.setInput('challengeId', null);
    fixture.componentRef.setInput('attemptId', 'att-1');
    fixture.detectChanges();
    await answer([unit('a', 'Escudo', 'RESERVED')]);

    expect(rowsText()).toEqual(['Escudo']);
  });

  it('shows nothing when the attempt entered without items, whatever else is reserved', async () => {
    render();
    await answer([unit('stale', 'Bomba', 'RESERVED'), unit('b', 'Poción', 'EQUIPPED')]);

    expect(box()).toBeNull();
  });

  it("names a resumed attempt's items, kept without name or sprite, from the inventory", async () => {
    saveAttemptItems('att-1', {
      items: [{ id: 'a', name: '' }],
      courseId: 'c-1',
      challengeId: 'chal-1',
    });
    render();
    await answer([unit('a', 'Escudo', 'RESERVED', { iconShape: 2, iconVariant: 'crimson' })]);

    expect(rowsText()).toEqual(['Escudo']);
    const icon = box()?.querySelector('.items generic-item-icon');
    expect(icon).not.toBeNull();
  });

  it('never leaves a blank row when the inventory cannot name a resumed item', async () => {
    saveAttemptItems('att-1', {
      items: [{ id: 'a', name: '' }],
      courseId: 'c-1',
      challengeId: 'chal-1',
    });
    render();
    toggle()?.click();
    fixture.detectChanges();
    // Being read: a placeholder, not an empty name.
    expect(box()?.querySelector('.items .name-placeholder')).not.toBeNull();

    http.expectOne(ITEMS_URL).flush('down', { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();
    fixture.detectChanges();

    expect(rowsText()[0]).toContain('Ítem reservado');
  });

  it('stops the placeholder of the state when the inventory fails, instead of loading forever', async () => {
    saveAttemptItems('att-1', {
      items: [{ id: 'a', name: 'Escudo' }],
      courseId: 'c-1',
      challengeId: 'chal-1',
    });
    render();
    toggle()?.click();
    fixture.detectChanges();
    expect(box()?.querySelector('.items .badge-placeholder')).not.toBeNull();

    http.expectOne(ITEMS_URL).flush('down', { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();
    fixture.detectChanges();

    // Its state is unknown: no badge, like a reserved item, and nothing that reads as loading.
    expect(box()?.querySelector('.items .badge-placeholder')).toBeNull();
    expect(box()?.querySelector('.items generic-badge')).toBeNull();
  });

  it('says the state of the items could not be read, and reads it again from "Reintentar"', async () => {
    saveAttemptItems('att-1', {
      items: [{ id: 'a', name: 'Escudo' }],
      courseId: 'c-1',
      challengeId: 'chal-1',
    });
    render();
    toggle()?.click();
    fixture.detectChanges();
    expect(box()?.querySelector('.state-unknown')).toBeNull();

    http.expectOne(ITEMS_URL).flush('down', { status: 503, statusText: 'Unavailable' });
    await fixture.whenStable();
    fixture.detectChanges();

    // A spent item would read like a reserved one: the line says the state is unknown.
    const notice = box()?.querySelector('.state-unknown');
    expect(notice?.textContent).toContain('No pudimos revisar el estado de los ítems');
    notice?.querySelector('button')?.click();
    fixture.detectChanges();
    await answer([unit('a', 'Escudo', 'CONSUMED')]);

    expect(box()?.querySelector('.state-unknown')).toBeNull();
    expect(text()).toContain('Ya se gastó');
  });

  it('shows nothing when Accounting has no entry for the attempt, whatever it reserved', async () => {
    render();
    await answer([unit('a', 'Escudo', 'RESERVED')]);

    expect(box()).toBeNull();
    expect(readAttemptItems('att-1')).toBeNull();
  });

  it('goes away, and stops reading the inventory, once the attempt has its result', async () => {
    enteredWith(['a', 'Escudo']);
    render();
    await answer([unit('a', 'Escudo', 'RESERVED')]);
    expect(box()).not.toBeNull();

    fixture.componentRef.setInput('settled', true);
    fixture.detectChanges();

    // The summary of the result tells what became of the items.
    expect(box()).toBeNull();
    http.expectNone(ITEMS_URL);
  });

  it('shows nothing, and reads nothing, when the attempt is opened with its result', () => {
    enteredWith(['a', 'Escudo']);
    render({ settled: true });

    expect(box()).toBeNull();
    http.expectNone(ITEMS_URL);
  });

  it('hides the items for the attempt only once the student confirms it', async () => {
    enteredWith(['a', 'Escudo']);
    render();
    await answer([unit('a', 'Escudo', 'RESERVED')]);
    const modalButton = (label: string): HTMLElement | undefined =>
      [...document.querySelectorAll<HTMLElement>('generic-confirm-modal button')].find(
        button => button.textContent?.trim() === label,
      );

    // The hide button leads the line, and the help comes right after it.
    const bar = box()?.querySelector('.bar');
    expect(bar?.firstElementChild?.getAttribute('aria-label')).toBe(
      'Ocultar los ítems del intento',
    );
    expect(bar?.children[1]?.tagName.toLowerCase()).toBe('generic-tooltip');
    box()
      ?.querySelector<HTMLButtonElement>('button[aria-label="Ocultar los ítems del intento"]')
      ?.click();
    fixture.detectChanges();
    modalButton('Cancelar')?.click();
    fixture.detectChanges();
    expect(box()).not.toBeNull();

    box()
      ?.querySelector<HTMLButtonElement>('button[aria-label="Ocultar los ítems del intento"]')
      ?.click();
    fixture.detectChanges();
    modalButton('Ocultar')?.click();
    fixture.detectChanges();

    expect(box()).toBeNull();
    expect(sessionStorage.getItem('educa_attempt_items_hidden:att-1')).toBe('1');
  });

  it('draws the kept entry at once, with placeholders until the inventory answers', async () => {
    enteredWith(['a', 'Escudo'], ['b', 'Poción']);
    render();

    expect(box()).not.toBeNull();
    expect(toggle()?.textContent).toContain('2');
    expect(box()?.querySelectorAll('generic-skeleton')).toHaveLength(2);
    expect(box()?.querySelector('generic-badge')).toBeNull();

    await answer([unit('a', 'Escudo', 'RESERVED'), unit('b', 'Poción', 'RESERVED')]);

    expect(box()?.querySelector('generic-skeleton')).toBeNull();
    expect(rowsText()).toEqual(['Escudo', 'Poción']);
  });

  it('is a single closed line while answering, and opens its detail from the button', async () => {
    enteredWith(['a', 'Escudo']);
    render();
    await answer([unit('a', 'Escudo', 'RESERVED')]);
    const panel = (): HTMLElement | null =>
      box()?.querySelector<HTMLElement>(`#${toggle()?.getAttribute('aria-controls')}`) ?? null;

    expect(panel()?.hidden).toBe(true);

    toggle()?.click();
    fixture.detectChanges();

    expect(toggle()?.getAttribute('aria-expanded')).toBe('true');
    expect(panel()?.hidden).toBe(false);
  });

  it('opens only when asked, and closes with Esc', async () => {
    enteredWith(['a', 'Escudo']);
    render();
    await answer([unit('a', 'Escudo', 'RESERVED')]);

    expect(toggle()?.getAttribute('aria-expanded')).toBe('false');
    toggle()?.click();
    fixture.detectChanges();
    expect(toggle()?.getAttribute('aria-expanded')).toBe('true');

    (fixture.nativeElement as HTMLElement).dispatchEvent(
      new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }),
    );
    fixture.detectChanges();

    expect(toggle()?.getAttribute('aria-expanded')).toBe('false');
    expect(document.activeElement).toBe(toggle());
  });

  it('renders nothing and reads nothing without the course', () => {
    render({ courseId: null });

    http.expectNone(ITEMS_URL);
    expect(box()).toBeNull();
  });
});
