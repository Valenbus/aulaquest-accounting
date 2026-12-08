import { countUnits, filterByName, groupByScope } from './accounting-stock';
import { AccountingItem } from './accounting.models';

describe('accounting stock', () => {
  const shield: AccountingItem = {
    id: 'shield',
    scope: 'ALL',
    name: 'Escudo',
    art: { kind: 'shield', tier: 2 },
    quantity: 2,
  };
  const book: AccountingItem = {
    id: 'book',
    scope: 'THEORETICAL_ONLY',
    name: 'Libro',
    art: { kind: 'chest', tier: 1 },
    quantity: 1,
  };
  const mystery: AccountingItem = {
    id: 'mystery',
    scope: 'PRACTICAL_ONLY',
    name: 'Misterio',
    art: { kind: 'chest', tier: 1 },
    quantity: 1,
  };

  it('counts every unit of a list', () => {
    expect(countUnits([shield, book])).toBe(3);
    expect(countUnits([])).toBe(0);
  });

  it('groups by scope in display order, leaving out empty scopes', () => {
    const groups = groupByScope([mystery, book, shield]);

    expect(groups.map(g => [g.section.scope, g.items.map(i => i.id)])).toEqual([
      ['ALL', ['shield']],
      ['PRACTICAL_ONLY', ['mystery']],
      ['THEORETICAL_ONLY', ['book']],
    ]);
  });

  it('filters by name ignoring case and spaces', () => {
    expect(filterByName([shield, book], '  esc ').map(i => i.id)).toEqual(['shield']);
    expect(filterByName([shield, book], '').map(i => i.id)).toEqual(['shield', 'book']);
  });
});
