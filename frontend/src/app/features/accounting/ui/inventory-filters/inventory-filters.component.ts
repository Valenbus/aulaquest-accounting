import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';

import { GenericFilter, GenericSearchField, GenericSelect } from '@2026-p4-fe/ui';
import type {
  GenericFilterGroup,
  GenericFilterSelection,
  GenericSelectOption,
} from '@2026-p4-fe/ui';

import type {
  InventoryFacet,
  InventoryFilters,
  InventorySort,
} from '../../data-access/inventory-filters';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { ListFilterBarComponent } from '../../../../shared/ui/list-filter-bar/list-filter-bar.component';

/** One option of a group, with the items it would list. */
export interface FilterMenuOption {
  value: string;
  label: string;
  count: number;
}

/** A filter of the available items: a titled group of options. Nothing picked means the group does
 * not narrow the list; each option says how many items it would list. */
export interface FilterMenu {
  id: InventoryFacet;
  label: string;
  options: FilterMenuOption[];
}

/**
 * Filters of the available items on the standard filter bar: the search, the kit filter button with
 * its panel of titled groups, and the order. It reports every change; the inventory keeps the
 * filters and the order, and says how many items are left. The list goes below, inside it.
 */
@Component({
  selector: 'app-inventory-filters',
  imports: [TPipe, GenericFilter, GenericSearchField, GenericSelect, ListFilterBarComponent],
  templateUrl: './inventory-filters.component.html',
  styleUrl: './inventory-filters.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class InventoryFiltersComponent {
  private readonly i18n = inject(I18nPort);

  /** The map menu keeps the available strip compact without the full filter toolbar. */
  readonly compact = input(false);
  readonly filters = input.required<InventoryFilters>();
  readonly menus = input.required<FilterMenu[]>();
  readonly sortOptions = input.required<GenericSelectOption[]>();
  readonly sort = input.required<InventorySort>();
  /** Items the filters leave, for the count the bar announces. */
  readonly total = input.required<number>();

  readonly filtersChange = output<Partial<InventoryFilters>>();
  readonly sortChange = output<string>();

  /** The groups of the filter button; each option says in its label how many items it lists. */
  protected readonly groups = computed((): GenericFilterGroup[] => {
    this.i18n.lang();
    return this.menus().map(menu => ({
      key: menu.id,
      label: menu.label,
      options: menu.options.map(option => ({
        value: option.value,
        label: this.i18n.t('accounting.inventory.filters.option', {
          label: option.label,
          count: option.count,
        }),
      })),
    }));
  });
  /** The order says what it is inside the selector ("Ordenar por: Nombre"), with no label above it. */
  protected readonly sortChoices = computed((): GenericSelectOption[] => {
    this.i18n.lang();
    return this.sortOptions().map(option => ({
      ...option,
      label: this.i18n.t('accounting.inventory.filters.sortOption', { label: option.label }),
    }));
  });
  /** What the filter button shows as picked, keyed by group. */
  protected readonly selection = computed((): GenericFilterSelection => ({
    scopes: this.filters().scopes,
    kinds: this.filters().kinds,
  }));
  /** The kit button reports the whole selection, so both groups are sent, an empty one included. */
  protected select(selection: GenericFilterSelection): void {
    this.filtersChange.emit({
      scopes: [...(selection['scopes'] ?? [])],
      kinds: [...(selection['kinds'] ?? [])],
    });
  }
}
