import type { AccountingItem, ItemScope } from './accounting.models';
import {
  BAG_ROWS,
  backpackItems,
  buildLayout,
  canEquipIn,
  firstFreeSlot,
  fitsBackpack,
  freeSlotFrom,
  isEquippable,
  isOverflowing,
  layoutIds,
  layoutSelection,
  placeUnit,
  removeUnit,
  rowsOf,
  selectionWithRows,
  slotOf,
  unitIds,
  type BagRow,
  type ItemFit,
} from './equip-layout';

/** An item whose units are equipped in `rows`, in order; a unit without a row is not equipped. */
const item = (
  id: string,
  scope: ItemScope,
  instanceIds: string[],
  rows: readonly (BagRow | null)[] = [],
): AccountingItem => {
  const instanceRows: Record<string, BagRow> = {};
  instanceIds.forEach((unit, index) => {
    const row = rows[index];
    if (row) instanceRows[unit] = row;
  });
  return {
    id,
    name: id,
    art: { kind: 'chest', tier: 1 },
    scope,
    quantity: instanceIds.length,
    instanceIds,
    instanceRows,
  };
};

const fit = (scope: ItemScope, usableInExams = true): ItemFit =>
  usableInExams ? { scope } : { scope, usableInExams: false };

const rowsFor = (count: number, row: BagRow): BagRow[] => Array.from({ length: count }, () => row);
const times = (value: ItemFit, count: number): ItemFit[] =>
  Array.from({ length: count }, () => value);

describe('equip layout', () => {
  it('has three rows: Prácticos, Teóricos and Todos los desafíos', () => {
    expect(BAG_ROWS).toEqual(['PRACTICAL', 'THEORETICAL', 'ALL_CHALLENGES']);
  });

  it('finds the next free slot of a row from a chosen one, wrapping to its start', () => {
    const layout = buildLayout([
      item('p', 'PRACTICAL_ONLY', ['p1', 'p2'], rowsFor(2, 'PRACTICAL')),
    ]);
    const full = buildLayout([
      item('p', 'PRACTICAL_ONLY', ['p1', 'p2', 'p3'], rowsFor(3, 'PRACTICAL')),
    ]);

    expect(freeSlotFrom(layout, { row: 'PRACTICAL', index: 0 })).toEqual({
      row: 'PRACTICAL',
      index: 2,
    });
    expect(freeSlotFrom(layout, { row: 'THEORETICAL', index: 1 })).toEqual({
      row: 'THEORETICAL',
      index: 1,
    });
    expect(freeSlotFrom(full, { row: 'PRACTICAL', index: 1 })).toBe(null);
  });

  describe('rows of each scope (Accounting EquipmentRow.admits)', () => {
    const admitted: [ItemScope, BagRow[]][] = [
      ['ALL', ['ALL_CHALLENGES', 'PRACTICAL', 'THEORETICAL']],
      ['PRACTICAL_ONLY', ['PRACTICAL']],
      ['THEORETICAL_ONLY', ['THEORETICAL']],
    ];

    for (const [scope, rows] of admitted) {
      it(`a ${scope} item goes in ${rows.join(', ')}`, () => {
        expect(rowsOf(fit(scope))).toEqual(rows);
        expect(isEquippable(fit(scope))).toBe(true);
      });
    }

    it('does not let whether an item goes into exams change its rows', () => {
      expect(rowsOf(fit('ALL', false))).toEqual(rowsOf(fit('ALL')));
      expect(rowsOf(fit('PRACTICAL_ONLY', false))).toEqual(['PRACTICAL']);
    });

    it('takes only general items in Todos los desafíos', () => {
      expect(canEquipIn(fit('PRACTICAL_ONLY'), 'ALL_CHALLENGES')).toBe(false);
      expect(canEquipIn(fit('THEORETICAL_ONLY'), 'ALL_CHALLENGES')).toBe(false);
      expect(canEquipIn(fit('ALL'), 'ALL_CHALLENGES')).toBe(true);
    });

    it('gives no row to a scope it does not know, such as the old NO_EXAMS', () => {
      expect(isEquippable(fit('NO_EXAMS' as ItemScope))).toBe(false);
    });
  });

  describe('fitsBackpack', () => {
    it('takes nine units at most, three per row', () => {
      expect(fitsBackpack([])).toBe(true);
      expect(fitsBackpack(times(fit('ALL'), 9))).toBe(true);
      expect(fitsBackpack(times(fit('ALL'), 10))).toBe(false);
    });

    it('refuses a fourth unit with a single row', () => {
      expect(fitsBackpack(times(fit('PRACTICAL_ONLY'), 3))).toBe(true);
      expect(fitsBackpack(times(fit('PRACTICAL_ONLY'), 4))).toBe(false);
    });

    it('moves general units out of the way of the scoped ones', () => {
      const general = times(fit('ALL'), 6);

      expect(fitsBackpack([...general, ...times(fit('PRACTICAL_ONLY'), 3)])).toBe(true);
      expect(fitsBackpack([...general, ...times(fit('PRACTICAL_ONLY'), 4)])).toBe(false);
    });

    it('fits nowhere a unit whose scope has no row', () => {
      expect(fitsBackpack([fit('NO_EXAMS' as ItemScope)])).toBe(false);
    });
  });

  describe('buildLayout', () => {
    it('keeps a unit in use in its slot and sends it back in the selection', () => {
      const layout = buildLayout(
        backpackItems({
          equippedItems: [item('g', 'ALL', ['g1'], ['PRACTICAL'])],
          reservedItems: [item('r', 'ALL', ['r1'], ['PRACTICAL'])],
        }),
      );

      expect(layout.PRACTICAL).toEqual(['g1', 'r1', null]);
      expect(layoutSelection(layout)).toEqual([
        { itemInstanceId: 'g1', row: 'PRACTICAL' },
        { itemInstanceId: 'r1', row: 'PRACTICAL' },
      ]);
    });

    it('keeps every unit in the slot it had when a challenge starts or ends', () => {
      const before = buildLayout([
        item('p', 'PRACTICAL_ONLY', ['a', 'b', 'c'], rowsFor(3, 'PRACTICAL')),
      ]);

      // "b" goes into a challenge: Accounting now lists it apart, after the equipped ones.
      const during = buildLayout(
        backpackItems({
          equippedItems: [item('p', 'PRACTICAL_ONLY', ['a', 'c'], rowsFor(2, 'PRACTICAL'))],
          reservedItems: [item('p', 'PRACTICAL_ONLY', ['b'], ['PRACTICAL'])],
        }),
        before,
      );
      const after = buildLayout(
        [item('p', 'PRACTICAL_ONLY', ['a', 'c', 'b'], rowsFor(3, 'PRACTICAL'))],
        during,
      );

      expect(during.PRACTICAL).toEqual(['a', 'b', 'c']);
      expect(after.PRACTICAL).toEqual(['a', 'b', 'c']);
    });

    it('never pushes an equipped unit out for one in use: the extra one goes past the last slot', () => {
      const before = buildLayout([
        item('p', 'PRACTICAL_ONLY', ['a', 'b', 'c'], rowsFor(3, 'PRACTICAL')),
      ]);
      const layout = buildLayout(
        backpackItems({
          equippedItems: [item('p', 'PRACTICAL_ONLY', ['a', 'b', 'c'], rowsFor(3, 'PRACTICAL'))],
          reservedItems: [item('d', 'PRACTICAL_ONLY', ['d1'], ['PRACTICAL'])],
        }),
        before,
      );

      expect(layout.PRACTICAL).toEqual(['a', 'b', 'c', 'd1']);
      expect(isOverflowing(layout)).toBe(true);
    });

    it('says when a row holds more units than its slots, and keeps them all', () => {
      const ids = ['a', 'b', 'c', 'd'];
      const layout = buildLayout([item('p', 'PRACTICAL_ONLY', ids, rowsFor(4, 'PRACTICAL'))]);

      expect(isOverflowing(layout)).toBe(true);
      expect(layoutIds(layout)).toEqual(ids);
      expect(isOverflowing(buildLayout([]))).toBe(false);
    });

    it('puts every equipped unit in the row Accounting keeps for it', () => {
      const general = item('g', 'ALL', ['g1', 'g2'], ['THEORETICAL', 'ALL_CHALLENGES']);
      const practical = item('p', 'PRACTICAL_ONLY', ['p1'], ['PRACTICAL']);
      const layout = buildLayout([general, practical]);

      expect(layout).toEqual({
        PRACTICAL: ['p1', null, null],
        THEORETICAL: ['g1', null, null],
        ALL_CHALLENGES: ['g2', null, null],
      });
      expect(layoutSelection(layout)).toEqual([
        { itemInstanceId: 'p1', row: 'PRACTICAL' },
        { itemInstanceId: 'g1', row: 'THEORETICAL' },
        { itemInstanceId: 'g2', row: 'ALL_CHALLENGES' },
      ]);
      expect(layoutIds(layout)).toEqual(['p1', 'g1', 'g2']);
    });

    it('does not place a unit Accounting reports in a row the screen does not know', () => {
      const layout = buildLayout([item('n', 'ALL', ['n1'], ['EXERCISES_ONLY' as BagRow])]);

      expect(layoutIds(layout)).toEqual([]);
    });

    it('does not place a unit that came without a row', () => {
      const layout = buildLayout([item('g', 'ALL', ['g1', 'g2'], ['PRACTICAL', null])]);

      expect(layoutIds(layout)).toEqual(['g1']);
      expect(slotOf(layout, 'g2')).toBe(null);
    });

    it('keeps units beyond the slots of their row after the last one instead of hiding them', () => {
      const layout = buildLayout([
        item('p', 'PRACTICAL_ONLY', ['a', 'b', 'c', 'd'], rowsFor(4, 'PRACTICAL')),
      ]);

      expect(layout.PRACTICAL).toEqual(['a', 'b', 'c', 'd']);
    });
  });

  it('places a unit only in a free slot of a row it fits', () => {
    const layout = buildLayout([item('p', 'PRACTICAL_ONLY', ['p1'], ['PRACTICAL'])]);

    expect(placeUnit(layout, 't1', fit('THEORETICAL_ONLY'), { row: 'PRACTICAL', index: 1 })).toBe(
      null,
    );
    expect(placeUnit(layout, 'g1', fit('ALL'), { row: 'PRACTICAL', index: 0 })).toBe(null);
    expect(
      placeUnit(layout, 'p2', fit('PRACTICAL_ONLY'), { row: 'ALL_CHALLENGES', index: 0 }),
    ).toBe(null);
    expect(placeUnit(layout, 'g1', fit('ALL'), { row: 'PRACTICAL', index: 1 })?.PRACTICAL).toEqual([
      'p1',
      'g1',
      null,
    ]);
  });

  it('moves a unit that was already in another slot, and sends its new row', () => {
    const layout = buildLayout([item('g', 'ALL', ['g1'], ['PRACTICAL'])]);
    const moved = placeUnit(layout, 'g1', fit('ALL'), { row: 'ALL_CHALLENGES', index: 2 })!;

    expect(slotOf(moved, 'g1')).toEqual({ row: 'ALL_CHALLENGES', index: 2 });
    expect(moved.PRACTICAL).toEqual([null, null, null]);
    expect(layoutSelection(moved)).toEqual([{ itemInstanceId: 'g1', row: 'ALL_CHALLENGES' }]);
  });

  it('frees the slot of a removed unit', () => {
    const layout = removeUnit(
      buildLayout([item('p', 'PRACTICAL_ONLY', ['p1', 'p2'], rowsFor(2, 'PRACTICAL'))]),
      'p1',
    );

    expect(layout.PRACTICAL).toEqual([null, 'p2', null]);
    expect(firstFreeSlot(layout, fit('PRACTICAL_ONLY'))).toEqual({ row: 'PRACTICAL', index: 0 });
  });

  it('looks for a free slot of a general item in Todos los desafíos first', () => {
    const allFull = buildLayout([item('a', 'ALL', ['a', 'b', 'c'], rowsFor(3, 'ALL_CHALLENGES'))]);

    expect(firstFreeSlot(buildLayout([]), fit('ALL'))).toEqual({
      row: 'ALL_CHALLENGES',
      index: 0,
    });
    expect(firstFreeSlot(allFull, fit('ALL'))).toEqual({ row: 'PRACTICAL', index: 0 });
  });

  it('keeps a general item in Todos los desafíos with a preferred row, where it serves both (issue #2436)', () => {
    expect(firstFreeSlot(buildLayout([]), fit('ALL'), 'THEORETICAL')).toEqual({
      row: 'ALL_CHALLENGES',
      index: 0,
    });
  });

  it('puts a general item in the preferred row before Prácticos when Todos los desafíos is full (issue #2436)', () => {
    const allFull = buildLayout([item('a', 'ALL', ['a', 'b', 'c'], rowsFor(3, 'ALL_CHALLENGES'))]);

    expect(firstFreeSlot(allFull, fit('ALL'))).toEqual({ row: 'PRACTICAL', index: 0 });
    expect(firstFreeSlot(allFull, fit('ALL'), 'THEORETICAL')).toEqual({
      row: 'THEORETICAL',
      index: 0,
    });
  });

  it('keeps an item out of a preferred row it does not admit, and goes on when the rows that serve it are full', () => {
    const servingFull = buildLayout([
      item('a', 'ALL', ['a', 'b', 'c'], rowsFor(3, 'ALL_CHALLENGES')),
      item('t', 'THEORETICAL_ONLY', ['d', 'e', 'f'], rowsFor(3, 'THEORETICAL')),
    ]);

    expect(firstFreeSlot(buildLayout([]), fit('PRACTICAL_ONLY'), 'THEORETICAL')).toEqual({
      row: 'PRACTICAL',
      index: 0,
    });
    expect(firstFreeSlot(servingFull, fit('ALL'), 'THEORETICAL')).toEqual({
      row: 'PRACTICAL',
      index: 0,
    });
  });

  it('leaves out a unit whose row the screen does not know instead of breaking', () => {
    const odd = item('a', 'ALL', ['a1', 'a2'], ['PRACTICAL']);
    const withUnknown = {
      ...odd,
      instanceRows: { ...odd.instanceRows, a2: 'ACCESSORY' as BagRow },
    };

    expect(layoutIds(buildLayout([withUnknown]))).toEqual(['a1']);
  });

  describe('selectionWithRows', () => {
    it('keeps the row a unit already has and puts a new general one in Todos los desafíos', () => {
      expect(
        selectionWithRows([
          { instanceId: 'g1', scope: 'ALL', row: 'THEORETICAL' },
          { instanceId: 'g2', scope: 'ALL' },
        ]),
      ).toEqual([
        { itemInstanceId: 'g1', row: 'THEORETICAL' },
        { itemInstanceId: 'g2', row: 'ALL_CHALLENGES' },
      ]);
    });

    it('never moves a unit that keeps its row, even beyond the slots, so taking out always goes through', () => {
      const four = ['a', 'b', 'c', 'd'].map(instanceId => ({
        instanceId,
        scope: 'PRACTICAL_ONLY' as const,
        row: 'PRACTICAL' as const,
      }));

      expect(selectionWithRows(four)?.map(unit => unit.row)).toEqual(rowsFor(4, 'PRACTICAL'));
    });

    it('moves a unit whose row no longer admits it', () => {
      expect(
        selectionWithRows([{ instanceId: 'p1', scope: 'PRACTICAL_ONLY', row: 'ALL_CHALLENGES' }]),
      ).toEqual([{ itemInstanceId: 'p1', row: 'PRACTICAL' }]);
    });

    it('places scoped units before general ones, so whatever fitsBackpack accepts also gets rows', () => {
      const units = [
        ...['g1', 'g2', 'g3', 'g4'].map(instanceId => ({ instanceId, scope: 'ALL' as const })),
        ...['p1', 'p2', 'p3'].map(instanceId => ({
          instanceId,
          scope: 'PRACTICAL_ONLY' as const,
        })),
      ];

      expect(fitsBackpack(units)).toBe(true);
      expect(selectionWithRows(units)?.map(unit => unit.row)).toEqual([
        'ALL_CHALLENGES',
        'ALL_CHALLENGES',
        'ALL_CHALLENGES',
        'THEORETICAL',
        'PRACTICAL',
        'PRACTICAL',
        'PRACTICAL',
      ]);
    });

    it('answers null when the units do not fit the backpack', () => {
      const units = Array.from({ length: 10 }, (_, i) => ({
        instanceId: `g${i}`,
        scope: 'ALL' as const,
      }));

      expect(selectionWithRows(units)).toBe(null);
    });
  });

  it('makes up stable unit ids for items without instance ids', () => {
    expect(unitIds({ ...item('x', 'ALL', []), instanceIds: undefined, quantity: 2 })).toEqual([
      'x#0',
      'x#1',
    ]);
  });
});
