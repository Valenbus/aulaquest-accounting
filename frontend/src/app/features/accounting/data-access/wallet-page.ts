import type {
  BackendCoinsMovement,
  BackendItemMovement,
  BackendLivesMovement,
  BackendOwnMovement,
} from './accounting-http/backend-accounting.dto';
import { xpTransactionRef } from './accounting-movements';
import {
  RECTIFICATION_GAP_MS,
  phaseOf,
  transactionRef,
  type TransactionPhase,
} from './movement-transactions';
import type { BackendXpMovement } from './roadmap-http/roadmap-xp-api.service';

/** The rows of `/me/movements` by ledger, each in the order of the page. */
export interface OwnLedgers {
  coins: BackendCoinsMovement[];
  lives: BackendLivesMovement[];
  items: BackendItemMovement[];
}

/** Splits the rows by ledger, to read them with the mapping of each one. */
export function splitLedgers(rows: readonly BackendOwnMovement[]): OwnLedgers {
  return {
    coins: rows.flatMap(row => row.coins ?? []),
    lives: rows.flatMap(row => row.lives ?? []),
    items: rows.flatMap(row => row.item ?? []),
  };
}

/**
 * When the oldest transaction of a page started, which is what Accounting pages by: the last row,
 * as the transactions come newest first and the entries of each one too.
 */
export function oldestStart(rows: readonly BackendOwnMovement[]): number | undefined {
  const last = rows.at(-1);
  const entry = last?.coins ?? last?.lives ?? last?.item;
  return entry ? Date.parse(entry.createdDatetime) : undefined;
}

/**
 * Where the XP that moved nothing in Accounting (a repeat, a challenge without coins) is listed:
 * on the page whose stretch of time holds it. An unset bound is open.
 */
export interface XpStretch {
  /** Start of the oldest transaction of the page, included; unset on the last page. */
  from?: number;
  /** Start of the oldest transaction of the page before, excluded; unset on the first page. */
  to?: number;
  /** That transaction: the XP that joins it is listed there. */
  before?: readonly BackendOwnMovement[];
}

/**
 * The XP one page of transactions shows: the one that joins a transaction of the page, whenever it
 * was recorded, and, with a `stretch`, the rest recorded in it. Roadmap cannot be paged along with
 * Accounting, so its history is read apart and placed here.
 *
 * ponytail: only the transaction before the page is known, so an XP Roadmap recorded late, after
 * newer transactions filled a page, reads alone there and joined on the page of its transaction.
 * Exact placing needs Accounting and Roadmap to page together.
 */
export function xpForPage(
  rows: readonly BackendOwnMovement[],
  xp: readonly BackendXpMovement[],
  stretch: XpStretch | null,
): BackendXpMovement[] {
  const onPage = timesByRef(rows);
  const before = timesByRef(stretch?.before ?? []);
  return xp.filter(entry => {
    if (joins(entry, onPage)) return true;
    if (!stretch || joins(entry, before)) return false;
    const at = Date.parse(entry.recordedAt);
    return at >= (stretch.from ?? -Infinity) && at < (stretch.to ?? Infinity);
  });
}

/** When each transaction of some rows moved, by the reference the list joins them with. */
function timesByRef(rows: readonly BackendOwnMovement[]): Map<string, number[]> {
  const { coins, lives, items } = splitLedgers(rows);
  const times = new Map<string, number[]>();
  const add = (
    phase: TransactionPhase | undefined,
    reference: string | null,
    createdDatetime: string,
  ): void => {
    const ref = transactionRef(phase, reference);
    if (ref) times.set(ref, [...(times.get(ref) ?? []), Date.parse(createdDatetime)]);
  };
  for (const entry of [...coins, ...lives]) {
    add(phaseOf(entry.movementType), entry.sourceReferenceId, entry.createdDatetime);
  }
  for (const item of items) {
    const phase = phaseOf(item.movementType);
    const byOrder = item.movementType === 'ACQUIRED' || item.movementType === 'REVOKED';
    add(phase, byOrder ? item.orderId : item.challengeId, item.createdDatetime);
  }
  return times;
}

/** Whether an XP row joins one of the transactions, by the rule of `joinTransactions`. */
function joins(entry: BackendXpMovement, times: ReadonlyMap<string, number[]>): boolean {
  const ref = xpTransactionRef(entry);
  const moved = ref ? times.get(ref) : undefined;
  if (!moved) return false;
  // An attempt can be rectified more than once: only time tells one rectification from another.
  if (!ref?.startsWith('fix:')) return true;
  const at = Date.parse(entry.recordedAt);
  return moved.some(time => Math.abs(time - at) <= RECTIFICATION_GAP_MS);
}
