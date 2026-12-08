import type { DebugElement } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';

import { GenericFilter, GenericSearchField, GenericSelect } from '@2026-p4-fe/ui';

import { NO_INVENTORY_FILTERS } from '../../data-access/inventory-filters';
import type { InventoryFilters } from '../../data-access/inventory-filters';
import { InventoryFiltersComponent } from './inventory-filters.component';
import type { FilterMenu } from './inventory-filters.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';

const SCOPES: FilterMenu = {
  id: 'scopes',
  label: 'Dónde sirve',
  options: [
    { value: 'PRACTICAL_ONLY', label: 'Prácticos', count: 1 },
    { value: 'THEORETICAL_ONLY', label: 'Teóricos', count: 2 },
  ],
};
const KINDS: FilterMenu = {
  id: 'kinds',
  label: 'Tipo',
  options: [{ value: 'SHIELD', label: 'Escudos', count: 3 }],
};

/**
 * The styles the component put in the document, as text and without the attributes of its view
 * encapsulation and the `::ng-deep` marks, in one line: for the rules a test environment cannot
 * compute, like a media query.
 */
const css = (): string =>
  Array.from(document.querySelectorAll('style'))
    .map(style => style.textContent ?? '')
    .join('\n')
    .replace(/\[_ng(?:content|host)-[^\]]+\]/g, '')
    .replace(/\s+/g, ' ');

describe('InventoryFiltersComponent', () => {
  let fixture: ComponentFixture<InventoryFiltersComponent>;
  let host: HTMLElement;
  /** Every change the filters reported, in order. */
  let changes: Partial<InventoryFilters>[];
  let sorts: string[];

  const show = (filters: InventoryFilters): void => {
    fixture.componentRef.setInput('filters', filters);
    fixture.detectChanges();
  };
  const filterDebug = (): DebugElement => fixture.debugElement.query(By.directive(GenericFilter));
  const filter = (): GenericFilter => filterDebug().componentInstance as GenericFilter;

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n()],
      imports: [InventoryFiltersComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(InventoryFiltersComponent);
    host = fixture.nativeElement as HTMLElement;
    fixture.componentRef.setInput('menus', [SCOPES, KINDS]);
    fixture.componentRef.setInput('sortOptions', [
      { value: 'name', label: 'Nombre' },
      { value: 'units', label: 'Más unidades' },
    ]);
    fixture.componentRef.setInput('sort', 'name');
    fixture.componentRef.setInput('total', 4);
    changes = [];
    sorts = [];
    fixture.componentInstance.filtersChange.subscribe(change => changes.push(change));
    fixture.componentInstance.sortChange.subscribe(sort => sorts.push(sort));
    show(NO_INVENTORY_FILTERS);
  });

  it('lays the controls out on the standard filter bar, named for the inventory', () => {
    const bar = host.querySelector('app-list-filter-bar .filter-bar');

    expect(bar?.getAttribute('role')).toBe('search');
    expect(bar?.getAttribute('aria-label')).toBe('Filtros del inventario');
  });

  it('is made only of kit controls: the search, the filter button and the order', () => {
    expect(host.querySelector('generic-search-field')).not.toBeNull();
    expect(host.querySelector('generic-filter')).not.toBeNull();
    expect(host.querySelector('generic-select')).not.toBeNull();
    expect(
      host.querySelector('generic-filter-chips, generic-checkbox, generic-radio-group'),
    ).toBeNull();
  });

  it('reports the search as the student types', () => {
    fixture.debugElement
      .query(By.directive(GenericSearchField))
      .triggerEventHandler('valueChange', 'caja');

    expect(changes.at(-1)).toEqual({ query: 'caja' });
  });

  it('gives the filter button a titled group per filter, saying how many items each option lists', () => {
    const groups = filter().groups();

    expect(groups.map(group => group.label)).toEqual(['Dónde sirve', 'Tipo']);
    expect(groups[0].options.map(option => option.label)).toEqual([
      'Prácticos (1)',
      'Teóricos (2)',
    ]);
    expect(groups[1].options.map(option => option.label)).toEqual(['Escudos (3)']);
  });

  it('shows as picked what is in the filters', () => {
    show({ ...NO_INVENTORY_FILTERS, scopes: ['THEORETICAL_ONLY'], kinds: ['SHIELD'] });

    expect(filter().value()).toEqual({ scopes: ['THEORETICAL_ONLY'], kinds: ['SHIELD'] });
  });

  it('reports both groups whenever the picked options change', () => {
    filterDebug().triggerEventHandler('valueChange', { scopes: ['PRACTICAL_ONLY'] });

    expect(changes.at(-1)).toEqual({ scopes: ['PRACTICAL_ONLY'], kinds: [] });

    filterDebug().triggerEventHandler('valueChange', {
      scopes: [],
      kinds: ['SHIELD'],
    });

    expect(changes.at(-1)).toEqual({ scopes: [], kinds: ['SHIELD'] });
  });

  it('has no "Limpiar filtros" button in the bar: the panel of the filter button clears its options', () => {
    show({ ...NO_INVENTORY_FILTERS, scopes: ['PRACTICAL_ONLY'], kinds: ['SHIELD'] });

    expect(host.querySelector('.clear')).toBeNull();
    expect(filter().clearLabel()).toBe('Limpiar');
  });

  it('says how many items are left in one result count', () => {
    const counts = host.querySelectorAll('[role="status"]');

    expect(counts.length).toBe(1);
    expect(counts[0].textContent?.trim()).toBe('4 resultados');

    fixture.componentRef.setInput('total', 1);
    fixture.detectChanges();

    expect(host.querySelector('[role="status"]')?.textContent?.trim()).toBe('1 resultado');
  });

  it('offers the order in a select that says it inside, with no label above, and reports the pick', () => {
    const select = fixture.debugElement.query(By.directive(GenericSelect));
    const component = select.componentInstance as GenericSelect;

    expect(component.label()).toBe('');
    expect(component.ariaLabel()).toBe('Ordenar por');
    expect(component.options().map(option => option.label)).toEqual([
      'Ordenar por: Nombre',
      'Ordenar por: Más unidades',
    ]);
    expect(component.options().map(option => option.value)).toEqual(['name', 'units']);

    select.triggerEventHandler('valueChange', 'units');

    expect(sorts).toEqual(['units']);
  });

  it('hangs the menu of the order from the right edge of its button on a narrow screen', () => {
    // The button fills the row there, so a menu wider than it would run past the edge of the screen.
    const rule =
      /@media \(width < 30rem\) \{.*?\.tpi-select-listbox \{([^}]*)\}/.exec(css())?.[1] ?? '';

    expect(rule).toContain('inset-inline: auto 0');
  });
});
