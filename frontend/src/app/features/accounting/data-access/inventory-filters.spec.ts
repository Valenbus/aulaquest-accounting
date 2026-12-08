import type { AccountingItem } from './accounting.models';
import {
  ALWAYS_LISTED_KINDS,
  FILTER_KINDS,
  FILTER_SCOPES,
  INVENTORY_SORTS,
  NO_INVENTORY_FILTERS,
  facetCounts,
  filterInventory,
  hasInventoryFilters,
  kindOf,
  sortInventory,
} from './inventory-filters';
import type { InventoryEntry } from './inventory-filters';

describe('inventory filters', () => {
  const entry = (name: string, item: Partial<AccountingItem> = {}, free = 1): InventoryEntry => ({
    item: {
      id: name,
      name,
      art: { kind: 'chest', tier: 1 },
      scope: 'ALL',
      quantity: free,
      ...item,
    },
    free: Array.from({ length: free }, (_, i) => `${name}#${i}`),
  });
  const names = (entries: readonly InventoryEntry[]): string[] => entries.map(e => e.item.name);

  const shield = entry('Escudo', { kind: 'SHIELD', scope: 'PRACTICAL_ONLY', remainingUses: 2 }, 3);
  const streak = entry('Racha', { kind: 'STREAK_FREEZE', scope: 'THEORETICAL_ONLY' });
  const boost = entry('Boost de XP', { kind: 'BOOST_XP', remainingUses: 1, maxCharges: 3 }, 2);
  const mystery = entry('Misterio', { kind: 'NEW_THING' });
  const all = [shield, streak, boost, mystery];

  it('reads a missing, unknown or life type as "other", since a bought life is never an item', () => {
    expect(kindOf(shield.item)).toBe('SHIELD');
    expect(kindOf(mystery.item)).toBe('OTHER');
    expect(kindOf(entry('Sin tipo').item)).toBe('OTHER');
    expect(kindOf(entry('Vida', { kind: 'LIFE' }).item)).toBe('OTHER');
    expect(FILTER_KINDS).not.toContain('LIFE');
  });

  it('always lists the three types the Mercado sells as items, and "Otros" for new ones', () => {
    expect(ALWAYS_LISTED_KINDS).toEqual(['SHIELD', 'BOOST_XP', 'BOOST_COINS', 'OTHER']);
  });

  it('offers the scope that crosses challenge types first, then the ones tied to one type', () => {
    expect(FILTER_SCOPES).toEqual(['ALL', 'PRACTICAL_ONLY', 'THEORETICAL_ONLY']);
  });

  it('keeps everything while no filter is on', () => {
    expect(hasInventoryFilters(NO_INVENTORY_FILTERS)).toBe(false);
    expect(names(filterInventory(all, NO_INVENTORY_FILTERS))).toEqual(names(all));
  });

  it('searches by name ignoring case and spaces', () => {
    const filters = { ...NO_INVENTORY_FILTERS, query: '  esCUDO ' };

    expect(hasInventoryFilters(filters)).toBe(true);
    expect(names(filterInventory(all, filters))).toEqual(['Escudo']);
  });

  it('keeps the items of any of the picked scopes and types', () => {
    const scopes = { ...NO_INVENTORY_FILTERS, scopes: ['ALL', 'THEORETICAL_ONLY'] };
    const kinds = { ...NO_INVENTORY_FILTERS, kinds: ['SHIELD', 'OTHER'] };

    expect(names(filterInventory(all, scopes))).toEqual(['Racha', 'Boost de XP', 'Misterio']);
    expect(names(filterInventory(all, kinds))).toEqual(['Escudo', 'Misterio']);
  });

  it('combines the search, the scopes and the types', () => {
    const filters = {
      query: 'e',
      scopes: ['PRACTICAL_ONLY', 'ALL'],
      kinds: ['SHIELD', 'BOOST_XP', 'STREAK_FREEZE'],
    };

    expect(names(filterInventory(all, filters))).toEqual(['Escudo', 'Boost de XP']);
  });

  it('lists the orders as name, fewest uses left, most units and challenge type', () => {
    expect(INVENTORY_SORTS).toEqual(['name', 'usesLeft', 'units', 'scope']);
  });

  it('orders by name, by the fewest uses left or by free units', () => {
    expect(names(sortInventory(all, 'name'))).toEqual([
      'Boost de XP',
      'Escudo',
      'Misterio',
      'Racha',
    ]);
    expect(names(sortInventory(all, 'usesLeft'))).toEqual([
      'Boost de XP',
      'Misterio',
      'Racha',
      'Escudo',
    ]);
    expect(names(sortInventory(all, 'units'))).toEqual([
      'Escudo',
      'Boost de XP',
      'Misterio',
      'Racha',
    ]);
    expect(names(all)).toEqual(['Escudo', 'Racha', 'Boost de XP', 'Misterio']);
  });

  describe('facet counts', () => {
    const theoryShield = entry('Escudo teórico', { kind: 'SHIELD', scope: 'THEORETICAL_ONLY' }, 4);
    const items = [...all, theoryShield];

    it('counts items, not their units', () => {
      const kinds = facetCounts(items, NO_INVENTORY_FILTERS, 'kinds');

      expect(kinds.get('SHIELD')).toBe(2);
      expect(kinds.get('BOOST_XP')).toBe(1);
      expect(kinds.get('OTHER')).toBe(1);
      expect(facetCounts(items, NO_INVENTORY_FILTERS, 'scopes').get('ALL')).toBe(2);
    });

    it('applies the other group: with Prácticos picked, Escudos counts only practical shields', () => {
      const filters = { ...NO_INVENTORY_FILTERS, scopes: ['PRACTICAL_ONLY'] };
      const kinds = facetCounts(items, filters, 'kinds');

      expect(kinds.get('SHIELD')).toBe(1);
      expect(kinds.has('BOOST_XP')).toBe(false);
    });

    it('ignores the other options of its own group, so a picked scope does not hide the rest', () => {
      const filters = { ...NO_INVENTORY_FILTERS, scopes: ['PRACTICAL_ONLY'] };
      const scopes = facetCounts(items, filters, 'scopes');

      expect(scopes.get('PRACTICAL_ONLY')).toBe(1);
      expect(scopes.get('THEORETICAL_ONLY')).toBe(2);
      expect(scopes.get('ALL')).toBe(2);
    });

    it('follows the search', () => {
      const filters = { ...NO_INVENTORY_FILTERS, query: 'escudo' };

      expect([...facetCounts(items, filters, 'kinds')]).toEqual([['SHIELD', 2]]);
      expect([...facetCounts(items, filters, 'scopes')]).toEqual([
        ['PRACTICAL_ONLY', 1],
        ['THEORETICAL_ONLY', 1],
      ]);
    });
  });
});
