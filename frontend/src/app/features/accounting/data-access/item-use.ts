import { goesIntoExams } from './accounting.models';
import type { AccountingItem, ItemScope } from './accounting.models';
import { SLOTS_PER_ROW, canEquipIn, isBagRow, layoutSelection } from './equip-layout';
import type { BagLayout, BagRow } from './equip-layout';

/** A challenge as the reservation tells them apart: what it is about and whether it is an exam. */
interface ChallengeContext {
  content: 'PRACTICAL' | 'THEORETICAL';
  exam: boolean;
}

/** Every kind of challenge a student can open. */
const CONTEXTS: readonly ChallengeContext[] = [
  { content: 'PRACTICAL', exam: false },
  { content: 'PRACTICAL', exam: true },
  { content: 'THEORETICAL', exam: false },
  { content: 'THEORETICAL', exam: true },
];

/** An equipped unit with what the reservation reads of it. */
interface EquippedUnit {
  id: string;
  effect: string;
  /** Row the unit sits in: it decides which challenges take it. */
  row: BagRow;
  /** Whether the unit also goes into exams (`usable_in_exams`). */
  usableInExams: boolean;
  /** Purchase time in ms; `Infinity` when this screen was not told it. */
  bought: number;
  /**
   * Uses left. Accounting reads them as an `int`, so there they are never missing; one this screen
   * was not told sorts as 0, ahead of a unit with uses on the same date.
   */
  usesLeft: number;
}

/**
 * Whether a unit in `row` takes part in a challenge, as Accounting `ChallengeItemSelector` decides
 * with the rows proposed in tpi-accounting#470: Prácticos and Teóricos enter the challenges of
 * their kind, and Todos los desafíos both kinds. An exam takes a unit only when it goes into exams
 * (the "E" of its icon), whatever row it is in.
 */
function appliesTo(
  { row, usableInExams }: Pick<EquippedUnit, 'row' | 'usableInExams'>,
  { content, exam }: ChallengeContext,
): boolean {
  if (exam && !usableInExams) return false;
  switch (row) {
    case 'PRACTICAL':
      return content === 'PRACTICAL';
    case 'THEORETICAL':
      return content === 'THEORETICAL';
    case 'ALL_CHALLENGES':
      return true;
    default:
      // The row comes from the wire: one this screen does not know takes part in nothing.
      return false;
  }
}

/** What the selection order reads of a unit. */
type SelectionKey = Pick<EquippedUnit, 'id' | 'bought' | 'usesLeft'>;

/**
 * The order a challenge picks equipped units in: bought first, then fewer uses left, then id
 * (Accounting `ChallengeItemSelector.SELECTION_ORDER`). Accounting compares ids as UUIDs; two units
 * bought in the same millisecond with the same uses left are the only case this may read apart.
 */
function pickedFirst(a: SelectionKey, b: SelectionKey): number {
  return a.bought - b.bought || a.usesLeft - b.usesLeft || a.id.localeCompare(b.id);
}

/** An owned instance as `GET /me/items` reports it, with what the reservation reads of it. */
export interface OwnedUnit {
  itemInstanceId: string;
  status: string;
  itemEffect?: string | null;
  /** Row of the backpack the unit is equipped in (`equipped_row`); null when it is not. */
  equippedRow?: BagRow | null;
  /** Challenges the item is meant for (`applicable_challenge_scope`): the rows it can go in. */
  applicableChallengeScope?: string | null;
  /** Whether the unit also goes into exams (`usable_in_exams`); missing means it does. */
  usableInExams?: boolean;
  createdDatetime?: string;
  remainingUses?: number;
}

/**
 * The item rules of a challenge that the front can know before entering it. With the Motor's
 * item policy (`GET .../item-policy`) they are the exact rules the reservation applies; without
 * it, only whether the challenge takes items (its intro) and the effects its node allows.
 */
export interface ChallengeItemRules {
  /** False when the challenge takes no items; null or absent when unknown. */
  itemsAllowed?: boolean | null;
  /** Effects allowed; absent means no restriction, an empty list means none. */
  allowedEffects?: readonly string[] | null;
  /** Most effects the challenge takes, as Accounting's cap counts them; absent means no limit. */
  maxItems?: number | null;
}

/** The Motor reads these names as the same effect (`AllowedItemEffect.canonicalAlias`). */
const CANONICAL_EFFECT: Readonly<Record<string, string>> = {
  ABSORB_FAILURE: 'SHIELD',
  SHIELD: 'SHIELD',
  XP_MULTIPLIER: 'BOOST_XP',
  BOOST_XP: 'BOOST_XP',
  COIN_MULTIPLIER: 'BOOST_COINS',
  BOOST_COINS: 'BOOST_COINS',
};

const canonicalEffect = (effect: string): string =>
  CANONICAL_EFFECT[effect.trim()] ?? effect.trim();

/**
 * Whether the rules let a unit with this effect into the challenge, as Accounting's
 * `ItemSelectionFilter.allowsEffect` decides: with a list of effects, a unit without an effect
 * does not go in either.
 */
export function challengeAllowsEffect(
  rules: ChallengeItemRules,
  effect: string | null | undefined,
): boolean {
  if (rules.itemsAllowed === false) return false;
  const allowed = rules.allowedEffects;
  if (allowed == null) return true;
  if (!effect) return false;
  const wanted = canonicalEffect(effect);
  return allowed.some(candidate => canonicalEffect(candidate) === wanted);
}

/** Equipped units whose backpack row applies to the challenge. */
function equippedFor<T extends OwnedUnit>(
  units: readonly T[],
  content: ChallengeContext['content'],
  exam: boolean,
): T[] {
  return units.filter(
    unit =>
      unit.status === 'EQUIPPED' &&
      isBagRow(unit.equippedRow) &&
      appliesTo({ row: unit.equippedRow, usableInExams: goesIntoExams(unit) }, { content, exam }),
  );
}

/** What the selection order reads of an owned unit. */
function selectionKey(unit: OwnedUnit): SelectionKey {
  const parsed = Date.parse(unit.createdDatetime ?? '');
  return {
    id: unit.itemInstanceId,
    bought: Number.isNaN(parsed) ? Number.POSITIVE_INFINITY : parsed,
    usesLeft: unit.remainingUses ?? 0,
  };
}

/**
 * Units in the order a challenge picks them, one per effect: the first of each effect that is
 * not in `taken` (units with no effect are all kept).
 */
function onePerEffect<T extends OwnedUnit>(
  units: readonly T[],
  taken: Set<string> = new Set<string>(),
): T[] {
  // The same order the backpack uses to tell the spare units apart (pickedFirst).
  return units
    .map(unit => ({ unit, order: selectionKey(unit) }))
    .sort((a, b) => pickedFirst(a.order, b.order))
    .map(({ unit }) => unit)
    .filter(unit => {
      if (!unit.itemEffect) return true;
      // By the exact code, as Accounting's ChallengeItemSelector does (`seenEffects`).
      if (taken.has(unit.itemEffect)) return false;
      taken.add(unit.itemEffect);
      return true;
    });
}

/** A cap Accounting applies (`filter.maxItems() != null`); a negative one is treated as none. */
function hasCap(rules: ChallengeItemRules): boolean {
  return typeof rules.maxItems === 'number' && rules.maxItems >= 0;
}

/**
 * What a challenge does with the student's equipped units, read once: the ones it would reserve,
 * the ones its rules leave out and the ones it leaves out only by the row they sit in.
 */
export interface ItemSelection<T extends OwnedUnit> {
  /**
   * Units the challenge would reserve, as Accounting `ChallengeItemSelector` picks them: the
   * ones whose backpack row applies and whose effect the rules allow, oldest first, one per
   * effect (units with no effect are all taken), then the cap.
   */
  items: T[];
  /**
   * Units that would go in by their backpack row but that the rules leave out: the challenge takes
   * no items, does not allow their effect, or its cap leaves no room for them. They stay
   * equipped and are not spent.
   */
  blocked: T[];
  /**
   * Units the challenge leaves out only because of the row they sit in, and that would go in once
   * moved to the row it uses (a general item equipped in Prácticos, before a theoretical
   * challenge; issue #2436). See `movableIn` for when moving a unit would not help.
   */
  otherRow: T[];
}

/**
 * The selection a challenge makes of the student's equipped units when the student enters it.
 * @param units every instance of the student in the course
 * @param content what the challenge is about, which names the row it uses
 * @param exam whether the attempt is an exam; unknown here, so by default it is not
 * @param rules what the front knows of the challenge's item rules
 */
export function itemSelection<T extends OwnedUnit>(
  units: readonly T[],
  content: ChallengeContext['content'],
  exam = false,
  rules: ChallengeItemRules = {},
): ItemSelection<T> {
  const byRow = equippedFor(units, content, exam);
  const allowed = byRow.filter(unit => challengeAllowsEffect(rules, unit.itemEffect));
  const picked = onePerEffect(allowed);
  const cap = hasCap(rules) ? (rules.maxItems ?? 0) : picked.length;
  return {
    items: picked.slice(0, cap),
    blocked: [
      ...byRow.filter(unit => !challengeAllowsEffect(rules, unit.itemEffect)),
      ...picked.slice(cap),
    ],
    otherRow: movableIn(units, content, exam, rules, picked),
  };
}

/**
 * Equipped units that would go into the challenge once moved to the row it uses. A unit is left
 * out when moving it would not get it in: its item has no other row (or a scope this screen does
 * not know), the challenge does not take its effect or already takes that effect from its own
 * row, or there is no room for it: no free slot left in that row, or a cap already full. Two
 * units of one effect count once, as the selection takes one per effect.
 * @param picked the units the selection keeps before the cap, in its order
 */
function movableIn<T extends OwnedUnit>(
  units: readonly T[],
  content: ChallengeContext['content'],
  exam: boolean,
  rules: ChallengeItemRules,
  picked: readonly T[],
): T[] {
  // The backpack draws only the EQUIPPED units, so they are the ones that fill a row's slots.
  const usedSlots = units.filter(
    unit => unit.status === 'EQUIPPED' && unit.equippedRow === content,
  ).length;
  const capRoom = hasCap(rules) ? (rules.maxItems ?? 0) - picked.length : Number.POSITIVE_INFINITY;
  const room = Math.min(SLOTS_PER_ROW - usedSlots, capRoom);
  if (room <= 0) return [];
  const candidates = units.filter(unit => {
    // A unit with no scope is a general one, as Accounting `EquipmentRow.admits` reads it.
    const fit = {
      scope: (unit.applicableChallengeScope ?? 'ALL') as ItemScope,
      usableInExams: goesIntoExams(unit),
    };
    return (
      unit.status === 'EQUIPPED' &&
      isBagRow(unit.equippedRow) &&
      !appliesTo({ row: unit.equippedRow, usableInExams: fit.usableInExams }, { content, exam }) &&
      // An exam never takes a unit that stays out of exams, whatever row it moves to.
      (!exam || fit.usableInExams) &&
      canEquipIn(fit, content) &&
      challengeAllowsEffect(rules, unit.itemEffect)
    );
  });
  const taken = new Set(picked.flatMap(unit => (unit.itemEffect ? [unit.itemEffect] : [])));
  return onePerEffect(candidates, taken).slice(0, room);
}

function boughtAt(item: AccountingItem, id: string): number {
  const time = Date.parse(item.instanceCreated?.[id] ?? '');
  return Number.isNaN(time) ? Number.POSITIVE_INFINITY : time;
}

/**
 * Units of the backpack that no challenge would use: a challenge reserves one unit of each effect,
 * the one it picks first, so another unit of the same effect waits as a spare in every challenge
 * where both units' rows apply (one effect for all the rows that enter a challenge). A unit counts
 * as spare only when it waits in all of them; units with no effect never compete, so they are never
 * spare. When a unit of an effect has no purchase date here, which of them goes first is unknown,
 * so none of them is spare.
 * @param layout the backpack as the student arranged it, saved or not
 * @param itemOf the item of each unit
 * @returns the ids of the spare units
 */
export function spareUnits(
  layout: BagLayout,
  itemOf: ReadonlyMap<string, AccountingItem>,
): ReadonlySet<string> {
  const units: EquippedUnit[] = [];
  for (const { itemInstanceId: id, row } of layoutSelection(layout)) {
    const item = itemOf.get(id);
    if (!item?.effect) continue;
    units.push({
      id,
      effect: item.effect,
      row,
      usableInExams: goesIntoExams(item),
      bought: boughtAt(item, id),
      usesLeft: item.remainingUses ?? 0,
    });
  }
  const used = new Set<string>();
  for (const context of CONTEXTS) {
    const competing = units.filter(u => appliesTo(u, context));
    const undated = new Set(competing.filter(u => u.bought === Infinity).map(u => u.effect));
    const taken = new Set<string>();
    for (const unit of competing.sort(pickedFirst)) {
      if (undated.has(unit.effect)) {
        used.add(unit.id);
        continue;
      }
      if (taken.has(unit.effect)) continue;
      taken.add(unit.effect);
      used.add(unit.id);
    }
  }
  return new Set(units.filter(unit => !used.has(unit.id)).map(unit => unit.id));
}
