import { AccountingItem, ITEM_SCOPE_SECTIONS, ScopedItems } from './accounting.models';

/**
 * Inventory helpers shared by the inventory views. Everything here is derived from what
 * Accounting returned and never stored.
 */

/** Total units of a list of items. */
export function countUnits(items: readonly AccountingItem[]): number {
  return items.reduce((total, item) => total + item.quantity, 0);
}

/** Items grouped by scope, in display order; scopes without items are left out. */
export function groupByScope(items: readonly AccountingItem[]): ScopedItems[] {
  return ITEM_SCOPE_SECTIONS.map(section => ({
    section,
    items: items.filter(item => item.scope === section.scope),
  })).filter(group => group.items.length > 0);
}

/** Items whose name contains `query`, ignoring case and surrounding spaces. */
export function filterByName(items: readonly AccountingItem[], query: string): AccountingItem[] {
  const needle = query.trim().toLowerCase();
  return needle === ''
    ? [...items]
    : items.filter(item => item.name.toLowerCase().includes(needle));
}
