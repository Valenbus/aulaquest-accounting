import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';

import { BAG_ROW_SECTIONS } from '../../data-access/accounting.models';
import type { AccountingItem } from '../../data-access/accounting.models';
import { EQUIPPABLE_EFFECTS, SLOTS_PER_ROW } from '../../data-access/equip-layout';
import type { BagSlot } from '../../data-access/equip-layout';
import { InventorySuitcaseComponent } from './inventory-suitcase.component';
import type { SuitcaseRow } from './inventory-suitcase.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import { ItemViewer3dComponent } from '../item-viewer-3d/item-viewer-3d.component';

const BOOK: AccountingItem = {
  id: 'i1',
  scope: 'PRACTICAL_ONLY',
  name: 'Libro',
  art: { kind: 'shield', tier: 1 },
  quantity: 1,
};

/** One practical row: the book in the first slot, the second free and chosen. */
const ROWS: SuitcaseRow[] = [
  {
    row: 'PRACTICAL',
    section: BAG_ROW_SECTIONS[0],
    filled: true,
    cells: [
      {
        id: 'u1',
        item: BOOK,
        label: 'Libro',
        state: 'empty',
        chosen: false,
        locked: false,
        picked: false,
      },
      {
        id: null,
        item: null,
        label: 'Libre',
        state: 'ready',
        chosen: true,
        locked: false,
        picked: false,
      },
    ],
  },
];

/**
 * The styles the component put in the document, as text and without the attributes of its view
 * encapsulation and the `::ng-deep` marks, in one line: for the rules a test environment cannot compute, like `var()` or a media query.
 */
const css = (): string =>
  Array.from(document.querySelectorAll('style'))
    .map(style => style.textContent ?? '')
    .join('\n')
    .replace(/\[_ng(?:content|host)-[^\]]+\]/g, '')
    .replace(/\s+/g, ' ');

describe('InventorySuitcaseComponent', () => {
  let fixture: ComponentFixture<InventorySuitcaseComponent>;
  let host: HTMLElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n()],
      imports: [InventorySuitcaseComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(InventorySuitcaseComponent);
    host = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput('label', 'Mochila de Angular');
    fixture.componentRef.setInput('backpack', { emblemText: 'AN' });
    fixture.componentRef.setInput('usedLabel', '1 de 2 espacios usados');
    fixture.componentRef.setInput('used', 1);
    fixture.componentRef.setInput('capacity', 2);
    fixture.componentRef.setInput('rows', ROWS);
    fixture.componentRef.setInput('canEnter', () => true);
    fixture.detectChanges();
  });

  it('is a region named after the backpack, with one mark per slot lit for the ones in use', () => {
    expect(host.getAttribute('role')).toBe('region');
    expect(host.getAttribute('aria-label')).toBe('Mochila de Angular');
    expect(host.querySelectorAll('.slot-meter i').length).toBe(2);
    expect(host.querySelectorAll('.slot-meter i.on').length).toBe(1);
  });

  it('draws the design of the full screen: the panel title, the name of each row and the 72px slots', () => {
    expect(host.querySelector('.panel-title h2')?.textContent?.trim()).toBe('Ítems equipados');
    expect(host.querySelector('.pack-title')).toBeNull();
    expect(host.querySelector('.comp-name')).not.toBeNull();
    expect(host.querySelector('.compartment generic-badge')).toBeNull();
    // The kit tile, drawn larger by a class of the draggable so the copy that floats while it is
    // dragged (hung from the body) is drawn the same size.
    expect(
      host.querySelector('.drag.large-tile app-accounting-item-slot generic-item-tile'),
    ).not.toBeNull();
    expect(host.querySelector('app-accounting-item-slot button.card')).toBeNull();
    const equipped = host.querySelector<HTMLElement>('.compartment .drag');
    expect(equipped?.classList).toContain('glow');
    expect(equipped?.dataset['glow']).toBe('practice');
  });

  it('keeps the look it had in the map menu: the title with its help beside the meter, badges for the rows and the kit tile', () => {
    fixture.componentRef.setInput('horizontal', true);
    fixture.detectChanges();

    expect(host.querySelector('.panel-title')).toBeNull();
    expect(host.querySelector('.pack-meta h2.pack-title')?.textContent?.trim()).toBe(
      'Ítems equipados',
    );
    expect(host.querySelector('.comp-name')).toBeNull();
    expect(host.querySelector('.compartment generic-badge')).not.toBeNull();
    expect(host.querySelector('app-accounting-item-slot generic-item-tile')).not.toBeNull();
    expect(host.querySelector('app-accounting-item-slot button.card')).toBeNull();
    expect(host.querySelector('.drag.large-tile')).toBeNull();
  });

  it('has the backpack show how many items are equipped, not the course initials', () => {
    const viewer = fixture.debugElement.query(By.directive(ItemViewer3dComponent))
      .componentInstance as ItemViewer3dComponent;
    // The picture shown while the 3D model loads, or with no WebGL, says the same.
    const picture = (): string =>
      host.querySelector('app-accounting-backpack .emblem')?.textContent?.trim() ?? '';
    expect(viewer.plateText()).toBe('1');
    expect(picture()).toBe('1');
    // A screen reader hears the count too: the picture is named with it.
    expect(viewer.label()).toBe('Mochila de Angular: 1 de 2 espacios usados');

    fixture.componentRef.setInput('used', 3);
    fixture.detectChanges();
    expect(viewer.plateText()).toBe('3');
    expect(picture()).toBe('3');
    expect(picture()).not.toContain('AN');
  });

  it('puts the title with the help of the items a challenge uses first, the meter with the equip help next and the slots in use last', () => {
    const labelOf = (row: Element): string | null | undefined =>
      row.querySelector('app-help-hint button[aria-haspopup]')?.getAttribute('aria-label');
    const titleRow = host.querySelector('.panel-title')!;
    const meterRow = host.querySelector('.pack-meta .title-row')!;

    expect(titleRow.querySelector('h2')?.textContent?.trim()).toBe('Ítems equipados');
    expect(labelOf(titleRow)).toBe('Ayuda: ¿Qué ítems se usan en un desafío?');
    expect(meterRow.querySelector('.slot-meter')).not.toBeNull();
    expect(labelOf(meterRow)).toBe('Ayuda: Cómo equipar');
    expect(host.querySelector('.pack-meta')?.lastElementChild?.classList).toContain('meta');
  });

  it('says the row decides the challenges and the professor sets the maximum', () => {
    Array.from(host.querySelectorAll<HTMLButtonElement>('app-help-hint button[aria-haspopup]'))
      .find(
        button => button.getAttribute('aria-label') === 'Ayuda: ¿Qué ítems se usan en un desafío?',
      )
      ?.click();
    fixture.detectChanges();

    expect(document.body.textContent).toContain('La fila decide en qué desafíos se usa el ítem');
    expect(document.body.textContent).toContain('En un examen solo entran los ítems con E.');
    expect(document.body.textContent).toContain(
      'hasta el máximo que fije el profesor para el desafío.',
    );
  });

  it('has as many slots per row as effects that can be equipped', () => {
    expect(SLOTS_PER_ROW).toBe(EQUIPPABLE_EFFECTS.length);
  });

  it('draws the unit of a filled slot and rings the chosen free one', () => {
    const drops = host.querySelectorAll('.drop');

    expect(drops[0].querySelector('app-accounting-item-slot')).not.toBeNull();
    expect(drops[1].classList.contains('chosen')).toBe(true);
  });

  it('reports a free slot pressed, with its row and position', () => {
    const chosen: BagSlot[] = [];
    fixture.componentInstance.chosen.subscribe(slot => chosen.push(slot));

    host.querySelector<HTMLElement>('.drop:nth-child(2) generic-item-slot')?.click();

    expect(chosen).toEqual([{ row: 'PRACTICAL', index: 1 }]);
  });

  it('shows what it has to say under the slots', () => {
    fixture.componentRef.setInput('status', 'Elegiste un espacio de Prácticos.');
    fixture.detectChanges();

    expect(host.querySelector('.target')?.textContent).toContain('Elegiste un espacio');
  });

  describe('the dashed border of a free slot', () => {
    it('is the large slot of the kit, which draws its own dashed outline', () => {
      const free = host.querySelectorAll('generic-item-slot .tpi-slot');

      expect(free.length).toBeGreaterThan(0);
      free.forEach(slot => expect(slot.classList.contains('tpi-size-lg')).toBe(true));
      // A second dashed border drawn here would sit over the one of the kit.
      expect(css()).not.toMatch(/\.tpi-slot[^{]*::before/);
    });

    it('turns into a solid border on the chosen slot', () => {
      expect(css()).toContain('.drop.chosen .tpi-slot .outline { display: none; }');
      expect(css()).toContain('border-style: solid');
    });
  });
});
