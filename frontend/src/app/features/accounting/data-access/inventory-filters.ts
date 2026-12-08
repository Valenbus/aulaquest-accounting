import type { AccountingItem, ItemScope } from './accounting.models';
import { compareText } from '../../../core/format';

/**
 * Filters of the available items of the inventory. Everything here works on what Accounting
 * returned and is recomputed on every change, never stored.
 */

/**
 * Item types the inventory names, as Accounting reports them (`itemType`). A bought life is
 * credited to the lives balance and never becomes an item, so `LIFE` is not one of them.
 */
export const ITEM_KINDS = [
  'SHIELD',
  'BOOST_XP',
  'BOOST_COINS',
  'STREAK_FREEZE',
  'LOOT_CHEST',
] as const;

export type ItemKind = (typeof ITEM_KINDS)[number];

/** Type of an item missing or not known yet by this screen, so it is still shown and counted. */
export const OTHER_KIND = 'OTHER';

/** Types offered in the filters menu, in order: every known one, then the rest together. */
export const FILTER_KINDS: readonly string[] = [...ITEM_KINDS, OTHER_KIND];

/**
 * Types the menu lists even when the student has none: the three the Mercado sells as items, and
 * "Otros", so a type added later can still be picked.
 */
export const ALWAYS_LISTED_KINDS: readonly string[] = [
  'SHIELD',
  'BOOST_XP',
  'BOOST_COINS',
  OTHER_KIND,
];

/**
 * Scopes offered in the filters, in order: the one that works across challenge types first, then
 * the ones tied to one type.
 */
export const FILTER_SCOPES: readonly ItemScope[] = ['ALL', 'PRACTICAL_ONLY', 'THEORETICAL_ONLY'];

function isKnownKind(kind: string | undefined): kind is ItemKind {
  return ITEM_KINDS.some(known => known === kind);
}

/** Orders of the available items, in the order the menu lists them. */
export const INVENTORY_SORTS = ['name', 'usesLeft', 'units', 'scope'] as const;
export type InventorySort = (typeof INVENTORY_SORTS)[number];

/** Order of the challenge types: practical, then theoretical, then the general items. */
const SCOPE_ORDER: Readonly<Record<ItemScope, number>> = {
  PRACTICAL_ONLY: 0,
  THEORETICAL_ONLY: 1,
  ALL: 2,
};

/** What the student narrowed the available items to; an empty list does not filter. */
export interface InventoryFilters {
  query: string;
  scopes: readonly string[];
  kinds: readonly string[];
}

export const NO_INVENTORY_FILTERS: InventoryFilters = {
  query: '',
  scopes: [],
  kinds: [],
};

/** One item of the stock with its units that are not in the backpack. */
export interface InventoryEntry {
  item: AccountingItem;
  free: readonly unknown[];
}

/**
 * Type of an item, as a filter value.
 * @param item item of the inventory
 * @returns its Accounting type, or `OTHER` when it is missing or unknown
 */
export function kindOf(item: AccountingItem): string {
  return isKnownKind(item.kind) ? item.kind : OTHER_KIND;
}

/**
 * Whether any filter is on, so "Limpiar filtros" has something to clear.
 * @param filters filters of the inventory
 * @returns `true` when one of them narrows the items
 */
export function hasInventoryFilters(filters: InventoryFilters): boolean {
  return filters.query.trim() !== '' || filters.scopes.length > 0 || filters.kinds.length > 0;
}

/** The two groups of checkboxes of the filters menu. */
export type InventoryFacet = 'scopes' | 'kinds';

/** Value of an item in a group: its scope or its type. */
function facetValue(item: AccountingItem, facet: InventoryFacet): string {
  return facet === 'scopes' ? item.scope : kindOf(item);
}

/** Whether an item passes the name search and the checked options of one group. */
function passes(item: AccountingItem, filters: InventoryFilters, facet: InventoryFacet): boolean {
  const picked = filters[facet];
  return picked.length === 0 || picked.includes(facetValue(item, facet));
}

function matchesQuery(item: AccountingItem, query: string): boolean {
  const needle = query.trim().toLowerCase();
  return needle === '' || item.name.toLowerCase().includes(needle);
}

/**
 * Entries that pass every filter: name search, scope and type.
 * @param entries available items
 * @param filters filters of the inventory
 * @returns the entries left, in the same order
 */
export function filterInventory<T extends InventoryEntry>(
  entries: readonly T[],
  filters: InventoryFilters,
): T[] {
  return entries.filter(
    ({ item }) =>
      matchesQuery(item, filters.query) &&
      passes(item, filters, 'scopes') &&
      passes(item, filters, 'kinds'),
  );
}

/**
 * Items each option of a group would list if it were checked: the search and the other group
 * apply, the other options of the same group do not. Counts items, not their units.
 * @param entries available items
 * @param filters filters of the inventory
 * @param facet group whose options are counted
 * @returns items by option value; an option with none is missing
 */
export function facetCounts(
  entries: readonly InventoryEntry[],
  filters: InventoryFilters,
  facet: InventoryFacet,
): Map<string, number> {
  const other: InventoryFacet = facet === 'scopes' ? 'kinds' : 'scopes';
  const counts = new Map<string, number>();
  for (const { item } of entries) {
    if (!matchesQuery(item, filters.query) || !passes(item, filters, other)) continue;
    const value = facetValue(item, facet);
    counts.set(value, (counts.get(value) ?? 0) + 1);
  }
  return counts;
}

/** Uses left of an item: its charges, or one for an item used once. */
function usesLeft(item: AccountingItem): number {
  return item.remainingUses ?? 1;
}

/**
 * Entries in the order the student picked; ties keep the alphabetical order.
 * @param entries entries to order
 * @param sort `name` (A to Z), `usesLeft` (fewest uses left first, to spend the items already
 *   started), `units` (most free units first) or `scope` (practical, theoretical, then
 *   exercises-only and general items)
 * @param locale locale that orders the names; the default language when omitted
 * @returns a new ordered list
 */
export function sortInventory<T extends InventoryEntry>(
  entries: readonly T[],
  sort: InventorySort,
  locale?: string,
): T[] {
  const byName = (a: T, b: T): number => compareText(a.item.name, b.item.name, locale);
  const compare: Record<InventorySort, (a: T, b: T) => number> = {
    name: byName,
    usesLeft: (a, b) => usesLeft(a.item) - usesLeft(b.item) || byName(a, b),
    units: (a, b) => b.free.length - a.free.length || byName(a, b),
    scope: (a, b) => SCOPE_ORDER[a.item.scope] - SCOPE_ORDER[b.item.scope] || byName(a, b),
  };
  return [...entries].sort(compare[sort]);
}
