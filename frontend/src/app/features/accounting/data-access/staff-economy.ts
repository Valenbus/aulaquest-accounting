import type { Tone } from '@2026-p4-fe/ui';

import {
  GRADE_CORRECTION_TYPES,
  type BackendCoinsMovement,
  type BackendItemMovement,
  type BackendLivesMovement,
} from './accounting-http/backend-accounting.dto';
import {
  CASINO_SESSION_KEY,
  COIN_KIND_KEYS,
  LIFE_KIND_KEYS,
  UNKNOWN_KIND_KEYS,
  localDay,
  normalize,
} from './accounting-movements';
import { itemArt, type ItemArt } from './item-art';
import {
  ITEM_MOVEMENT_MEANINGS,
  UNKNOWN_ITEM_MOVEMENT_KEY,
  type ItemLedgerUnit,
} from './item-ledger';
import {
  joinTransactions,
  mergeParts,
  orderOrigin,
  partRank,
  phaseOf,
  transactionRef,
  type OrderOrigin,
} from './movement-transactions';
import { MANUAL_GRANT_TYPES, manualGrantNote, withoutIds } from './without-ids';

export { withoutIds };

/** One row of `GET /accounting/courses/{courseId}/economy/movements`. */
export interface BackendStaffMovement {
  resource: 'COINS' | 'LIVES' | 'ITEMS';
  studentId: string;
  coins: BackendCoinsMovement | null;
  lives: BackendLivesMovement | null;
  item: BackendItemMovement | null;
  /** Role of who asked for a reversal or made a manual adjustment; null on every other movement. */
  requestedByRole: string | null;
  /** Person (UUID) who made a manual adjustment. Never shown: the screen names them. */
  requestedBy?: string | null;
  /**
   * Transaction of the movement within its student, as Accounting names it: `order:<order>`,
   * `attempt:<attempt>`, `fix:<attempt>:<revision>` or `undo:<order, attempt or grant>`. Null on
   * one that joins nothing (a manual adjustment, the initial lives, the chest of the map). Absent
   * (undefined) from a deploy without tpi-accounting#481: see `rowRef`.
   */
  transactionRef?: string | null;
}

/** `GET /accounting/courses/{courseId}/economy/summary`. An average is null without accounts. */
export interface StaffEconomySummary {
  coins: {
    inCirculation: number;
    earned: number;
    spent: number;
    reserved: number;
    averagePerStudent: number | null;
  };
  lives: {
    lostTotal: number;
    averagePerStudent: number | null;
    studentsWithoutLives: number;
  };
  /** State of today, whatever the period. Missing until the backend of the handoff is deployed. */
  items?: {
    available: number;
    equipped: number;
    reserved: number;
    consumed: number;
    revoked: number;
  };
}

/** One confirmed Mercado sale, with the fields this screen reads. */
export interface BackendSale {
  orderRef?: string | null;
  /** A chest is paid as a direct purchase: only Mercado tells them apart. */
  orderKind?: 'DIRECT' | 'CHEST' | null;
  itemName?: string | null;
  units: number;
}

/** The chest orders among the sales, by reference in lower case. */
export function chestOrdersOf(sales: ReadonlyMap<string, BackendSale>): Set<string> {
  return new Set([...sales].flatMap(([ref, sale]) => (sale.orderKind === 'CHEST' ? [ref] : [])));
}

/** A person of the roster: the `userId` is what Accounting and Motor call `studentId`. */
export interface StaffStudent {
  userId: string;
  /** Null when it has nothing to show: the screen says "Alumno". */
  name: string | null;
  studentNumber: string | null;
}

/** Query params one option of the "Tipo" filter sends. */
export interface MovementFilterParams {
  resource?: readonly string[];
  movement_type?: readonly string[];
}

/**
 * Query params of each option of the "Tipo" filter. The movements are read by transaction
 * (`group=transaction`), and a transaction comes whole when any of its parts matches: a filter of
 * one kind of order brings what the order gave, and the one of items the debits that bought them.
 */
export const MOVEMENT_FILTERS = {
  all: {},
  coins: { resource: ['COINS'] },
  purchase: { movement_type: ['DIRECT_PURCHASE_DEBIT'] },
  challenge: {
    movement_type: [
      'CHALLENGE_CREDIT',
      // An attempt whose whole amount is bonus has no `CHALLENGE_CREDIT` to match.
      'CHALLENGE_BONUS_CREDIT',
      'CHALLENGE_ADJUSTMENT_CREDIT',
      'CHALLENGE_ADJUSTMENT_DEBIT',
      // The items the challenge spent, or gave back when its grade changed.
      'RESOLVED',
      'RECTIFICATION_SPENT',
      'RECTIFICATION_RESTORED',
    ],
  },
  auction: { movement_type: ['AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT'] },
  goal: { movement_type: ['COLLECTIVE_PURCHASE_DEBIT', 'COLLECTIVE_FORFEIT_DEBIT'] },
  // A store chest is paid as a direct purchase; the prize of the chest minigame of the map, alone.
  chest: {
    movement_type: ['DIRECT_PURCHASE_DEBIT', 'CHEST_COIN_PRIZE_CREDIT', 'CHEST_REWARD_CREDIT'],
  },
  lives: { resource: ['LIVES'] },
  items: {
    movement_type: [
      'ACQUIRED',
      'REVOKED',
      'RESOLVED',
      'CHARGE_RESTORED',
      'RECTIFICATION_SPENT',
      'RECTIFICATION_RESTORED',
    ],
  },
  reversal: { movement_type: ['COINS_REVERSAL', 'LIFE_REVERSAL'] },
  // Coins a professor of the cohort or an admin credited or debited by hand.
  manual: { movement_type: ['MANUAL_GRANT_CREDIT', 'MANUAL_GRANT_DEBIT'] },
} as const satisfies Record<string, Readonly<Record<string, readonly string[]>>>;

/** The origin a filter of orders keeps: the others it asked for only to tell them apart. */
const FILTER_ORIGINS: Readonly<Partial<Record<MovementFilter, OrderOrigin>>> = {
  purchase: 'purchase',
  auction: 'auction',
  goal: 'goal',
  chest: 'chest',
};

/** Origin of a transaction of Mercado: the store, an auction, a goal or a chest. */
export function staffOrigin(
  movement: StaffMovement,
  chestOrders: ReadonlySet<string>,
): OrderOrigin | undefined {
  return orderOrigin(
    movement.transactionRef,
    staffMovementParts(movement).map(part => part.movementType),
    chestOrders,
  );
}

/** Chip of a transaction: a chest is paid as a purchase, and its chip says chest. */
export function chipOf(movement: StaffMovement, chestOrders: ReadonlySet<string>): MovementChip {
  return staffOrigin(movement, chestOrders) === 'chest' ? CHIPS.chest : movement.chip;
}

/** A transaction as a filter shows it: `amounts` are the parts its amount column shows. */
export interface FilteredMovement {
  movement: StaffMovement;
  amounts: readonly StaffMovement[];
}

/**
 * The transactions a filter shows. A filter of orders keeps those of its origin; the one of items
 * keeps those that moved an item. Every filter shows each transaction whole, the item and the
 * coins it cost, so a row never hides part of what moved.
 */
export function applyFilter(
  transactions: readonly StaffMovement[],
  filter: MovementFilter,
  chestOrders: ReadonlySet<string>,
): FilteredMovement[] {
  const origin = FILTER_ORIGINS[filter];
  return transactions.flatMap(movement => {
    const parts = staffMovementParts(movement);
    if (filter === 'items') {
      return parts.some(part => part.resource === 'items') ? [{ movement, amounts: parts }] : [];
    }
    const mapChest = filter === 'chest' && movement.movementType === 'CHEST_REWARD_CREDIT';
    if (origin && !mapChest && staffOrigin(movement, chestOrders) !== origin) return [];
    return [{ movement, amounts: parts }];
  });
}

/** An option of the "Tipo" filter; labels are `accounting.staffEconomy.filter.*`. */
export type MovementFilter = keyof typeof MOVEMENT_FILTERS;

export const MOVEMENT_FILTER_NAMES = Object.keys(MOVEMENT_FILTERS) as MovementFilter[];

/** Chip of a movement: its label under `accounting.staffEconomy.chip.*` and its kit tone. */
export interface MovementChip {
  label: string;
  tone: Tone;
}

const CHIPS = {
  challenge: { label: 'challenge', tone: 'success' },
  adjustment: { label: 'adjustment', tone: 'gold' },
  purchase: { label: 'purchase', tone: 'primary' },
  auction: { label: 'auction', tone: 'secondary' },
  goal: { label: 'goal', tone: 'gold' },
  chest: { label: 'chest', tone: 'gold' },
  reversal: { label: 'reversal', tone: 'neutral' },
  life: { label: 'life', tone: 'danger' },
  item: { label: 'item', tone: 'secondary' },
  coins: { label: 'coins', tone: 'gold' },
  manual: { label: 'manual', tone: 'primary' },
  // Legacy: casino feature removed; historical movements only.
  casino: { label: 'casino', tone: 'secondary' },
} as const satisfies Record<string, MovementChip>;

const COIN_CHIPS: Readonly<Record<string, MovementChip>> = {
  CHALLENGE_CREDIT: CHIPS.challenge,
  CHALLENGE_BONUS_CREDIT: CHIPS.challenge,
  CHALLENGE_ADJUSTMENT_CREDIT: CHIPS.adjustment,
  CHALLENGE_ADJUSTMENT_DEBIT: CHIPS.adjustment,
  DIRECT_PURCHASE_DEBIT: CHIPS.purchase,
  AUCTION_WIN_DEBIT: CHIPS.auction,
  AUCTION_LOSING_BID_DEBIT: CHIPS.auction,
  COLLECTIVE_PURCHASE_DEBIT: CHIPS.goal,
  COLLECTIVE_FORFEIT_DEBIT: CHIPS.goal,
  CHEST_REWARD_CREDIT: CHIPS.chest,
  CHEST_COIN_PRIZE_CREDIT: CHIPS.chest,
  COINS_REVERSAL: CHIPS.reversal,
  MANUAL_GRANT_CREDIT: CHIPS.manual,
  MANUAL_GRANT_DEBIT: CHIPS.manual,
  CASINO_BUY_IN_DEBIT: CHIPS.casino,
  CASINO_PAYOUT_CREDIT: CHIPS.casino,
};

/**
 * Legacy: casino feature removed; historical movements only.
 * A game room session joined into one row (its buy-in and its payout share the order): named as
 * the session, since the row shows both the coins that went in and the ones that came back.
 */
function withCasinoSessionTitle(movement: StaffMovement): StaffMovement {
  const types = new Set(staffMovementParts(movement).map(part => part.movementType));
  return types.has('CASINO_BUY_IN_DEBIT') && types.has('CASINO_PAYOUT_CREDIT')
    ? { ...movement, titleKey: CASINO_SESSION_KEY }
    : movement;
}

/** Movements of a challenge: their `sourceReferenceId` can be a Motor attempt. */
const CHALLENGE_TYPES: ReadonlySet<string> = new Set([
  'CHALLENGE_CREDIT',
  'CHALLENGE_BONUS_CREDIT',
  'COINS_REVERSAL',
  'CHALLENGE_DEDUCT',
  'CHALLENGE_RECOVERY_CREDIT',
  'LIFE_REVERSAL',
  ...GRADE_CORRECTION_TYPES,
]);

/** The result a challenge movement states by its own type. */
const OUTCOMES: Readonly<Record<string, 'approved' | 'disapproved'>> = {
  CHALLENGE_CREDIT: 'approved',
  // Only an approved attempt credits coins, so its bonus too.
  CHALLENGE_BONUS_CREDIT: 'approved',
  CHALLENGE_RECOVERY_CREDIT: 'approved',
  CHALLENGE_DEDUCT: 'disapproved',
};

const REVERSALS: ReadonlySet<string> = new Set(['COINS_REVERSAL', 'LIFE_REVERSAL']);

const lookup = <T>(table: Readonly<Record<string, T>>, key: string): T | undefined =>
  Object.hasOwn(table, key) ? table[key] : undefined;

/** A movement ready for the view. No id of it is ever shown; `id` only tells the rows apart. */
export interface StaffMovement {
  id: string;
  resource: 'coins' | 'lives' | 'items';
  studentId: string;
  movementType: string;
  chip: MovementChip;
  /** i18n key of the title; an item title takes `{{ item }}`. */
  titleKey: string;
  itemName: string | null;
  /** Signed change, of coins, lives or item units and charges; null for an unknown item type. */
  amount: number | null;
  /** Sprite of the item and what its amount counts, in an item movement. */
  item: { art: ItemArt; unit: ItemLedgerUnit } | null;
  /** Coins or lives after the movement; null in an item movement. */
  after: number | null;
  occurredAt: Date;
  /** Motor attempt that caused it, to name the challenge. */
  attemptId: string | null;
  /** Mercado order of a direct purchase, to name the item. */
  orderRef: string | null;
  outcome: 'approved' | 'disapproved' | null;
  /** Charges left and total, in an item movement. */
  charges: { left: number; max: number } | null;
  /** Row id of the reversal that undid this one, if any. */
  reversedBy: string | null;
  /** Row id of the movement this reversal undoes, if any. */
  reverts: string | null;
  /**
   * Free text of a reversal, or the concept of a manual adjustment. Only those two: elsewhere
   * `description` carries internal ids.
   */
  reason: string | null;
  requestedByRole: string | null;
  /** Person who made a manual adjustment, to name them; null on every other movement. */
  requestedBy: string | null;
  /**
   * Transaction the movement belongs to, in any ledger (see `transactionRef`): the Mercado order
   * of a purchase, the Motor attempt of a challenge, its rectification or its reversal. It joins
   * them into one row; never shown.
   */
  transactionRef?: string | null;
  /** Movements of other ledgers written by the same transaction: the item a purchase gave. */
  legs?: readonly StaffMovement[];
}

/** The movement and the ones its transaction wrote in other ledgers, in that order. */
export function staffMovementParts(movement: StaffMovement): readonly StaffMovement[] {
  return movement.legs?.length ? [movement, ...movement.legs] : [movement];
}

/**
 * Coins balance right after a transaction, for the "Saldo" column. Looks at every part of the
 * transaction (a purchase is the coins debit plus the item it gave) and takes the coins one.
 * Null when no part is a coins movement (an item or lives movement alone).
 */
export function coinsBalanceAfter(movement: StaffMovement): number | null {
  return staffMovementParts(movement).find(part => part.resource === 'coins')?.after ?? null;
}

/** Which movement heads a transaction (see `partRank`), the same rule the student's list uses. */
export const staffPartRank = (movement: StaffMovement): number =>
  partRank(movement.resource, movement.movementType);

/**
 * One row per transaction: a Mercado purchase is the coins debit and the item (or life) it
 * credited; a challenge its coins, its life and the charges it spent; a reversal all it undid.
 * Several units of one item add up into one leg. A transaction is its student and the
 * `transaction_ref` of Accounting, which names each rectification by its revision; one worked out
 * by the front (see `rowRef`) has none, and time tells its rectifications apart, as before. A
 * movement without a reference stays a row of its own.
 */
export function joinStaffTransactions(movements: readonly StaffMovement[]): StaffMovement[] {
  return joinTransactions(movements, {
    // The student goes after the reference, so a rectification still reads as `fix:...`.
    ref: movement =>
      movement.transactionRef ? `${movement.transactionRef}@${movement.studentId}` : null,
    rank: staffPartRank,
    time: movement => movement.occurredAt.getTime(),
  }).map(({ head, legs }) => {
    if (!legs.length) return head;
    // A reversal of a challenge writes one coins entry per credit it undoes: they read as one.
    const [first, ...rest] = joinStaffLegs([head, ...legs]);
    return withCasinoSessionTitle(rest.length ? { ...first, legs: rest } : first);
  });
}

/** Sum of two amounts, or null when one is of a type the front does not know. */
const addAmounts = (a: number | null, b: number | null): number | null =>
  a === null || b === null ? null : a + b;

/** Units of the same item, or the same resource, as one leg with their amounts added. */
function joinStaffLegs(legs: readonly StaffMovement[]): StaffMovement[] {
  return mergeParts(
    legs,
    (a, b) =>
      a.resource === b.resource &&
      a.movementType === b.movementType &&
      a.itemName === b.itemName &&
      a.item?.art.kind === b.item?.art.kind,
    (a, b) => {
      const sum = addAmounts(a.amount, b.amount);
      return sum === null ? null : { ...a, amount: sum };
    },
  );
}

/**
 * Transaction of a row as Accounting names it, in lower case. A deploy without
 * tpi-accounting#481 sends no `transaction_ref` at all (not even null): the front then works it
 * out from the type and the reference, as it did before, so a purchase still reads as one row.
 * Without the revision, two rectifications of one attempt read as one.
 */
function rowRef(row: BackendStaffMovement, derived: () => string | null): string | null {
  return row.transactionRef === undefined ? derived() : (row.transactionRef?.toLowerCase() ?? null);
}

/** A row without its movement entry: the backend broke its own contract, so it is dropped. */
export function toStaffMovements(rows: readonly BackendStaffMovement[]): StaffMovement[] {
  return rows.flatMap(row => {
    if (row.resource === 'ITEMS' && row.item) return [fromItem(row, row.item)];
    if (row.resource === 'COINS' && row.coins) return [fromCoins(row, row.coins)];
    if (row.resource === 'LIVES' && row.lives) return [fromLives(row, row.lives)];
    return [];
  });
}

function ledgerFields(
  row: BackendStaffMovement,
  resource: 'coins' | 'lives',
  entry: BackendCoinsMovement | BackendLivesMovement,
): Omit<StaffMovement, 'chip' | 'titleKey' | 'amount' | 'after' | 'orderRef' | 'item'> {
  const reversal = REVERSALS.has(entry.movementType);
  const rowId = (id: string | null): string | null => (id ? `${resource}-${id}` : null);
  const manual = MANUAL_GRANT_TYPES.has(entry.movementType);
  const reason = reversal
    ? withoutIds(entry.description)
    : manualGrantNote(entry.movementType, entry.description);
  return {
    id: `${resource}-${entry.id}`,
    resource,
    studentId: row.studentId,
    movementType: entry.movementType,
    itemName: null,
    occurredAt: new Date(entry.createdDatetime),
    attemptId: CHALLENGE_TYPES.has(entry.movementType) ? entry.sourceReferenceId : null,
    outcome: lookup(OUTCOMES, entry.movementType) ?? null,
    charges: null,
    reversedBy: rowId(entry.reversedByEntryId),
    reverts: rowId(entry.reversionOfId),
    reason,
    requestedByRole: reversal || manual ? row.requestedByRole : null,
    requestedBy: manual ? (row.requestedBy ?? null) : null,
  };
}

function fromCoins(row: BackendStaffMovement, entry: BackendCoinsMovement): StaffMovement {
  return {
    ...ledgerFields(row, 'coins', entry),
    chip: lookup(COIN_CHIPS, entry.movementType) ?? CHIPS.coins,
    titleKey: lookup(COIN_KIND_KEYS, entry.movementType) ?? UNKNOWN_KIND_KEYS.coins,
    amount: entry.amount,
    after: entry.balanceAfter,
    item: null,
    orderRef: entry.movementType === 'DIRECT_PURCHASE_DEBIT' ? entry.sourceReferenceId : null,
    transactionRef: rowRef(row, () =>
      transactionRef(phaseOf(entry.movementType), entry.sourceReferenceId),
    ),
  };
}

function fromLives(row: BackendStaffMovement, entry: BackendLivesMovement): StaffMovement {
  let chip: MovementChip = CHIPS.life;
  if (GRADE_CORRECTION_TYPES.has(entry.movementType)) chip = CHIPS.adjustment;
  else if (REVERSALS.has(entry.movementType)) chip = CHIPS.reversal;
  return {
    ...ledgerFields(row, 'lives', entry),
    chip,
    titleKey: lookup(LIFE_KIND_KEYS, entry.movementType) ?? UNKNOWN_KIND_KEYS.lives,
    amount: entry.quantity,
    after: entry.livesAfter,
    item: null,
    orderRef: null,
    transactionRef: rowRef(row, () =>
      transactionRef(phaseOf(entry.movementType), entry.sourceReferenceId),
    ),
  };
}

const ITEM_TITLES: ReadonlySet<string> = new Set([
  'ACQUIRED',
  'RESOLVED',
  'CHARGE_RESTORED',
  'RECTIFICATION_SPENT',
  'RECTIFICATION_RESTORED',
  'REVOKED',
]);

function fromItem(row: BackendStaffMovement, entry: BackendItemMovement): StaffMovement {
  const meaning = lookup(ITEM_MOVEMENT_MEANINGS, entry.movementType);
  const itemName = withoutIds(entry.itemName);
  return {
    id: `items-${entry.id}`,
    resource: 'items',
    studentId: row.studentId,
    movementType: entry.movementType,
    chip: entry.movementType.startsWith('RECTIFICATION_') ? CHIPS.adjustment : CHIPS.item,
    // The title names the item, so one without a name to show takes the name of its kind.
    titleKey:
      itemName && ITEM_TITLES.has(entry.movementType)
        ? `accounting.staffEconomy.itemTitle.${entry.movementType}`
        : (meaning?.kindKey ?? UNKNOWN_ITEM_MOVEMENT_KEY),
    itemName,
    amount: meaning?.amount ?? null,
    item: { art: itemArt(entry.itemType, entry.maxCharges), unit: meaning?.unit ?? 'unit' },
    after: null,
    occurredAt: new Date(entry.createdDatetime),
    attemptId: entry.challengeId,
    orderRef: null,
    outcome: null,
    charges: { left: entry.remainingUsesAfter, max: entry.maxCharges },
    reversedBy: null,
    reverts: null,
    reason: null,
    requestedByRole: null,
    requestedBy: null,
    // A purchase and its revocation name the order; a charge, the attempt that moved it.
    transactionRef: rowRef(row, () =>
      transactionRef(
        phaseOf(entry.movementType),
        entry.movementType === 'ACQUIRED' || entry.movementType === 'REVOKED'
          ? entry.orderId
          : entry.challengeId,
      ),
    ),
  };
}

/**
 * The roster with the legajo of each account. Users holds the legajo of the account, the one the
 * student and the teacher panel know; Cursos only has the one of the enrollment, which most
 * enrollments lack, so it is the fallback while Users answers or when Users has none.
 */
export function withAccountLegajos(
  roster: readonly StaffStudent[],
  legajos: ReadonlyMap<string, string>,
): StaffStudent[] {
  if (!legajos.size) return [...roster];
  return roster.map(student => {
    const legajo = legajos.get(student.userId);
    return legajo ? { ...student, studentNumber: legajo } : student;
  });
}

/**
 * Most students one query asks for, in the movements and in the balances of a cohort. Both
 * endpoints take 100 (`CourseMovementsQuery.MAX_STUDENTS` and the size of a page of balances),
 * but each id travels as a repeated `student_id` in the URL, and the gateway keeps Netty's default
 * initial line of 4 KB: 100 ids take about 4,800 characters, 75 about 3,600, which leaves room
 * for the path and the other parameters.
 */
export const MAX_STUDENT_IDS = 75;

/**
 * Students whose name or legajo contains `term`, ignoring case and accents. A student without a
 * legajo is found by name only.
 */
export function matchingStudents(roster: readonly StaffStudent[], term: string): StaffStudent[] {
  const needle = normalize(term);
  return roster.filter(
    student =>
      normalize(student.name ?? '').includes(needle) ||
      normalize(student.studentNumber ?? '').includes(needle),
  );
}

/** Ids to ask for, up to what the endpoint takes. `undefined` for an empty term: no filter. */
export function matchingStudentIds(
  roster: readonly StaffStudent[],
  term: string,
): string[] | undefined {
  if (!normalize(term)) return undefined;
  return matchingStudents(roster, term)
    .slice(0, MAX_STUDENT_IDS)
    .map(student => student.userId);
}

/** The screen always reads in the time of Argentina, UTC-3 all year, whoever looks at it. */
export const ARGENTINA_TIME_ZONE = 'America/Argentina/Buenos_Aires';
const ARGENTINA_OFFSET = '-03:00';
const ARGENTINA_OFFSET_MS = 3 * 60 * 60 * 1000;

/** The instant moved so that its UTC fields read as the clock of Argentina. */
const onArgentinaClock = (instant: Date): Date => new Date(instant.getTime() - ARGENTINA_OFFSET_MS);

/** `yyyy-mm-dd` of a calendar date held in the UTC fields. */
const isoDay = (date: Date): string => date.toISOString().slice(0, 10);

/** `yyyy-mm-dd` of an instant in Argentina. */
export function argentinaDay(instant: Date): string {
  return isoDay(onArgentinaClock(instant));
}

/** Time window of the backend: `from` included, `to` excluded. An unset day leaves it open. */
export interface EconomyWindow {
  from?: string;
  to?: string;
}

/**
 * Window of two days of Argentina, both included, e.g. `2026-10-01T00:00:00-03:00`. `null` when
 * `from` is after `to`, which is never asked for. A day that is not complete yet reads as unset,
 * as a date input goes through partial years.
 */
export function economyWindow(fromDay: string, toDay: string): EconomyWindow | null {
  const start = localDay(fromDay);
  const end = localDay(toDay);
  if (start && end && start > end) return null;
  const midnight = (day: string): string => `${day}T00:00:00${ARGENTINA_OFFSET}`;
  const next = new Date(`${toDay}T00:00:00Z`);
  next.setUTCDate(next.getUTCDate() + 1);
  return {
    ...(start ? { from: midnight(fromDay) } : {}),
    ...(end ? { to: midnight(isoDay(next)) } : {}),
  };
}

/** Period presets of the filters panel. */
export const ECONOMY_PERIODS = [
  'today',
  'days7',
  'days30',
  'month',
  'week',
  'course',
  'custom',
] as const;
export type EconomyPeriod = (typeof ECONOMY_PERIODS)[number];

/** Days before today where each "last days" preset starts: today counts as one of them. */
const LAST_DAYS: Readonly<Partial<Record<EconomyPeriod, number>>> = {
  today: 0,
  days7: 6,
  days30: 29,
};

/**
 * The days a preset stands for, in Argentina, all ending today: today alone, the last 7 or 30
 * days with today included (so "last 7 days" on a Friday starts the Saturday before), from the
 * 1st of the month, from Monday, or the course (open).
 */
export function periodDays(
  period: Exclude<EconomyPeriod, 'custom'>,
  now: Date = new Date(),
): { from: string; to: string } {
  if (period === 'course') return { from: '', to: '' };
  const today = onArgentinaClock(now);
  const start = new Date(today);
  const back = LAST_DAYS[period];
  if (back !== undefined) start.setUTCDate(today.getUTCDate() - back);
  else if (period === 'month') start.setUTCDate(1);
  else start.setUTCDate(today.getUTCDate() - ((today.getUTCDay() + 6) % 7));
  return { from: isoDay(start), to: isoDay(today) };
}

/**
 * Which of Mercado's sales to read: days of the period (both optional and inclusive; without
 * them, since the store opened) and, for the panel of one student, that student.
 */
export interface SalesWindow {
  from?: string;
  to?: string;
  studentId?: string;
}

/** `YYYY-MM-DD` moved some days. */
function shiftDay(day: string, days: number): string {
  const date = new Date(`${day}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + days);
  return date.toISOString().slice(0, 10);
}

/**
 * The sales of a period of the list (its "from" and "to" days, either one empty), read once for
 * every page: what each purchase bought, and whether it was a chest. It widens a day each way:
 * the ledger and Mercado may disagree on the day of a purchase made near midnight, and the sale is
 * then found by its order, so a wider window cannot match the wrong one.
 */
export function periodSalesWindow(fromDay: string, toDay: string): SalesWindow {
  return {
    ...(fromDay ? { from: shiftDay(fromDay, -1) } : {}),
    ...(toDay ? { to: shiftDay(toDay, 1) } : {}),
  };
}
