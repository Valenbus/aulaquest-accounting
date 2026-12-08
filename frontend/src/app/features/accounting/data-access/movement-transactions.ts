/**
 * One transaction of the ledgers: the movement that heads it and the movements of other ledgers
 * that the same transaction wrote. A Mercado purchase debits the coins and credits the item (or
 * the life) it bought; a challenge closes with its XP, its coins, a life and the charges of the
 * items it used. Each ledger writes its own row, with the same reference.
 */
export interface Transaction<T> {
  /** The movement the row is read from: date, kind, reversal state. */
  head: T;
  /** The other movements of the transaction, in the order given. */
  legs: T[];
}

/** How to read a movement when joining the movements of one transaction. */
export interface TransactionKeys<T> {
  /** Reference shared by every movement of a transaction (see {@link transactionRef}); or null. */
  ref: (movement: T) => string | null;
  /** Which movement heads its transaction: the lowest rank, the first one on a tie. */
  rank: (movement: T) => number;
  /** When it happened, in milliseconds. */
  time: (movement: T) => number;
}

/**
 * What a ledger entry was part of. The same Motor attempt has a closure, its rectifications and a
 * reversal; the same Mercado order a purchase and a refund. Each is a transaction of its own.
 */
export type TransactionPhase = 'order' | 'attempt' | 'fix' | 'undo';

/** `kind` of the row of the XP a Mercado chest gave (Roadmap source `MARKET_CHEST`). */
export const MARKET_CHEST_XP_KIND = 'MARKET_CHEST_XP';

/** Phase of each ledger type (coins, lives and items, whose names never collide). */
const PHASES: Readonly<Record<string, TransactionPhase>> = {
  // A Mercado order: the coins it cost, the life, the item or the coins (of a store chest) it gave.
  DIRECT_PURCHASE_DEBIT: 'order',
  CHEST_COIN_PRIZE_CREDIT: 'order',
  AUCTION_WIN_DEBIT: 'order',
  // A losing bid of an auction where the losing bids pay (tpi-accounting#453).
  AUCTION_LOSING_BID_DEBIT: 'order',
  COLLECTIVE_PURCHASE_DEBIT: 'order',
  COLLECTIVE_FORFEIT_DEBIT: 'order',
  LIFE_PURCHASE_CREDIT: 'order',
  ACQUIRED: 'order',
  // The closure of a Motor attempt: coins, the life lost or won back, the charges spent.
  CHALLENGE_CREDIT: 'attempt',
  CHALLENGE_BONUS_CREDIT: 'attempt',
  CHALLENGE_DEDUCT: 'attempt',
  CHALLENGE_RECOVERY_CREDIT: 'attempt',
  RESOLVED: 'attempt',
  // A rectification of the grade of that attempt.
  CHALLENGE_ADJUSTMENT_CREDIT: 'fix',
  CHALLENGE_ADJUSTMENT_DEBIT: 'fix',
  CHALLENGE_LOSS_ADJUSTMENT_DEBIT: 'fix',
  CHALLENGE_LOSS_ADJUSTMENT_CREDIT: 'fix',
  CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT: 'fix',
  CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT: 'fix',
  RECTIFICATION_SPENT: 'fix',
  RECTIFICATION_RESTORED: 'fix',
  // A reversal keeps the reference of what it undoes: a refund, or a reversed attempt.
  COINS_REVERSAL: 'undo',
  LIFE_REVERSAL: 'undo',
  REVOKED: 'undo',
  CHARGE_RESTORED: 'undo',
};

/**
 * Phase of a ledger type; undefined for one that joins nothing: the initial lives, a manual
 * adjustment, or the prize of the chest minigame of the map (`CHEST_REWARD_CREDIT`).
 */
export function phaseOf(type: string): TransactionPhase | undefined {
  return Object.hasOwn(PHASES, type) ? PHASES[type] : undefined;
}

/**
 * Reference of a movement's transaction: its phase and the order or attempt it names, in lower
 * case (each service writes the same UUID its own way). Null without either.
 */
export function transactionRef(
  phase: TransactionPhase | undefined,
  reference: string | null | undefined,
): string | null {
  return phase && reference ? `${phase}:${reference.toLowerCase()}` : null;
}

/** Where a Mercado order came from: the store, an auction, a collective goal or a chest. */
export type OrderOrigin = 'purchase' | 'auction' | 'goal' | 'chest';

/** The origin each ledger type of an order states by itself. */
const ORIGINS: Readonly<Record<string, OrderOrigin>> = {
  DIRECT_PURCHASE_DEBIT: 'purchase',
  AUCTION_WIN_DEBIT: 'auction',
  AUCTION_LOSING_BID_DEBIT: 'auction',
  COLLECTIVE_PURCHASE_DEBIT: 'goal',
  COLLECTIVE_FORFEIT_DEBIT: 'goal',
  // Only a store chest gives coins: its prize tells the order is a chest without Mercado.
  CHEST_COIN_PRIZE_CREDIT: 'chest',
  // The same for the XP a chest gave (Roadmap `MARKET_CHEST`, DEC-033).
  [MARKET_CHEST_XP_KIND]: 'chest',
};

/**
 * Origin of an order from the types of its movements. A chest is paid as a direct purchase, so
 * its debit cannot tell it: `chestOrders` (from Mercado, lower case) names the chest orders, and
 * so does a coins prize, which only a chest gives. Undefined when nothing says it: an item whose
 * debit is not in the list.
 */
export function orderOrigin(
  ref: string | null | undefined,
  types: readonly string[],
  chestOrders: ReadonlySet<string> = new Set(),
): OrderOrigin | undefined {
  if (!isOrderRef(ref)) return undefined;
  if (chestOrders.has(ref!.slice('order:'.length).toLowerCase())) return 'chest';
  const origins = types.flatMap(type => (Object.hasOwn(ORIGINS, type) ? [ORIGINS[type]] : []));
  return origins.includes('chest') ? 'chest' : origins[0];
}

/** True when the reference is a Mercado order: the row is named after what it bought. */
export function isOrderRef(ref: string | null | undefined): boolean {
  return !!ref?.startsWith('order:');
}

/**
 * Longest gap between the movements of one rectification. An attempt can be rectified more than
 * once, with the same reference each time; XP comes from Roadmap a moment after the coins.
 */
export const RECTIFICATION_GAP_MS = 5 * 60 * 1000;

/**
 * Longest gap inside one transaction of this reference. A rectification named by its attempt alone
 * (`fix:<attempt>`, as the front works it out: the `/me` routes, or a deploy without
 * tpi-accounting#481) has no revision to tell two apart, so time does. One that carries its
 * revision (`fix:<attempt>:<revision>`, from Accounting) needs no time rule. Anything after the
 * reference that has no `:` (the `@<student>` of the professor's list) does not count.
 */
const gapOf = (ref: string): number =>
  ref.startsWith('fix:') && ref.split(':').length === 2 ? RECTIFICATION_GAP_MS : Infinity;

/**
 * Joins the movements that share a transaction reference into one, at the place of its head. A
 * rectification further than {@link RECTIFICATION_GAP_MS} from the previous movement of the same
 * attempt starts another, when its reference carries no revision. A movement without a reference is a transaction of its own, and so is
 * one whose partners are outside the list (another period): nothing listed disappears.
 */
export function joinTransactions<T>(
  movements: readonly T[],
  keys: TransactionKeys<T>,
): Transaction<T>[] {
  const groups: T[][] = [];
  const open = new Map<string, { members: T[]; last: number }>();
  for (const movement of movements) {
    const ref = keys.ref(movement)?.toLowerCase();
    const time = keys.time(movement);
    const group = ref ? open.get(ref) : undefined;
    if (ref && group && Math.abs(time - group.last) <= gapOf(ref)) {
      group.members.push(movement);
      group.last = time;
      continue;
    }
    const members = [movement];
    groups.push(members);
    if (ref) open.set(ref, { members, last: time });
  }
  const order = new Map(movements.map((movement, index) => [movement, index]));
  return groups
    .map(members => {
      const head = members.reduce((best, m) => (keys.rank(m) < keys.rank(best) ? m : best));
      return { head, legs: members.filter(m => m !== head) };
    })
    .sort((a, b) => (order.get(a.head) ?? 0) - (order.get(b.head) ?? 0));
}

/**
 * Where a part of a transaction goes, the student's and the professor's alike: it heads the row
 * and orders its amounts. The XP of a challenge first (its title carries the grade), then the
 * coins (the debit of an order before the coins a chest gave), the lives and the items.
 */
const PART_RANK: Readonly<Record<string, number>> = { xp: 0, coins: 1, lives: 3, items: 4 };

/** `kind` of the part of an XP movement that is a daily goal or streak bonus (tpi-roadmap#518). */
export const XP_BONUS_KIND = 'XP_BONUS';

/** Parts that are the daily goal or streak bonus of a challenge, coins or XP. */
const BONUS_KINDS: ReadonlySet<string> = new Set(['CHALLENGE_BONUS_CREDIT', XP_BONUS_KIND]);

/** True when the part is the daily goal or streak bonus of a challenge, coins or XP. */
export function isBonusPart(type?: string | null): boolean {
  return !!type && BONUS_KINDS.has(type);
}

/**
 * Rank of a part by its resource and ledger type; lower goes first. What a chest gave, coins or
 * XP, goes after its debit, so the row is read from the debit and named after the chest. A bonus
 * goes right after what the challenge gave of the same resource, and never heads the row when
 * that is there.
 */
export function partRank(resource: string, type?: string | null): number {
  if (type === MARKET_CHEST_XP_KIND) return PART_RANK['coins'] + 1;
  const base = PART_RANK[resource] ?? PART_RANK['items'];
  if (isBonusPart(type)) return base + 0.5;
  return base + (type === 'CHEST_COIN_PRIZE_CREDIT' ? 1 : 0);
}

/**
 * The parts that move the same thing as one, their amounts added: one purchase of three shields.
 * `add` answers null when two parts cannot be added up, and they then stay apart.
 */
export function mergeParts<T>(
  parts: readonly T[],
  same: (a: T, b: T) => boolean,
  add: (a: T, b: T) => T | null,
): T[] {
  const merged: T[] = [];
  for (const part of parts) {
    const index = merged.findIndex(other => same(other, part));
    const sum = index >= 0 ? add(merged[index], part) : null;
    if (sum === null) {
      merged.push(part);
    } else {
      merged[index] = sum;
    }
  }
  return merged;
}
