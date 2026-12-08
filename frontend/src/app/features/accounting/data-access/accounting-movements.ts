import { dayKeyOf, offsetAt } from '../../../core/format';
import type { RegionalFormatService } from '../../../core/format';
import type {
  BackendCoinsMovement,
  BackendLivesMovement,
} from './accounting-http/backend-accounting.dto';
import type { ItemLedgerEntry } from './item-ledger';
import {
  MARKET_CHEST_XP_KIND,
  XP_BONUS_KIND,
  isBonusPart,
  isOrderRef,
  joinTransactions,
  mergeParts,
  orderOrigin,
  partRank,
  phaseOf,
  transactionRef,
  type OrderOrigin,
} from './movement-transactions';
import type { BackendXpMovement } from './roadmap-http/roadmap-xp-api.service';
import { foldText } from '../../../core/utils/fold-text';
import { manualGrantNote } from './without-ids';

/**
 * Resource a wallet movement affects. The XP is not Accounting's: Roadmap owns it and this
 * feature only reads it, so the student has one history instead of three.
 */
export type MovementResource = 'coins' | 'lives' | 'xp' | 'items';

/** Resource filter of the movements list; `all` shows every resource. */
export type MovementResourceFilter = 'all' | MovementResource;

/**
 * One row of the wallet movements list, normalized from either ledger. The `id` only tells the
 * rows apart for the view: it is never shown, and neither is the free text the backend sends.
 */
export interface WalletMovement {
  id: string;
  resource: MovementResource;
  /** Signed change: positive credits, negative debits; 0 for an item movement of unknown type. */
  amount: number;
  /**
   * What the movement was, from its kind: "Compra en la tienda", "Desafío resuelto". It already says
   * where the movement comes from, so the detail does not repeat it.
   */
  title: string;
  /** True for coins spent on an auction the student won. */
  auction: boolean;
  /** True when a later reversal entry undid this movement. */
  reversed: boolean;
  /**
   * Order reference the ledger keeps for a purchase or a won auction; null for every other
   * movement. The UUID Mercado sends as the `orderRef` of the order, so the detail
   * finds the item bought with it. Never shown.
   */
  orderId: string | null;
  /**
   * Transaction the movement belongs to, whatever its ledger (see `transactionRef`): the Mercado
   * order of a purchase, the Motor attempt of a challenge, its rectification or its reversal. It
   * joins them into one row (see {@link joinWalletTransactions}); null when it shares none.
   */
  transactionRef?: string | null;
  /**
   * Movements of other ledgers that the same transaction wrote, e.g. the item a purchase credited.
   * The row shows them beside its own amount; empty or missing when it moved one resource only.
   */
  legs?: readonly WalletMovement[];
  /** Ledger type, e.g. `DIRECT_PURCHASE_DEBIT`, or `XP`. Never shown. */
  kind?: string;
  /** Concept or text of a manual adjustment, written for the student; null otherwise. */
  note?: string | null;
  /** The item that moved; only in a movement of the `items` resource. */
  item?: ItemLedgerEntry;
  /**
   * Total coins balance right after this movement, reserved coins included; null for lives, XP
   * and items. It can differ from the available coins the wallet shows, and a reservation does not
   * move it: reservations are not ledger entries.
   */
  balanceAfter?: number | null;
  occurredAt: Date;
}

/** The movement and the movements its transaction wrote in other ledgers, in that order. */
export function movementParts(movement: WalletMovement): readonly WalletMovement[] {
  return movement.legs?.length ? [movement, ...movement.legs] : [movement];
}

/**
 * True when no part of the transaction moved anything, like a grade correction worth 0. An item
 * part never counts as unchanged: its 0 means a movement of unknown type, not "nothing moved".
 */
export function isUnchanged(movement: WalletMovement): boolean {
  return movementParts(movement).every(part => part.resource !== 'items' && part.amount === 0);
}

/**
 * Total coins balance after a transaction: the one of its last coins part, because a chest writes
 * its debit and then the coins it gave. On a tie the later part wins, as parts go in writing order.
 * Null when the transaction moved no coins.
 */
export function coinsBalanceOf(movement: WalletMovement): number | null {
  const last = movementParts(movement)
    .filter(part => part.resource === 'coins')
    .reduce<WalletMovement | null>(
      (latest, part) => (!latest || part.occurredAt >= latest.occurredAt ? part : latest),
      null,
    );
  return last?.balanceAfter ?? null;
}

/** Movements of one calendar day, newest first. */
export interface MovementDayGroup {
  key: string;
  label: string;
  movements: WalletMovement[];
}

/** Movements the wallet lists can show: every movement, or only the auctions won. */
export type MovementScope = 'all' | 'auctions';

/** True when `value` names a `MovementScope`. */
export function isMovementScope(value: string | null): value is MovementScope {
  return value === 'all' || value === 'auctions';
}

/** True when `value` is a `MovementResourceFilter`. */
export function isMovementResourceFilter(value: string | null): value is MovementResourceFilter {
  return (
    value === 'all' || value === 'coins' || value === 'lives' || value === 'xp' || value === 'items'
  );
}

/** Movements of a scope, in the order given. */
export function scopeMovements(
  movements: readonly WalletMovement[],
  scope: MovementScope,
): WalletMovement[] {
  return scope === 'auctions' ? movements.filter(movement => movement.auction) : [...movements];
}

/** Periods offered by the list, in months back from today. */
export const MOVEMENT_PERIODS = [
  { value: '1', labelKey: 'accounting.movements.periods.1', months: 1 },
  { value: '3', labelKey: 'accounting.movements.periods.3', months: 3 },
  { value: '12', labelKey: 'accounting.movements.periods.12', months: 12 },
] as const;

/** Period value of the "from/to" range the student picks day by day. */
export const CUSTOM_PERIOD = 'custom';

/** A period of `MOVEMENT_PERIODS`, counted in months back from today. */
export type FixedMovementPeriod = (typeof MOVEMENT_PERIODS)[number]['value'];

/** Period of the movements list: months back from today, or the custom from/to range. */
export type MovementPeriod = FixedMovementPeriod | typeof CUSTOM_PERIOD;

/** True when `value` is one of the periods the list offers. */
export function isMovementPeriod(value: string): value is MovementPeriod {
  return value === CUSTOM_PERIOD || MOVEMENT_PERIODS.some(period => period.value === value);
}

/** Months back of a fixed period. */
export function periodMonths(period: FixedMovementPeriod): number {
  // Every `FixedMovementPeriod` comes from `MOVEMENT_PERIODS`, so the lookup always finds it.
  return MOVEMENT_PERIODS.find(p => p.value === period)!.months;
}

/** Time window of a movements query, ISO-8601: `from` inclusive, `to` exclusive. */
export interface MovementWindow {
  from: string;
  to: string;
}

/**
 * Why a custom range cannot be asked for yet: a day is missing (or still being typed), "from" is
 * after "to", or "to" is after today.
 */
export type CustomRangeProblem = 'incomplete' | 'invalid' | 'future';

/**
 * Earliest year a custom range accepts. A date input goes through years like `0002` while the
 * year is typed; anything before this one is read as not picked yet instead of being asked for.
 */
const FIRST_YEAR = 2000;

/**
 * Window of a custom range of days (`yyyy-mm-dd`, as a date input gives them), cut in `timeZone`,
 * the platform zone (SYS-02). It is the zone `groupMovementsByDay` and the visible dates use, so a
 * movement the list shows on a day falls inside a range that includes that day, whatever the zone
 * of the browser is. Both days are included, so `to` is the start of the day after `toDay`,
 * matching the exclusive bound of the backend. `toDay` cannot be after today in that zone.
 */
export function customWindow(
  fromDay: string,
  toDay: string,
  timeZone: string,
  now: Date = new Date(),
): MovementWindow | CustomRangeProblem {
  if (!localDay(fromDay) || !localDay(toDay)) {
    return 'incomplete';
  }
  // Both are checked `yyyy-mm-dd` days with a four-digit year, so the text order is the date order.
  if (fromDay > toDay) {
    return 'invalid';
  }
  if (toDay > dayKeyOf(now, timeZone)) {
    return 'future';
  }
  return {
    from: startOfDayIn(civilDay(fromDay), timeZone).toISOString(),
    to: startOfDayIn(nextCivilDay(civilDay(toDay)), timeZone).toISOString(),
  };
}

const MINUTE_MS = 60_000;
const HOUR_MS = 60 * MINUTE_MS;

/** A calendar day; `month` goes from 1 to 12. */
interface CivilDay {
  year: number;
  month: number;
  day: number;
}

/** Parts of a `yyyy-mm-dd` day already checked by `localDay`. */
function civilDay(text: string): CivilDay {
  const [year, month, day] = text.split('-').map(Number);
  return { year, month, day };
}

/** The calendar day after `day`, by civil arithmetic: a 23 or 25 hour day cannot skip one. */
function nextCivilDay({ year, month, day }: CivilDay): CivilDay {
  const next = new Date(Date.UTC(year, month - 1, day + 1));
  return { year: next.getUTCFullYear(), month: next.getUTCMonth() + 1, day: next.getUTCDate() };
}

/** Minutes east of UTC of an offset like `-0300`, or undefined when there is none. */
function offsetMinutes(offset: string | undefined): number | undefined {
  const match = offset ? /^([+-])(\d{2})(\d{2})$/.exec(offset) : null;
  if (!match) {
    return undefined;
  }
  const minutes = Number(match[2]) * 60 + Number(match[3]);
  return match[1] === '-' ? -minutes : minutes;
}

/**
 * First instant of a calendar day in `timeZone`. The offset is read at noon and then again at the
 * resulting midnight, so a day that changes to or from daylight saving still starts at its own
 * midnight. A zone the browser does not know falls back to the browser one, as `dayKeyOf` does.
 */
function startOfDayIn({ year, month, day }: CivilDay, timeZone: string): Date {
  const utcMidnight = Date.UTC(year, month - 1, day);
  const offsetOf = (instant: number): number | undefined =>
    offsetMinutes(offsetAt(new Date(instant), timeZone));
  const noonOffset = offsetOf(utcMidnight + 12 * HOUR_MS);
  if (noonOffset === undefined) {
    return new Date(year, month - 1, day);
  }
  const midnightOffset = offsetOf(utcMidnight - noonOffset * MINUTE_MS) ?? noonOffset;
  return new Date(utcMidnight - midnightOffset * MINUTE_MS);
}

/**
 * Name of every entry Accounting writes when a professor rectifies a grade, in coins and lives.
 * The amount says which way it went; a lives correction can be 0 (capped, or no lives left) and
 * stays listed, because the ledger keeps it and the loss counts all the same.
 */
const GRADE_CORRECTION_KEY = 'accounting.movements.kinds.gradeCorrection';

/** {@link GRADE_CORRECTION_KEY} followed by the title of the challenge. */
const GRADE_CORRECTION_CHALLENGE_KEY = 'accounting.movements.withChallenge.gradeCorrection';

/**
 * i18n key of the name of each coins movement. Exhaustive over the known types, so a type added
 * to the DTO does not compile until it has a name.
 */
export const COIN_KIND_KEYS: Readonly<Record<BackendCoinsMovement['movementType'], string>> = {
  CHALLENGE_CREDIT: 'accounting.movements.kinds.coins.CHALLENGE_CREDIT',
  CHALLENGE_BONUS_CREDIT: 'accounting.movements.kinds.coins.CHALLENGE_BONUS_CREDIT',
  DIRECT_PURCHASE_DEBIT: 'accounting.movements.kinds.coins.DIRECT_PURCHASE_DEBIT',
  AUCTION_WIN_DEBIT: 'accounting.movements.kinds.coins.AUCTION_WIN_DEBIT',
  AUCTION_LOSING_BID_DEBIT: 'accounting.movements.kinds.coins.AUCTION_LOSING_BID_DEBIT',
  COLLECTIVE_PURCHASE_DEBIT: 'accounting.movements.kinds.coins.COLLECTIVE_PURCHASE_DEBIT',
  COLLECTIVE_FORFEIT_DEBIT: 'accounting.movements.kinds.coins.COLLECTIVE_FORFEIT_DEBIT',
  CHALLENGE_ADJUSTMENT_CREDIT: GRADE_CORRECTION_KEY,
  CHALLENGE_ADJUSTMENT_DEBIT: GRADE_CORRECTION_KEY,
  CHEST_REWARD_CREDIT: 'accounting.movements.kinds.coins.CHEST_REWARD_CREDIT',
  CHEST_COIN_PRIZE_CREDIT: 'accounting.movements.kinds.coins.CHEST_COIN_PRIZE_CREDIT',
  COINS_REVERSAL: 'accounting.movements.kinds.coins.COINS_REVERSAL',
  MANUAL_GRANT_CREDIT: 'accounting.movements.kinds.coins.MANUAL_GRANT_CREDIT',
  MANUAL_GRANT_DEBIT: 'accounting.movements.kinds.coins.MANUAL_GRANT_DEBIT',
  // Legacy: casino feature removed; historical movements only.
  CASINO_BUY_IN_DEBIT: 'accounting.movements.kinds.coins.CASINO_BUY_IN_DEBIT',
  CASINO_PAYOUT_CREDIT: 'accounting.movements.kinds.coins.CASINO_PAYOUT_CREDIT',
};

/** Legacy: casino feature removed; historical movements only. Name of a session row (buy-in + payout). */
export const CASINO_SESSION_KEY = 'accounting.movements.kinds.coins.CASINO_SESSION';

/** i18n key of the name of each lives movement; exhaustive like {@link COIN_KIND_KEYS}. */
export const LIFE_KIND_KEYS: Readonly<Record<BackendLivesMovement['movementType'], string>> = {
  INITIAL_CREDIT: 'accounting.movements.kinds.lives.INITIAL_CREDIT',
  CHALLENGE_DEDUCT: 'accounting.movements.kinds.lives.CHALLENGE_DEDUCT',
  CHALLENGE_RECOVERY_CREDIT: 'accounting.movements.kinds.lives.CHALLENGE_RECOVERY_CREDIT',
  LIFE_PURCHASE_CREDIT: 'accounting.movements.kinds.lives.LIFE_PURCHASE_CREDIT',
  CHALLENGE_LOSS_ADJUSTMENT_DEBIT: GRADE_CORRECTION_KEY,
  CHALLENGE_LOSS_ADJUSTMENT_CREDIT: GRADE_CORRECTION_KEY,
  CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT: GRADE_CORRECTION_KEY,
  CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT: GRADE_CORRECTION_KEY,
  LIFE_REVERSAL: 'accounting.movements.kinds.lives.LIFE_REVERSAL',
};

/**
 * Name of a movement whose type the front does not know yet. The types are a compile-time union
 * only: Accounting can start sending a new one before this list learns it.
 */
export const UNKNOWN_KIND_KEYS: Readonly<Record<Exclude<MovementResource, 'items'>, string>> = {
  coins: 'accounting.movements.kinds.otherCoins',
  lives: 'accounting.movements.kinds.otherLives',
  xp: 'accounting.movements.kinds.otherXp',
};

/**
 * What an XP movement was. Roadmap sends no movement type: it is read from its source and from
 * the attempt the XP came from. A correction of a grade is a revision of that attempt, never a
 * new award; the prize of a Mercado chest has no attempt (DEC-033).
 */
export type XpMovementKind =
  'RECTIFICATION' | 'POST_PASS_REPEAT' | 'APPROVED' | 'DISAPPROVED' | 'MARKET_CHEST' | 'OTHER';

/** i18n key of the name of each XP movement kind. */
export const XP_KIND_KEYS: Readonly<Record<XpMovementKind, string>> = {
  RECTIFICATION: GRADE_CORRECTION_KEY,
  POST_PASS_REPEAT: 'accounting.movements.kinds.xp.POST_PASS_REPEAT',
  APPROVED: 'accounting.movements.kinds.xp.APPROVED',
  DISAPPROVED: 'accounting.movements.kinds.xp.DISAPPROVED',
  MARKET_CHEST: 'accounting.movements.kinds.xp.MARKET_CHEST',
  OTHER: UNKNOWN_KIND_KEYS.xp,
};

/**
 * Kind of an XP movement. A revision above the first is a correction of the grade, whatever its
 * sign: Roadmap guarantees that a negative row is always one. `DISAPPROVE` is the status Motor
 * closes a failed attempt with; `DISAPPROVED` is accepted too, in case it ever sends that. The
 * prize of a chest is told by its source alone.
 */
export function xpMovementKind(entry: BackendXpMovement): XpMovementKind {
  if (entry.sourceType === 'MARKET_CHEST') {
    return 'MARKET_CHEST';
  }
  if ((entry.resultRevision ?? 1) > 1) {
    return 'RECTIFICATION';
  }
  if (entry.postPassRepeat) {
    return 'POST_PASS_REPEAT';
  }
  if (entry.status === 'APPROVED') {
    return 'APPROVED';
  }
  if (entry.status === 'DISAPPROVE' || entry.status === 'DISAPPROVED') {
    return 'DISAPPROVED';
  }
  return 'OTHER';
}

/**
 * Transaction an XP movement is part of: the order of a chest, the closure of an attempt or the
 * rectification that changed it.
 */
export function xpTransactionRef(entry: BackendXpMovement): string | null {
  const kind = xpMovementKind(entry);
  if (kind === 'MARKET_CHEST') return transactionRef('order', entry.referenceId);
  return transactionRef(kind === 'RECTIFICATION' ? 'fix' : 'attempt', entry.idAttempt);
}

/** XP of some movements, corrections included: a lowered grade subtracts. */
export function netXp(xp: readonly BackendXpMovement[]): number {
  return xp.reduce((sum, entry) => (entry.countedInCourse ? sum + entry.xp : sum), 0);
}

/**
 * Title of an XP movement: its kind and, when the attempt was graded, the grade. The grade is
 * not translated, it is two numbers, and it is only added when Roadmap sends both.
 */
function xpTitle(entry: BackendXpMovement, name: string): string {
  return entry.score !== null && entry.maxScore !== null
    ? `${name} · ${entry.score}/${entry.maxScore}`
    : name;
}

/** The key of `type` in `keys`, or `fallback` for a type that is not there. */
function kindKey(
  keys: Readonly<Partial<Record<string, string>>>,
  type: string,
  fallback: string,
): string {
  return (Object.hasOwn(keys, type) ? keys[type] : undefined) ?? fallback;
}

/**
 * Start of the period `months` back from `now`, as ISO-8601 for the `from` query param. When the
 * day does not exist in the target month (31 Mar minus 1 month) it clamps to that month's last day
 * instead of overflowing into the next one.
 */
export function periodStart(months: number, now: Date = new Date()): string {
  const start = new Date(now);
  const day = start.getDate();
  start.setDate(1);
  start.setMonth(start.getMonth() - months);
  const lastDay = new Date(start.getFullYear(), start.getMonth() + 1, 0).getDate();
  start.setDate(Math.min(day, lastDay));
  return start.toISOString();
}

/** The part of a ledger entry that says which challenge attempt it belongs to. */
interface ChallengeRef {
  movementType: string;
  sourceReferenceId: string | null;
}

/** Coins movements whose `sourceReferenceId` is the Mercado order that bought an item. */
const ORDER_KINDS: ReadonlySet<string> = new Set<BackendCoinsMovement['movementType']>([
  'DIRECT_PURCHASE_DEBIT',
  'AUCTION_WIN_DEBIT',
]);

/** Translates an i18n key in the active language; `params` fill its `{{ name }}` placeholders. */
export type Translate = (key: string, params?: Record<string, string>) => string;

/**
 * i18n key of the name of each coins movement whose `sourceReferenceId` is the Motor attempt id
 * of a challenge, when the title of that challenge is known: a short kind ("Desafío resuelto")
 * followed by `{{ challenge }}`.
 */
const CHALLENGE_COIN_KINDS: Readonly<
  Partial<Record<BackendCoinsMovement['movementType'], string>>
> = {
  CHALLENGE_CREDIT: 'accounting.movements.withChallenge.CHALLENGE_CREDIT',
  CHALLENGE_BONUS_CREDIT: 'accounting.movements.withChallenge.CHALLENGE_BONUS_CREDIT',
  CHALLENGE_ADJUSTMENT_CREDIT: GRADE_CORRECTION_CHALLENGE_KEY,
  CHALLENGE_ADJUSTMENT_DEBIT: GRADE_CORRECTION_CHALLENGE_KEY,
};

/**
 * Same as {@link CHALLENGE_COIN_KINDS} for lives: the title already says it was a challenge, so
 * the kind drops it ("Vida perdida", not "Vida perdida en un desafío").
 */
const CHALLENGE_LIFE_KINDS: Readonly<
  Partial<Record<BackendLivesMovement['movementType'], string>>
> = {
  CHALLENGE_DEDUCT: 'accounting.movements.withChallenge.CHALLENGE_DEDUCT',
  CHALLENGE_RECOVERY_CREDIT: 'accounting.movements.withChallenge.CHALLENGE_RECOVERY_CREDIT',
  CHALLENGE_LOSS_ADJUSTMENT_DEBIT: GRADE_CORRECTION_CHALLENGE_KEY,
  CHALLENGE_LOSS_ADJUSTMENT_CREDIT: GRADE_CORRECTION_CHALLENGE_KEY,
  CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT: GRADE_CORRECTION_CHALLENGE_KEY,
  CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT: GRADE_CORRECTION_CHALLENGE_KEY,
};

/**
 * True when some movement carries a Motor attempt id, so its challenge can be named. Every XP
 * movement of an attempt carries it, whatever its kind.
 */
export function hasChallengeMovements(
  coins: readonly BackendCoinsMovement[],
  lives: readonly BackendLivesMovement[],
  xp: readonly BackendXpMovement[] = [],
): boolean {
  return (
    coins.some(
      entry => Object.hasOwn(CHALLENGE_COIN_KINDS, entry.movementType) && !!entry.sourceReferenceId,
    ) ||
    lives.some(
      entry => Object.hasOwn(CHALLENGE_LIFE_KINDS, entry.movementType) && !!entry.sourceReferenceId,
    ) ||
    xp.some(entry => entry.countedInCourse && !!entry.idAttempt)
  );
}

/**
 * Merges both ledgers into one list, newest first. `translate` names each movement from its
 * kind. The free text (`description`) the backend sends is never shown: it carries internal ids
 * ("Coin hold 3cd62bbc-… confirmed"). The item a purchase bought is asked to Mercado by its
 * `orderId` instead. A challenge movement adds the title of its challenge to the name when
 * `challengeTitles` has its attempt id; without it the name stays the kind's and the id is never
 * shown.
 *
 * `xp` are the XP movements of Roadmap, which is the only resource of the list this service does
 * not own. They carry the attempt id too, so they name their challenge from the same map, and
 * they are optional: when Roadmap does not answer, the list is the two ledgers, as before.
 */
export function toWalletMovements(
  coins: readonly BackendCoinsMovement[],
  lives: readonly BackendLivesMovement[],
  translate: Translate,
  challengeTitles: ReadonlyMap<string, string> = new Map(),
  xp: readonly BackendXpMovement[] = [],
): WalletMovement[] {
  // A handful of kinds for any number of entries: each name is translated once per call.
  const names = new Map<string, string>();
  const name = (key: string): string => {
    let text = names.get(key);
    if (text === undefined) {
      text = translate(key);
      names.set(key, text);
    }
    return text;
  };
  // The short kind and the challenge title when the attempt is known; else the kind's name.
  const named = (
    kind: string,
    challengeKinds: Readonly<Partial<Record<string, string>>>,
    entry: ChallengeRef,
  ): string => {
    const key = kindKey(challengeKinds, entry.movementType, '');
    const title = key
      ? challengeTitles.get(entry.sourceReferenceId?.toLowerCase() ?? '')
      : undefined;
    return key && title !== undefined ? translate(key, { challenge: title }) : kind;
  };
  const rows: WalletMovement[] = [
    ...coins.map(entry => ({
      id: `coins-${entry.id}`,
      resource: 'coins' as const,
      amount: entry.amount,
      title: named(
        name(kindKey(COIN_KIND_KEYS, entry.movementType, UNKNOWN_KIND_KEYS.coins)),
        CHALLENGE_COIN_KINDS,
        entry,
      ),
      auction:
        entry.movementType === 'AUCTION_WIN_DEBIT' ||
        entry.movementType === 'AUCTION_LOSING_BID_DEBIT',
      reversed: Boolean(entry.reversedByEntryId),
      orderId: ORDER_KINDS.has(entry.movementType) ? entry.sourceReferenceId : null,
      note: manualGrantNote(entry.movementType, entry.description),
      transactionRef: transactionRef(phaseOf(entry.movementType), entry.sourceReferenceId),
      kind: entry.movementType,
      balanceAfter: entry.balanceAfter,
      occurredAt: new Date(entry.createdDatetime),
    })),
    ...lives.map(entry => ({
      id: `lives-${entry.id}`,
      resource: 'lives' as const,
      amount: entry.quantity,
      title: named(
        name(kindKey(LIFE_KIND_KEYS, entry.movementType, UNKNOWN_KIND_KEYS.lives)),
        CHALLENGE_LIFE_KINDS,
        entry,
      ),
      auction: false,
      reversed: Boolean(entry.reversedByEntryId),
      orderId: null,
      transactionRef: transactionRef(phaseOf(entry.movementType), entry.sourceReferenceId),
      kind: entry.movementType,
      balanceAfter: null,
      occurredAt: new Date(entry.createdDatetime),
    })),
    // The XP of a roadmap with its own scope does not add to the course total, so listing it
    // here would not add up to the XP of the card: it is left out.
    ...xp
      .filter(entry => entry.countedInCourse)
      .map((entry, index) => {
        const kind = xpMovementKind(entry);
        if (kind === 'MARKET_CHEST') {
          return [chestXpMovement(entry, name(XP_KIND_KEYS[kind]), index)];
        }
        const title = challengeTitles.get(entry.idAttempt?.toLowerCase() ?? '');
        const challengeKey =
          kind === 'RECTIFICATION'
            ? GRADE_CORRECTION_CHALLENGE_KEY
            : `accounting.movements.withChallenge.xp.${kind}`;
        const kindName =
          kind !== 'OTHER' && title !== undefined
            ? translate(challengeKey, { challenge: title })
            : name(XP_KIND_KEYS[kind]);
        const movement: WalletMovement = {
          // Roadmap sends no row id: the attempt and its revision identify the movement, and
          // the index keeps the key unique for the rows recorded before the attempt was kept.
          id: `xp-${entry.idAttempt ?? 'legacy'}-${entry.resultRevision ?? 0}-${index}`,
          resource: 'xp' as const,
          amount: entry.xp,
          title: xpTitle(entry, kindName),
          auction: false,
          // Roadmap does not say which row a correction corrected, so no row is marked undone.
          reversed: false,
          orderId: null,
          transactionRef: xpTransactionRef(entry),
          kind: 'XP',
          balanceAfter: null,
          occurredAt: new Date(entry.recordedAt),
        };
        return withXpBonus(movement, entry.bonusXp);
      })
      .flat(),
  ];
  return rows.sort((a, b) => b.occurredAt.getTime() - a.occurredAt.getTime());
}

/**
 * The XP of a challenge split in what the challenge gave and the daily goal or streak bonus that
 * Roadmap reports inside it (tpi-roadmap#518), as two parts of the same transaction. Without a
 * bonus, or with one that does not fit inside the XP (not the same sign, or larger), the movement
 * stays whole. When the bonus is all the XP, only the bonus part is left.
 */
function withXpBonus(
  movement: WalletMovement,
  bonusXp: number | null | undefined,
): WalletMovement[] {
  const bonus = bonusXp ?? 0;
  const fits =
    Number.isFinite(bonus) &&
    bonus !== 0 &&
    Math.sign(bonus) === Math.sign(movement.amount) &&
    Math.abs(bonus) <= Math.abs(movement.amount);
  if (!fits) {
    return [movement];
  }
  const bonusPart: WalletMovement = {
    ...movement,
    id: `${movement.id}-bonus`,
    amount: bonus,
    kind: XP_BONUS_KIND,
  };
  const rest = movement.amount - bonus;
  return rest === 0 ? [bonusPart] : [{ ...movement, amount: rest }, bonusPart];
}

/**
 * The XP a Mercado chest gave (DEC-033). It joins the chest debit of the same order, whose
 * `sourceReferenceId` is the `order_id` Roadmap keeps as `referenceId`, so the purchase reads as
 * one row: the coins it cost and the XP it gave.
 */
function chestXpMovement(entry: BackendXpMovement, title: string, index: number): WalletMovement {
  return {
    id: `xp-chest-${entry.referenceId ?? 'unknown'}-${index}`,
    resource: 'xp',
    amount: entry.xp,
    title,
    auction: false,
    reversed: false,
    orderId: null,
    transactionRef: xpTransactionRef(entry),
    kind: MARKET_CHEST_XP_KIND,
    balanceAfter: null,
    occurredAt: new Date(entry.recordedAt),
  };
}

/** Rows of the item ledger as movements of the full list: their title also names the item. */
export function itemsToWalletMovements(
  entries: readonly ItemLedgerEntry[],
  translate: Translate,
): WalletMovement[] {
  return entries.map(entry => ({
    id: `items-${entry.id}`,
    resource: 'items' as const,
    amount: entry.amount ?? 0,
    title: translate('accounting.movements.withItem', {
      kind: translate(entry.kindKey),
      item: entry.itemName,
    }),
    auction: false,
    reversed: false,
    orderId: null,
    transactionRef: entry.transactionRef ?? null,
    kind: entry.type ?? entry.kindKey,
    item: entry,
    balanceAfter: null,
    occurredAt: entry.occurredAt,
  }));
}

/** Which movement heads a transaction (see `partRank`). */
const headRank = (movement: WalletMovement): number => partRank(movement.resource, movement.kind);

/**
 * Origin of each Mercado order the coins name (lower case): an auction, a goal or a chest; a
 * direct purchase that `chestOrders` names is a chest. The item ledger names its items with it.
 */
export function orderOrigins(
  coins: readonly BackendCoinsMovement[],
  chestOrders: ReadonlySet<string> = new Set(),
): Map<string, OrderOrigin> {
  const origins = new Map<string, OrderOrigin>();
  for (const order of chestOrders) origins.set(order, 'chest');
  for (const entry of coins) {
    const ref = transactionRef(phaseOf(entry.movementType), entry.sourceReferenceId);
    const origin = orderOrigin(ref, [entry.movementType], chestOrders);
    if (ref && origin && origin !== 'purchase') origins.set(ref.slice('order:'.length), origin);
  }
  return origins;
}

/**
 * The movements of one transaction as one row: a Mercado purchase is the coins it cost and the
 * item (or the life) it gave; a challenge its XP, coins, life and the charges it spent; a
 * reversal everything it undid. The title of a purchase names what was bought, and several units
 * of the same item read as one "Escudo ×3". A movement whose partners are not in the list
 * (outside the period, or cut) stays a row of its own. Takes the list sorted, newest first, and
 * keeps that order. A purchase of AI credits (`aiCreditOrders`, from Mercado) is named after its
 * pack: it is only the coins it cost, because the credits are LLM's and never reach the ledgers.
 */
export function joinWalletTransactions(
  movements: readonly WalletMovement[],
  translate: Translate,
  chestOrders: ReadonlySet<string> = new Set(),
  aiCreditOrders: ReadonlyMap<string, string | null> = new Map(),
): WalletMovement[] {
  return joinTransactions(movements, {
    ref: movement => movement.transactionRef ?? null,
    rank: headRank,
    time: movement => movement.occurredAt.getTime(),
  }).map(({ head: original, legs }) => {
    // A chest is paid as a purchase: its debit is named after the chest.
    const chest =
      original.resource === 'coins' &&
      orderOrigin(
        original.transactionRef,
        [original, ...legs].map(movement => movement.kind ?? ''),
        chestOrders,
      ) === 'chest';
    const head = chest
      ? { ...original, title: translate(CHEST_KIND_KEY) }
      : withAiCreditsTitle(original, aiCreditOrders, translate);
    if (legs.length === 0) {
      return head;
    }
    // A reversal of a challenge writes one coins entry per credit it undoes: they read as one.
    const [first, ...joined] = joinLegs([head, ...bonusAfterItsResource(legs)]);
    return {
      ...first,
      title: isOrderRef(head.transactionRef)
        ? transactionTitle(head, joined, translate, chest)
        : head.title,
      // Undone if any part was: the XP of a reversed challenge carries no mark of its own.
      reversed: head.reversed || legs.some(leg => leg.reversed),
      legs: joined,
    };
  });
}

/**
 * The legs in the order they came, each bonus moved right after the last leg of its resource, so
 * a row reads "+250 XP · +1 XP de bono · +100 monedas · +114 monedas de bono" whatever the order
 * the ledgers wrote them in. With no leg of its resource the bonus goes first, right after the
 * head, which is then the part it belongs to or the XP of the challenge.
 */
function bonusAfterItsResource(legs: readonly WalletMovement[]): WalletMovement[] {
  const ordered = legs.filter(leg => !isBonusPart(leg.kind));
  for (const bonus of legs.filter(leg => isBonusPart(leg.kind))) {
    const last = ordered.map(leg => leg.resource).lastIndexOf(bonus.resource);
    ordered.splice(last + 1, 0, bonus);
  }
  return ordered;
}

/** True when two legs move the same thing: the same item, or the same resource without one. */
function sameThing(a: WalletMovement, b: WalletMovement): boolean {
  if (a.item && b.item) {
    return (
      a.item.kindKey === b.item.kindKey &&
      a.item.itemName === b.item.itemName &&
      a.item.art.kind === b.item.art.kind &&
      a.item.unit === b.item.unit
    );
  }
  // A chest debit and the coins it gave are not added up: one costs, the other is a prize.
  return !a.item && !b.item && a.resource === b.resource && a.kind === b.kind;
}

/** Units of the same thing as one leg, with their amounts added: one purchase of three shields. */
function joinLegs(legs: readonly WalletMovement[]): WalletMovement[] {
  return mergeParts(legs, sameThing, (a, b) => ({ ...a, amount: a.amount + b.amount }));
}

/**
 * Title of a joined transaction: the kind of the debit and what it bought, "Compra en la tienda -
 * Escudo ×2". A life purchase already says it in its own title, "Vida comprada en la tienda".
 */
function transactionTitle(
  head: WalletMovement,
  legs: readonly WalletMovement[],
  translate: Translate,
  chest: boolean,
): string {
  const items = legs.flatMap(leg => {
    if (!leg.item) return [];
    return leg.amount > 1
      ? [
          translate('accounting.movements.itemUnits', {
            item: leg.item.itemName,
            units: `${leg.amount}`,
          }),
        ]
      : [leg.item.itemName];
  });
  if (items.length > 0) {
    return translate('accounting.movements.withItem', { kind: head.title, item: items.join(', ') });
  }
  // A chest keeps its name whatever it gave; a store purchase of a life takes the life's.
  const life = chest ? undefined : legs.find(leg => leg.resource === 'lives');
  return life?.title ?? head.title;
}

/** Name of a chest bought in Mercado: it is paid as a purchase, and it is not one. */
const CHEST_KIND_KEY = 'accounting.movements.kinds.chest';

/** Name of a purchase of AI credits: the coins of a pack whose credits LLM keeps. */
const AI_CREDITS_KIND_KEY = 'accounting.movements.kinds.aiCredits';

/**
 * A store debit for an AI credits pack reads "Compra de créditos de IA - <pack>", or without the
 * pack when Mercado has no name for it; any other movement stays as it is.
 */
function withAiCreditsTitle(
  movement: WalletMovement,
  aiCreditOrders: ReadonlyMap<string, string | null>,
  translate: Translate,
): WalletMovement {
  const ref = movement.transactionRef;
  if (
    movement.resource !== 'coins' ||
    movement.kind !== 'DIRECT_PURCHASE_DEBIT' ||
    !isOrderRef(ref)
  ) {
    return movement;
  }
  const order = ref!.slice('order:'.length).toLowerCase();
  if (!aiCreditOrders.has(order)) return movement;
  const kind = translate(AI_CREDITS_KIND_KEY);
  const pack = aiCreditOrders.get(order);
  return {
    ...movement,
    title: pack ? translate('accounting.movements.withItem', { kind, item: pack }) : kind,
  };
}

/** Several lists of movements as one, newest first. */
export function mergeMovements(...lists: (readonly WalletMovement[])[]): WalletMovement[] {
  return lists.flat().sort((a, b) => b.occurredAt.getTime() - a.occurredAt.getTime());
}

/** Direction filter of the movements list, about coins only; `all` shows every movement. */
export const MOVEMENT_DIRECTIONS = ['all', 'credit', 'debit'] as const;

/** One of `MOVEMENT_DIRECTIONS`. */
export type MovementDirection = (typeof MOVEMENT_DIRECTIONS)[number];

/**
 * Applies the resource filter and a case/accent-insensitive title search, on a list read whole.
 * The title is the kind of movement plus the title of its challenge (read from Motor, see
 * `toWalletMovements`) or the name of its item (see `itemsToWalletMovements`). A purchase of coins
 * does not know its item until it is opened, so that name is not searched. The direction is not
 * here: Accounting applies it to the net coins of each transaction.
 */
export function filterMovements(
  movements: readonly WalletMovement[],
  resource: MovementResourceFilter,
  query: string,
): WalletMovement[] {
  const needle = normalize(query);
  return movements.filter(
    movement =>
      (resource === 'all' || movementParts(movement).some(part => part.resource === resource)) &&
      (needle === '' || normalize(movement.title).includes(needle)),
  );
}

/** How the day groups are named: today and yesterday by name, older days by `locale`. */
export interface DayLabels {
  today: string;
  yesterday: string;
}

/**
 * Groups already-sorted movements by calendar day. The day is the one of the SYS-02 zone, the same
 * the visible date uses, so a group never mixes two displayed days. Today and yesterday are named;
 * older days use the date format of SYS-03.
 */
export function groupMovementsByDay(
  movements: readonly WalletMovement[],
  labels: DayLabels,
  format: Pick<RegionalFormatService, 'date' | 'dayKey' | 'todayAndYesterdayKeys'>,
  now: Date = new Date(),
): MovementDayGroup[] {
  const { today, yesterday } = format.todayAndYesterdayKeys(now);
  const groups: MovementDayGroup[] = [];
  for (const movement of movements) {
    const key = format.dayKey(movement.occurredAt);
    let group = groups.at(-1);
    if (group?.key !== key) {
      let label = format.date(movement.occurredAt);
      if (key === today) {
        label = labels.today;
      } else if (key === yesterday) {
        label = labels.yesterday;
      }
      group = { key, label, movements: [] };
      groups.push(group);
    }
    group.movements.push(movement);
  }
  return groups;
}

/**
 * Local midnight of a `yyyy-mm-dd` day, or undefined when the text is not a real day or its year
 * is before `FIRST_YEAR`. `setFullYear` keeps years 0-99 as they are (`new Date(2, 0, 1)` would
 * be 1902).
 */
export function localDay(text: string): Date | undefined {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(text);
  if (!match) {
    return undefined;
  }
  const [year, month, day] = match.slice(1).map(Number);
  if (year < FIRST_YEAR) {
    return undefined;
  }
  const date = new Date(0);
  date.setFullYear(year, month - 1, day);
  date.setHours(0, 0, 0, 0);
  return date.getFullYear() === year && date.getMonth() === month - 1 && date.getDate() === day
    ? date
    : undefined;
}

/** The search fold, under the name the economy screens import. */
export const normalize = foldText;
