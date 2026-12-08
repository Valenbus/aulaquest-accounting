import { describe, expect, it } from 'vitest';

import {
  applyFilter,
  joinStaffTransactions,
  toStaffMovements,
  type BackendStaffMovement,
  type FilteredMovement,
} from './staff-economy';
import {
  OPEN_AMOUNT_RANGE,
  amountRangeOf,
  amountRangeProblem,
  applyTypes,
  coinsAmountOf,
  coinsParams,
  needsSalesToFilter,
  parseAmountBound,
  typeParams,
} from './staff-filters';

/** A coins row; a direct purchase carries the reference of its order, as Accounting sends it. */
const coinsRow = (
  over: Partial<NonNullable<BackendStaffMovement['coins']>>,
): BackendStaffMovement => ({
  transactionRef:
    over.movementType === 'DIRECT_PURCHASE_DEBIT' ? `order:${over.sourceReferenceId}` : null,
  resource: 'COINS',
  studentId: 's1',
  coins: {
    id: 'c1',
    amount: 150,
    balanceAfter: 1180,
    movementType: 'CHALLENGE_CREDIT',
    sourceReferenceId: 'attempt-1',
    description: null,
    createdDatetime: '2026-10-08T21:47:00Z',
    reversionOfId: null,
    reversedByEntryId: null,
    ...over,
  },
  lives: null,
  item: null,
  requestedByRole: null,
});

const itemRow = (id: string, order: string): BackendStaffMovement => ({
  transactionRef: `order:${order}`,
  resource: 'ITEMS',
  studentId: 's1',
  coins: null,
  lives: null,
  requestedByRole: null,
  item: {
    id,
    itemInstanceId: `x-${id}`,
    itemName: 'Escudo',
    itemType: 'SHIELD',
    movementType: 'ACQUIRED',
    remainingUsesAfter: 1,
    maxCharges: 1,
    challengeId: null,
    orderId: order,
    createdDatetime: '2026-10-08T21:47:01Z',
  },
});

const lifeRow: BackendStaffMovement = {
  resource: 'LIVES',
  studentId: 's1',
  coins: null,
  item: null,
  requestedByRole: null,
  lives: {
    id: 'l1',
    quantity: -1,
    livesAfter: 2,
    movementType: 'CHALLENGE_DEDUCT',
    sourceReferenceId: 'attempt-9',
    description: null,
    createdDatetime: '2026-10-09T10:00:00Z',
    reversionOfId: null,
    reversedByEntryId: null,
  },
};

/** The transactions of some rows as the list shows them, with no "Tipo" filter. */
const listed = (rows: readonly BackendStaffMovement[]): FilteredMovement[] =>
  applyFilter(joinStaffTransactions(toStaffMovements(rows)), 'all', new Set());

const ids = (items: readonly FilteredMovement[]): string[] => items.map(item => item.movement.id);

describe('coinsAmountOf', () => {
  it('takes the signed coins of a transaction', () => {
    expect(listed([coinsRow({ amount: 150 })]).map(coinsAmountOf)).toEqual([150]);
  });

  it('takes the coins head of a purchase that gave an item', () => {
    const [purchase] = listed([
      coinsRow({ movementType: 'DIRECT_PURCHASE_DEBIT', amount: -50, sourceReferenceId: 'o-1' }),
      itemRow('i1', 'o-1'),
    ]);
    expect(purchase.movement.legs?.map(leg => leg.resource)).toEqual(['items']);
    expect(coinsAmountOf(purchase)).toBe(-50);
  });

  it('is null when the transaction moved no coins', () => {
    expect(listed([itemRow('i1', 'o-9'), lifeRow]).map(coinsAmountOf)).toEqual([null, null]);
  });
});

describe('typeParams', () => {
  it('asks nothing for every type, and one type alone without match', () => {
    expect(typeParams([])).toEqual({});
    expect(typeParams(['lives'])).toEqual({ resource: ['LIVES'] });
  });

  it('joins several with match=any, each value once', () => {
    expect(typeParams(['lives', 'purchase', 'chest'])).toEqual({
      resource: ['LIVES'],
      movement_type: ['DIRECT_PURCHASE_DEBIT', 'CHEST_COIN_PRIZE_CREDIT', 'CHEST_REWARD_CREDIT'],
      match: 'any',
    });
  });
});

describe('needsSalesToFilter', () => {
  it('is true only for a purchase against a chest', () => {
    expect(needsSalesToFilter(['purchase'])).toBe(true);
    expect(needsSalesToFilter(['chest', 'lives'])).toBe(true);
    expect(needsSalesToFilter(['purchase', 'chest'])).toBe(false);
    expect(needsSalesToFilter(['coins', 'chest'])).toBe(false);
    expect(needsSalesToFilter(['auction', 'lives'])).toBe(false);
  });
});

describe('applyTypes', () => {
  it('never lets a chest in through another type picked beside a purchase', () => {
    const transactions = joinStaffTransactions(
      toStaffMovements([
        coinsRow({ id: 'buy', movementType: 'DIRECT_PURCHASE_DEBIT', sourceReferenceId: 'o-1' }),
        coinsRow({ id: 'chest', movementType: 'DIRECT_PURCHASE_DEBIT', sourceReferenceId: 'o-2' }),
        lifeRow,
      ]),
    );

    expect(ids(applyTypes(transactions, ['purchase', 'lives'], new Set(['o-2']))).sort()).toEqual([
      'coins-buy',
      'lives-l1',
    ]);
  });
});

describe('coinsParams', () => {
  it('sends only what is set, a 0 included', () => {
    expect(coinsParams('all', OPEN_AMOUNT_RANGE)).toEqual({});
    expect(coinsParams('debit', { min: 0, max: 50 })).toEqual({
      direction: 'debit',
      min_amount: 0,
      max_amount: 50,
    });
  });

  it('caps a bound at the most Accounting takes, instead of asking for a 400', () => {
    expect(coinsParams('all', { min: 99_999_999_999, max: null })).toEqual({
      min_amount: 9_999_999_999.99,
    });
  });
});

describe('parseAmountBound', () => {
  it('reads an empty field as an open side', () => {
    expect(parseAmountBound('')).toBeNull();
    expect(parseAmountBound('   ')).toBeNull();
  });

  it('takes whole numbers and rejects decimals, text and negatives', () => {
    expect(parseAmountBound('0')).toBe(0);
    expect(parseAmountBound(' 120 ')).toBe(120);
    expect(parseAmountBound('12.5')).toBeUndefined();
    expect(parseAmountBound('12,5')).toBeUndefined();
    expect(parseAmountBound('-3')).toBeUndefined();
    expect(parseAmountBound('abc')).toBeUndefined();
    expect(parseAmountBound('1.000,5')).toBeUndefined();
    expect(parseAmountBound('1e3')).toBeUndefined();
  });
});

describe('amountRangeProblem', () => {
  it('has none for an open or ordered range', () => {
    expect(amountRangeProblem('', '')).toBeNull();
    expect(amountRangeProblem('10', '')).toBeNull();
    expect(amountRangeProblem('10', '10')).toBeNull();
  });

  it('says when a bound is not a number of 0 or more', () => {
    expect(amountRangeProblem('-1', '')).toBe('invalid');
    expect(amountRangeProblem('', 'abc')).toBe('invalid');
  });

  it('says when the minimum is over the maximum', () => {
    expect(amountRangeProblem('50', '10')).toBe('order');
  });
});

describe('amountRangeOf', () => {
  it('parses both bounds, and stays open while they have a problem', () => {
    expect(amountRangeOf('10', '')).toEqual({ min: 10, max: null });
    expect(amountRangeOf('50', '10')).toEqual(OPEN_AMOUNT_RANGE);
    expect(amountRangeOf('x', '10')).toEqual(OPEN_AMOUNT_RANGE);
  });
});
