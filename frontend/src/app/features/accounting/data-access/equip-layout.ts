import {
  BACKEND_EQUIPMENT_ROWS,
  type BackendEquipSelectionItem,
  type BackendEquipmentRow,
} from './accounting-http/backend-accounting.dto';
import type { AccountingItem, CourseAccounting, ItemScope } from './accounting.models';

/**
 * Rows of the backpack, as Accounting names them (`EquipmentRow`). The row a unit is equipped in
 * decides which challenges use it, so Accounting keeps it: this screen only draws it and sends it
 * back. In display order: Prácticos, Teóricos and Todos los desafíos. Whether a unit also enters
 * exams is not a row: it is the item's own `usableInExams`, marked with an "E" on its icon.
 */
export type BagRow = BackendEquipmentRow;

export const BAG_ROWS: readonly BagRow[] = BACKEND_EQUIPMENT_ROWS;

/**
 * What the backpack reads of an item to place it. Only the scope picks the rows; `usableInExams`
 * travels with it so a dragged unit keeps everything the screen shows of it.
 */
export interface ItemFit {
  scope: ItemScope;
  /** `false` keeps the item out of exams; missing means it goes in. */
  usableInExams?: boolean;
  /** What the item does (ABSORB_FAILURE, BOOST_XP, ...). */
  effect?: string;
}

/** Scopes this screen knows; a scope from the wire outside them has no row. */
const KNOWN_SCOPES: ReadonlySet<string> = new Set<ItemScope>([
  'ALL',
  'PRACTICAL_ONLY',
  'THEORETICAL_ONLY',
]);

/**
 * Whether a row takes an item, the same rule as Accounting `EquipmentRow.admits`: Prácticos and
 * Teóricos take the items of their kind of challenge and the general ones; Todos los desafíos
 * takes only the general ones, which it uses in practical and theoretical challenges alike.
 */
const ADMITS: Readonly<Record<BagRow, (fit: ItemFit) => boolean>> = {
  PRACTICAL: fit => fit.scope === 'ALL' || fit.scope === 'PRACTICAL_ONLY',
  THEORETICAL: fit => fit.scope === 'ALL' || fit.scope === 'THEORETICAL_ONLY',
  ALL_CHALLENGES: fit => fit.scope === 'ALL',
};

/**
 * Order a free slot is looked for when the student does not pick the row: Todos los desafíos
 * first, since a general item there enters every challenge; then the rows of one kind.
 */
const PLACEMENT_ORDER: readonly BagRow[] = ['ALL_CHALLENGES', 'PRACTICAL', 'THEORETICAL'];

/**
 * Effects of the items a student can equip, as Mercado sends them in `item_effect`
 * (`ItemConfirmedPayloadDto.effectCodeFor`; lives are credited, not equipped). No service a
 * student can call lists them, so this is the one place to add a new effect.
 */
export const EQUIPPABLE_EFFECTS = ['ABSORB_FAILURE', 'BOOST_XP', 'BOOST_COINS'] as const;

/**
 * Slots of each row, one unit of an item per slot: one per effect, since a challenge reserves at
 * most one equipped item of each effect (Accounting `ChallengeItemSelector`). The help of the
 * suitcase reads it too, so a new effect grows both.
 */
export const SLOTS_PER_ROW = EQUIPPABLE_EFFECTS.length;

/** Instance id in each slot of each row; `null` is a free slot. */
export type BagLayout = Readonly<Record<BagRow, readonly (string | null)[]>>;

/** A slot of the backpack. */
export interface BagSlot {
  row: BagRow;
  index: number;
}

/**
 * Instance ids of the units grouped into an item. Items built without them (test data) get
 * stable made-up ids so each unit still has its own slot.
 */
export function unitIds(item: AccountingItem): string[] {
  return item.instanceIds?.length
    ? [...item.instanceIds]
    : Array.from({ length: item.quantity }, (_, i) => `${item.id}#${i}`);
}

/** Rows an item can go in, in the order a free slot is looked for. */
export function rowsOf(fit: ItemFit): readonly BagRow[] {
  // The scope comes from the wire: one this screen does not know yet has no row.
  if (!KNOWN_SCOPES.has(fit.scope)) return [];
  return PLACEMENT_ORDER.filter(row => ADMITS[row](fit));
}

/** True when `value` names a row of the backpack, as a row read from an address may not. */
export function isBagRow(value: string | null | undefined): value is BagRow {
  return BAG_ROWS.some(row => row === value);
}

/** True when an item can go in `row`. */
export function canEquipIn(fit: ItemFit, row: BagRow): boolean {
  return KNOWN_SCOPES.has(fit.scope) && (ADMITS[row]?.(fit) ?? false);
}

/** True when an item has some row of the backpack. */
export function isEquippable(fit: ItemFit): boolean {
  return rowsOf(fit).length > 0;
}

/**
 * True when these units fit the backpack at once: each row holds `SLOTS_PER_ROW` units and each
 * unit goes in one of its rows. A unit with no row fits nowhere. It only asks whether some
 * arrangement exists (a matching of units to slots): where the student put each unit does not
 * matter.
 */
export function fitsBackpack(units: readonly ItemFit[]): boolean {
  const rows = units.map(rowsOf);
  if (rows.some(candidates => candidates.length === 0)) return false;
  if (units.length > BAG_ROWS.length * SLOTS_PER_ROW) return false;
  // Units in each row so far; a unit takes a row with room or moves another one out of its way.
  const holders = new Map<BagRow, number[]>(BAG_ROWS.map(row => [row, []]));
  const place = (unit: number, seen: Set<BagRow>): boolean => {
    for (const row of rows[unit]) {
      if (seen.has(row)) continue;
      seen.add(row);
      const inRow = holders.get(row)!;
      if (inRow.length < SLOTS_PER_ROW) {
        inRow.push(unit);
        return true;
      }
      for (let i = 0; i < inRow.length; i++) {
        const other = inRow[i];
        inRow[i] = unit;
        if (place(other, seen)) return true;
        inRow[i] = other;
      }
    }
    return false;
  };
  return rows.every((_, unit) => place(unit, new Set()));
}

function emptyLayout(): Record<BagRow, (string | null)[]> {
  return Object.fromEntries(
    BAG_ROWS.map(row => [row, Array<string | null>(SLOTS_PER_ROW).fill(null)]),
  ) as Record<BagRow, (string | null)[]>;
}

function copy(layout: BagLayout): Record<BagRow, (string | null)[]> {
  return Object.fromEntries(BAG_ROWS.map(row => [row, [...layout[row]]])) as Record<
    BagRow,
    (string | null)[]
  >;
}

/**
 * Backpack drawn from the row Accounting keeps for each unit (`equipped_row`). A unit
 * that came without a row is not placed: Accounting no longer knows where it goes, so the backpack
 * does not guess. Units beyond the slots of their row (equipped from elsewhere) are added after the
 * last slot, so nothing equipped is hidden.
 *
 * Accounting keeps the row of a unit, not its slot. With `previous`, the backpack drawn before, a
 * unit still in the same row keeps its slot, so a challenge that starts or ends never moves the
 * others; the rest take the free slots left.
 */
export function buildLayout(placed: readonly AccountingItem[], previous?: BagLayout): BagLayout {
  const layout = emptyLayout();
  const pending: { id: string; row: BagRow }[] = [];
  for (const item of placed) {
    for (const id of unitIds(item)) {
      const row = item.instanceRows?.[id];
      // A row the screen does not know (it also arrives in the answer of the save) has no slots.
      if (!row || !BAG_ROWS.includes(row)) continue;
      const before = previous?.[row].indexOf(id) ?? -1;
      if (before >= 0 && before < SLOTS_PER_ROW && layout[row][before] === null) {
        layout[row][before] = id;
      } else {
        pending.push({ id, row });
      }
    }
  }
  for (const { id, row } of pending) {
    const free = layout[row].indexOf(null);
    if (free >= 0) {
      layout[row][free] = id;
    } else {
      layout[row].push(id);
    }
  }
  return layout;
}

/**
 * Items that take a slot of the backpack: the equipped ones and the ones in use in a challenge,
 * which keep their slot and go back to it. The equipped come first, so without an earlier backpack
 * a unit in use never pushes an equipped one out of its slot.
 */
export function backpackItems(
  course: Pick<CourseAccounting, 'equippedItems' | 'reservedItems'>,
): AccountingItem[] {
  return [...course.equippedItems, ...course.reservedItems];
}

/** True when a row holds more units than its slots, because they were equipped from elsewhere. */
export function isOverflowing(layout: BagLayout): boolean {
  return BAG_ROWS.some(row => layout[row].length > SLOTS_PER_ROW);
}

/** Every instance placed in the backpack, in row order. */
export function layoutIds(layout: BagLayout): string[] {
  return BAG_ROWS.flatMap(row => layout[row].filter((id): id is string => id !== null));
}

/**
 * The selection Accounting has to keep: every placed instance with its row, also those in use in
 * a challenge, which it leaves as they are. It is the complete selection, so an instance left out
 * is unequipped.
 */
export function layoutSelection(layout: BagLayout): BackendEquipSelectionItem[] {
  return BAG_ROWS.flatMap(row =>
    layout[row]
      .filter((id): id is string => id !== null)
      .map(itemInstanceId => ({ itemInstanceId, row })),
  );
}

/** Slot that holds an instance, if any. */
export function slotOf(layout: BagLayout, instanceId: string): BagSlot | null {
  for (const row of BAG_ROWS) {
    const index = layout[row].indexOf(instanceId);
    if (index >= 0) return { row, index };
  }
  return null;
}

/**
 * First free slot an item fits in, in the order of its rows; `null` when there is none.
 * @param preferred the row of the challenge the student came from (issue #2436): the rows that
 *   serve that challenge, Todos los desafíos and that row, are looked in before the others, so a
 *   general item does not land in Prácticos before a theoretical challenge. A general item still
 *   goes to Todos los desafíos first, where it also enters every other challenge.
 */
export function firstFreeSlot(
  layout: BagLayout,
  fit: ItemFit,
  preferred: BagRow | null = null,
): BagSlot | null {
  const rows = rowsOf(fit);
  const serves = (row: BagRow): boolean => row === preferred || row === 'ALL_CHALLENGES';
  const ordered = preferred ? [...rows.filter(serves), ...rows.filter(row => !serves(row))] : rows;
  for (const row of ordered) {
    const index = layout[row].indexOf(null);
    if (index >= 0) return { row, index };
  }
  return null;
}

/**
 * Free slot of the row of `slot`, starting at it and going on to the right, then from the start
 * of the row; `null` when the row is full. Lets a chosen slot keep taking items one after another.
 */
export function freeSlotFrom(layout: BagLayout, slot: BagSlot): BagSlot | null {
  const cells = layout[slot.row];
  for (let step = 0; step < cells.length; step++) {
    const index = (slot.index + step) % cells.length;
    if (cells[index] === null) return { row: slot.row, index };
  }
  return null;
}

/**
 * Puts an instance in a slot. It must fit the row and the slot must be free (or hold the same
 * instance); an instance already in another slot moves. Returns `null` when it cannot go there.
 */
export function placeUnit(
  layout: BagLayout,
  instanceId: string,
  fit: ItemFit,
  slot: BagSlot,
): BagLayout | null {
  const current = layout[slot.row][slot.index];
  if (!canEquipIn(fit, slot.row) || current === undefined) return null;
  if (current !== null && current !== instanceId) return null;
  const next = copy(removeUnit(layout, instanceId));
  next[slot.row][slot.index] = instanceId;
  return next;
}

/** Frees the slot of an instance; a slot beyond the row size disappears with it. */
export function removeUnit(layout: BagLayout, instanceId: string): BagLayout {
  const next = copy(layout);
  for (const row of BAG_ROWS) {
    const index = next[row].indexOf(instanceId);
    if (index < 0) continue;
    if (index < SLOTS_PER_ROW) {
      next[row][index] = null;
    } else {
      next[row].splice(index, 1);
    }
  }
  return next;
}

/** One unit of a selection built without rows, with the row it already has, if any. */
export interface UnitToPlace extends ItemFit {
  instanceId: string;
  /** Row Accounting already keeps for the unit; it stays there while the row admits it. */
  row?: BagRow | null;
}

/**
 * Rows for a selection made on a screen that does not show rows (the Roadmap inventory). A unit
 * that already has a row that admits it keeps it, even beyond the slots of that row: the save
 * must not move what the student did not touch, and taking units out must always go through. A
 * unit without one (added here) takes the first free slot of its rows (`rowsOf`), after the units
 * that keep theirs. Units with fewer rows are placed first, so a unit that fits anywhere does not
 * take the last slot a narrower one needs. Returns `null` when some unit without a row finds no
 * free slot.
 */
export function selectionWithRows(
  units: readonly UnitToPlace[],
): BackendEquipSelectionItem[] | null {
  const layout = emptyLayout();
  const kept: BackendEquipSelectionItem[] = [];
  const pending: UnitToPlace[] = [];
  for (const unit of units) {
    if (unit.row && canEquipIn(unit, unit.row)) {
      const free = layout[unit.row].indexOf(null);
      if (free >= 0) {
        layout[unit.row][free] = unit.instanceId;
      } else {
        layout[unit.row].push(unit.instanceId);
      }
      kept.push({ itemInstanceId: unit.instanceId, row: unit.row });
    } else {
      pending.push(unit);
    }
  }
  const rowOf = new Map<string, BagRow>();
  // A stable sort keeps the order of the units with the same number of rows.
  const narrowFirst = [...pending].sort((a, b) => rowsOf(a).length - rowsOf(b).length);
  for (const unit of narrowFirst) {
    const slot = firstFreeSlot(layout, unit);
    if (!slot) return null;
    layout[slot.row][slot.index] = unit.instanceId;
    rowOf.set(unit.instanceId, slot.row);
  }
  const placed = pending.map(unit => ({
    itemInstanceId: unit.instanceId,
    // Every pending unit got a slot above, or the function already answered null.
    row: rowOf.get(unit.instanceId)!,
  }));
  return [...kept, ...placed];
}
