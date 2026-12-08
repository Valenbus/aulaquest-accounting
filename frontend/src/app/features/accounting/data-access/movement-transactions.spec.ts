import { describe, expect, it } from 'vitest';

import {
  RECTIFICATION_GAP_MS,
  XP_BONUS_KIND,
  isBonusPart,
  isOrderRef,
  joinTransactions,
  mergeParts,
  orderOrigin,
  partRank,
  phaseOf,
  transactionRef,
  type Transaction,
  type TransactionKeys,
} from './movement-transactions';

interface Entry {
  id: string;
  ref: string | null;
  rank: number;
  at?: number;
}

const keys: TransactionKeys<Entry> = {
  ref: entry => entry.ref,
  rank: entry => entry.rank,
  time: entry => entry.at ?? 0,
};

const ids = (list: Transaction<Entry>[]): string[][] =>
  list.map(({ head, legs }) => [head.id, ...legs.map(leg => leg.id)]);

describe('joinTransactions', () => {
  it('puts the movements of a reference under the one of lowest rank, in its place', () => {
    const entries: Entry[] = [
      { id: 'item', ref: 'order:1', rank: 2 },
      { id: 'other', ref: null, rank: 0 },
      { id: 'debit', ref: 'order:1', rank: 0 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['other'], ['debit', 'item']]);
  });

  it('compares the reference in lower case', () => {
    const entries: Entry[] = [
      { id: 'debit', ref: 'order:ABC', rank: 0 },
      { id: 'item', ref: 'order:abc', rank: 1 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['debit', 'item']]);
  });

  it('joins the movements of a reference even when the usual head is not listed', () => {
    const entries: Entry[] = [
      { id: 'item-1', ref: 'order:1', rank: 2 },
      { id: 'item-2', ref: 'order:1', rank: 2 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['item-1', 'item-2']]);
  });

  it('never joins movements without a reference', () => {
    const entries: Entry[] = [
      { id: 'a', ref: null, rank: 0 },
      { id: 'b', ref: null, rank: 1 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['a'], ['b']]);
  });

  it('heads a tie with the first movement', () => {
    const entries: Entry[] = [
      { id: 'debit-1', ref: 'order:1', rank: 0 },
      { id: 'debit-2', ref: 'order:1', rank: 0 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['debit-1', 'debit-2']]);
  });

  it('keeps two rectifications of one attempt apart, and joins the parts of each', () => {
    const later = RECTIFICATION_GAP_MS * 3;
    const entries: Entry[] = [
      { id: 'xp-2', ref: 'fix:a', rank: 0, at: later + 1000 },
      { id: 'coins-2', ref: 'fix:a', rank: 1, at: later },
      { id: 'xp-1', ref: 'fix:a', rank: 0, at: 1000 },
      { id: 'coins-1', ref: 'fix:a', rank: 1, at: 0 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([
      ['xp-2', 'coins-2'],
      ['xp-1', 'coins-1'],
    ]);
  });

  it('joins a rectification whatever the time when its reference carries the revision', () => {
    const later = RECTIFICATION_GAP_MS * 3;
    const entries: Entry[] = [
      { id: 'coins-2', ref: 'fix:a:2', rank: 1, at: later * 2 },
      { id: 'xp-1', ref: 'fix:a:1', rank: 0, at: later },
      { id: 'coins-1', ref: 'fix:a:1', rank: 1, at: 0 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['coins-2'], ['xp-1', 'coins-1']]);
  });

  it('reads the reference before the student of the list of the professor', () => {
    const later = RECTIFICATION_GAP_MS * 3;
    const entries: Entry[] = [
      // Without the revision, time still tells two rectifications apart.
      { id: 'b', ref: 'fix:a@s1', rank: 1, at: later },
      { id: 'a', ref: 'fix:a@s1', rank: 1, at: 0 },
      // With it, they join whatever the time.
      { id: 'd', ref: 'fix:a:1@s1', rank: 1, at: later },
      { id: 'c', ref: 'fix:a:1@s1', rank: 1, at: 0 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['b'], ['a'], ['d', 'c']]);
  });

  it('joins a closure whatever the time between its parts', () => {
    const entries: Entry[] = [
      { id: 'xp', ref: 'attempt:a', rank: 0, at: RECTIFICATION_GAP_MS * 10 },
      { id: 'coins', ref: 'attempt:a', rank: 1, at: 0 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['xp', 'coins']]);
  });
});

describe('transactionRef', () => {
  it('names the order of a purchase in every ledger', () => {
    for (const type of ['DIRECT_PURCHASE_DEBIT', 'LIFE_PURCHASE_CREDIT', 'ACQUIRED']) {
      expect(transactionRef(phaseOf(type), 'O-1')).toBe('order:o-1');
    }
    expect(isOrderRef('order:o-1')).toBe(true);
  });

  it('tells a closure, a rectification and a reversal of one attempt apart', () => {
    expect(transactionRef(phaseOf('CHALLENGE_CREDIT'), 'a')).toBe('attempt:a');
    expect(transactionRef(phaseOf('RESOLVED'), 'a')).toBe('attempt:a');
    expect(transactionRef(phaseOf('CHALLENGE_ADJUSTMENT_DEBIT'), 'a')).toBe('fix:a');
    expect(transactionRef(phaseOf('RECTIFICATION_SPENT'), 'a')).toBe('fix:a');
    expect(transactionRef(phaseOf('COINS_REVERSAL'), 'a')).toBe('undo:a');
    expect(transactionRef(phaseOf('CHARGE_RESTORED'), 'a')).toBe('undo:a');
    expect(isOrderRef('undo:a')).toBe(false);
  });

  it('puts the bonus of a challenge in the closure of its attempt, next to its credit', () => {
    expect(phaseOf('CHALLENGE_BONUS_CREDIT')).toBe('attempt');

    const entries: Entry[] = [
      { id: 'bonus', ref: transactionRef(phaseOf('CHALLENGE_BONUS_CREDIT'), 'A'), rank: 1 },
      { id: 'credit', ref: transactionRef(phaseOf('CHALLENGE_CREDIT'), 'a'), rank: 1 },
    ];
    expect(ids(joinTransactions(entries, keys))).toEqual([['bonus', 'credit']]);
  });

  it('joins nothing without a phase or a reference', () => {
    expect(transactionRef(phaseOf('INITIAL_CREDIT'), 'a')).toBeNull();
    expect(transactionRef(phaseOf('CHALLENGE_CREDIT'), null)).toBeNull();
  });

  it('keeps the prize of the map chest out of any order: it goes alone, by attempt', () => {
    expect(phaseOf('CHEST_REWARD_CREDIT')).toBeUndefined();
    expect(transactionRef(phaseOf('CHEST_REWARD_CREDIT'), 'attempt-1')).toBeNull();
    expect(orderOrigin('order:o-1', ['DIRECT_PURCHASE_DEBIT', 'CHEST_REWARD_CREDIT'])).toBe(
      'purchase',
    );
  });

  it('names the order of a store chest by its coins prize, even without Mercado', () => {
    expect(transactionRef(phaseOf('CHEST_COIN_PRIZE_CREDIT'), 'O-1')).toBe('order:o-1');
    expect(orderOrigin('order:o-1', ['DIRECT_PURCHASE_DEBIT', 'CHEST_COIN_PRIZE_CREDIT'])).toBe(
      'chest',
    );
  });

  it('names the order of a losing bid that pays, as an auction', () => {
    expect(phaseOf('AUCTION_LOSING_BID_DEBIT')).toBe('order');
    expect(orderOrigin('order:o-1', ['AUCTION_LOSING_BID_DEBIT'])).toBe('auction');
  });

  it('leaves the manual adjustments without a phase', () => {
    expect(phaseOf('MANUAL_GRANT_CREDIT')).toBeUndefined();
    expect(phaseOf('MANUAL_GRANT_DEBIT')).toBeUndefined();
  });
});

describe('partRank', () => {
  it('orders the XP, the coins (the debit before a chest prize), the lives and the items', () => {
    const ranks = [
      partRank('xp'),
      partRank('coins', 'DIRECT_PURCHASE_DEBIT'),
      partRank('coins', 'CHEST_COIN_PRIZE_CREDIT'),
      partRank('lives'),
      partRank('items'),
    ];
    expect([...ranks].sort((a, b) => a - b)).toEqual(ranks);
    expect(new Set(ranks).size).toBe(ranks.length);
  });

  it('puts a bonus right after what the challenge gave of its resource, before the rest', () => {
    const ranks = [
      partRank('xp', 'XP'),
      partRank('xp', XP_BONUS_KIND),
      partRank('coins', 'CHALLENGE_CREDIT'),
      partRank('coins', 'CHALLENGE_BONUS_CREDIT'),
      partRank('lives', 'CHALLENGE_DEDUCT'),
    ];
    expect([...ranks].sort((a, b) => a - b)).toEqual(ranks);
    expect(new Set(ranks).size).toBe(ranks.length);
  });
});

describe('isBonusPart', () => {
  it('tells the daily goal or streak bonus of a challenge, coins or XP', () => {
    expect(isBonusPart('CHALLENGE_BONUS_CREDIT')).toBe(true);
    expect(isBonusPart(XP_BONUS_KIND)).toBe(true);
    expect(isBonusPart('CHALLENGE_CREDIT')).toBe(false);
    expect(isBonusPart('XP')).toBe(false);
    expect(isBonusPart(undefined)).toBe(false);
  });
});

describe('mergeParts', () => {
  it('adds up the parts of the same thing and keeps apart those it cannot add', () => {
    const parts = [
      { id: 'a', amount: 1 as number | null },
      { id: 'a', amount: 2 as number | null },
      { id: 'b', amount: 1 as number | null },
      { id: 'b', amount: null },
    ];
    const merged = mergeParts(
      parts,
      (x, y) => x.id === y.id,
      (x, y) =>
        x.amount === null || y.amount === null ? null : { ...x, amount: x.amount + y.amount },
    );
    expect(merged).toEqual([
      { id: 'a', amount: 3 },
      { id: 'b', amount: 1 },
      { id: 'b', amount: null },
    ]);
  });
});
