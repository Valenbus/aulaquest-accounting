import { describe, expect, it } from 'vitest';

import {
  coinsBalanceAfter,
  economyWindow,
  joinStaffTransactions,
  matchingStudentIds,
  MOVEMENT_FILTERS,
  periodDays,
  applyFilter,
  chipOf,
  periodSalesWindow,
  toStaffMovements,
  withAccountLegajos,
  withoutIds,
  type BackendStaffMovement,
  type StaffMovement,
  type StaffStudent,
} from './staff-economy';

const coinsRow = (
  over: Partial<NonNullable<BackendStaffMovement['coins']>>,
  transactionRef: string | null = null,
): BackendStaffMovement => ({
  resource: 'COINS',
  studentId: 's1',
  coins: {
    id: 'c1',
    amount: 150,
    balanceAfter: 1180,
    movementType: 'CHALLENGE_CREDIT',
    sourceReferenceId: 'attempt-1',
    description: 'Coin hold 3cd62bbc confirmed',
    createdDatetime: '2026-10-08T21:47:00Z',
    reversionOfId: null,
    reversedByEntryId: null,
    ...over,
  },
  lives: null,
  item: null,
  requestedByRole: null,
  transactionRef,
});

describe('toStaffMovements', () => {
  it('names the game room buy-in and payout instead of an unknown coins movement', () => {
    const [entry, payout] = toStaffMovements([
      coinsRow({ id: 'b1', movementType: 'CASINO_BUY_IN_DEBIT', amount: -100 }),
      coinsRow({ id: 'p1', movementType: 'CASINO_PAYOUT_CREDIT', amount: 110 }),
    ]);
    expect(entry.titleKey).toBe('accounting.movements.kinds.coins.CASINO_BUY_IN_DEBIT');
    expect(payout.titleKey).toBe('accounting.movements.kinds.coins.CASINO_PAYOUT_CREDIT');
    expect([entry.chip.label, payout.chip.label]).toEqual(['casino', 'casino']);
  });

  it('names one game room session when its buy-in and payout join into a row', () => {
    const rows = toStaffMovements([
      coinsRow({ id: 'b1', movementType: 'CASINO_BUY_IN_DEBIT', amount: -100 }, 'order:s-1'),
      coinsRow({ id: 'p1', movementType: 'CASINO_PAYOUT_CREDIT', amount: 110 }, 'order:s-1'),
    ]);
    const [session] = joinStaffTransactions(rows);
    expect(session.titleKey).toBe('accounting.movements.kinds.coins.CASINO_SESSION');
  });

  it('reads a challenge credit without its internal free text', () => {
    const [row] = toStaffMovements([coinsRow({})]);
    expect(row).toMatchObject({
      id: 'coins-c1',
      amount: 150,
      after: 1180,
      attemptId: 'attempt-1',
      outcome: 'approved',
      orderRef: null,
      reason: null,
    });
    expect(row.chip.label).toBe('challenge');
  });

  it('reads the bonus of a challenge as an approved challenge linked to its attempt', () => {
    const [row] = toStaffMovements([
      coinsRow({ id: 'b1', movementType: 'CHALLENGE_BONUS_CREDIT', amount: 30 }),
    ]);
    expect(row).toMatchObject({
      titleKey: 'accounting.movements.kinds.coins.CHALLENGE_BONUS_CREDIT',
      amount: 30,
      attemptId: 'attempt-1',
      outcome: 'approved',
      orderRef: null,
    });
    expect(row.chip.label).toBe('challenge');
  });

  it('keeps an attempt that is all bonus as an approved challenge in its own row', () => {
    const bonus = coinsRow(
      { id: 'b1', movementType: 'CHALLENGE_BONUS_CREDIT', amount: 30 },
      'attempt:attempt-1',
    );
    const [row] = joinStaffTransactions(toStaffMovements([bonus]));
    expect(row).toMatchObject({ attemptId: 'attempt-1', outcome: 'approved' });
    expect(row.chip.label).toBe('challenge');
  });

  it('brings the bonus of a challenge with the "Desafíos" filter', () => {
    expect(MOVEMENT_FILTERS.challenge.movement_type).toContain('CHALLENGE_BONUS_CREDIT');
  });

  it('shows the reason and the requester only in a reversal, and links both ends', () => {
    const reversal = {
      ...coinsRow({
        movementType: 'COINS_REVERSAL',
        description: ' Entrega duplicada ',
        reversionOfId: 'c0',
      }),
      requestedByRole: 'PROFESSOR',
    };
    const [row] = toStaffMovements([reversal]);
    expect(row).toMatchObject({
      reason: 'Entrega duplicada',
      requestedByRole: 'PROFESSOR',
      reverts: 'coins-c0',
      reversedBy: null,
    });
    expect(row.chip).toEqual({ label: 'reversal', tone: 'neutral' });
  });

  it('shows the concept and the author of a manual adjustment, never its grant id', () => {
    const manual = {
      ...coinsRow({
        amount: -10,
        movementType: 'MANUAL_GRANT_DEBIT',
        sourceReferenceId: 'grant-1',
        description: 'Corrección de una acreditación',
      }),
      requestedByRole: 'PROFESSOR',
      requestedBy: 'p-1',
    };
    const [row] = toStaffMovements([manual]);
    expect(row).toMatchObject({
      amount: -10,
      reason: 'Corrección de una acreditación',
      requestedByRole: 'PROFESSOR',
      requestedBy: 'p-1',
      attemptId: null,
      orderRef: null,
    });
    expect(row.chip.label).toBe('manual');
  });

  it('never names the author of a movement that is not a manual adjustment', () => {
    const [row] = toStaffMovements([{ ...coinsRow({}), requestedBy: 'p-1' }]);
    expect(row.requestedBy).toBeNull();
  });

  it('keeps the order only of a direct purchase, the one Mercado can name', () => {
    const [direct, auction] = toStaffMovements([
      coinsRow({ movementType: 'DIRECT_PURCHASE_DEBIT', sourceReferenceId: 'order-1' }),
      coinsRow({ id: 'c2', movementType: 'AUCTION_WIN_DEBIT', sourceReferenceId: 'order-2' }),
    ]);
    expect(direct).toMatchObject({ orderRef: 'order-1', attemptId: null });
    expect(auction).toMatchObject({ orderRef: null, attemptId: null });
  });

  it('marks a reversed movement and survives a type the front does not know yet', () => {
    const unknown = coinsRow({ reversedByEntryId: 'c9' });
    (unknown.coins as unknown as { movementType: string }).movementType = 'BRAND_NEW';
    const [row] = toStaffMovements([unknown]);
    expect(row.reversedBy).toBe('coins-c9');
    expect(row.titleKey).toBe('accounting.movements.kinds.otherCoins');
    expect(row.chip.label).toBe('coins');
  });

  it('reads an item movement with its signed amount, its sprite, its charges and the attempt', () => {
    const [row] = toStaffMovements([
      {
        resource: 'ITEMS',
        studentId: 's1',
        coins: null,
        lives: null,
        requestedByRole: null,
        item: {
          id: 'i1',
          itemInstanceId: 'x',
          itemName: 'Escudo',
          itemType: 'SHIELD',
          movementType: 'RESOLVED',
          remainingUsesAfter: 0,
          maxCharges: 2,
          challengeId: 'attempt-9',
          orderId: 'o',
          createdDatetime: '2026-10-12T13:15:00Z',
        },
      },
    ]);
    expect(row).toMatchObject({
      amount: -1,
      item: { unit: 'use', art: { kind: 'shield' } },
      itemName: 'Escudo',
      attemptId: 'attempt-9',
      charges: { left: 0, max: 2 },
      titleKey: 'accounting.staffEconomy.itemTitle.RESOLVED',
    });
  });

  it('drops a row without the entry of its resource', () => {
    expect(toStaffMovements([{ ...coinsRow({}), coins: null }])).toEqual([]);
  });
});

describe('withoutIds', () => {
  const id = '3cd62bbc-1f2a-4b3c-8d4e-5f6a7b8c9d0e';

  it('keeps a text with no id as it is', () => {
    expect(withoutIds(' Entrega duplicada ')).toBe('Entrega duplicada');
  });

  it('takes the id out of a text and keeps the rest', () => {
    expect(withoutIds(`Entrega ${id.toUpperCase()} duplicada`)).toBe('Entrega … duplicada');
    expect(withoutIds('hold 3cd62bbc1f2a4b3c8d4e5f6a7b8c9d0e')).toBe('hold …');
  });

  it('reads as missing when only an id is left, or nothing', () => {
    expect(withoutIds(id)).toBeNull();
    expect(withoutIds(`${id}: ${id}`)).toBeNull();
    expect(withoutIds('  ')).toBeNull();
    expect(withoutIds(null)).toBeNull();
  });

  it('does not take a file number or a date for an id', () => {
    expect(withoutIds('45678')).toBe('45678');
    expect(withoutIds('Revertido el 2026-10-08')).toBe('Revertido el 2026-10-08');
  });
});

describe('matchingStudentIds', () => {
  const roster = [
    { userId: 'a', name: 'José Pérez', studentNumber: '45678' },
    { userId: 'b', name: 'Ana Gómez', studentNumber: null },
  ];

  it('does not filter without a term', () => {
    expect(matchingStudentIds(roster, '  ')).toBeUndefined();
  });

  it('finds by name ignoring accents, and by legajo', () => {
    expect(matchingStudentIds(roster, 'perez')).toEqual(['a']);
    expect(matchingStudentIds(roster, '456')).toEqual(['a']);
    expect(matchingStudentIds(roster, ' 45678 ')).toEqual(['a']);
    expect(matchingStudentIds(roster, 'nadie')).toEqual([]);
    // A student without a legajo is found by name only.
    expect(matchingStudentIds(roster, 'gomez')).toEqual(['b']);
    expect(matchingStudentIds(roster, '999')).toEqual([]);
  });

  it('searches by the legajo of the account once Users gave it, over the one of the enrollment', () => {
    const withLegajos = withAccountLegajos(roster, new Map([['b', '123456']]));

    expect(withLegajos).toEqual([
      { userId: 'a', name: 'José Pérez', studentNumber: '45678' },
      { userId: 'b', name: 'Ana Gómez', studentNumber: '123456' },
    ]);
    expect(matchingStudentIds(withLegajos, '1234')).toEqual(['b']);
  });

  it('asks for 75 students at most, so the URL fits the line the gateway takes', () => {
    const roster = (count: number): StaffStudent[] =>
      Array.from({ length: count }, (_, i) => ({
        userId: `u${i}`,
        name: 'Ana',
        studentNumber: null,
      }));
    expect(matchingStudentIds(roster(150), 'ana')).toHaveLength(75);
    expect(matchingStudentIds(roster(76), 'ana')).toHaveLength(75);
    expect(matchingStudentIds(roster(75), 'ana')).toHaveLength(75);
  });
});

describe('economyWindow', () => {
  it('includes both days: "to" is the start of the next one', () => {
    expect(economyWindow('2026-10-01', '2026-10-31')).toEqual({
      from: '2026-10-01T00:00:00-03:00',
      to: '2026-11-01T00:00:00-03:00',
    });
  });

  it('leaves an unset or partial day open and rejects an inverted range', () => {
    expect(economyWindow('', '')).toEqual({});
    expect(economyWindow('0002-01-01', '')).toEqual({});
    expect(economyWindow('2026-10-02', '2026-10-01')).toBeNull();
  });
});

describe('periodDays', () => {
  // A Wednesday in Argentina.
  const now = new Date('2026-10-14T15:00:00Z');

  it('starts the month on the 1st and the week on Monday', () => {
    expect(periodDays('month', now)).toEqual({ from: '2026-10-01', to: '2026-10-14' });
    expect(periodDays('week', now)).toEqual({ from: '2026-10-12', to: '2026-10-14' });
  });

  it('counts a Sunday in the week that started the Monday before', () => {
    expect(periodDays('week', new Date('2026-10-18T15:00:00Z')).from).toBe('2026-10-12');
  });

  it('still counts the previous day in Argentina when it is past midnight in UTC', () => {
    expect(periodDays('month', new Date('2026-11-01T01:00:00Z'))).toEqual({
      from: '2026-10-01',
      to: '2026-10-31',
    });
  });

  it('leaves the whole course open', () => {
    expect(periodDays('course', now)).toEqual({ from: '', to: '' });
  });

  describe('today and the last days', () => {
    // A Friday afternoon in Argentina.
    const friday = new Date('2026-11-06T15:00:00-03:00');

    it('takes today alone', () => {
      expect(periodDays('today', friday)).toEqual({ from: '2026-11-06', to: '2026-11-06' });
    });

    it('counts today as one of the last 7 and the last 30 days', () => {
      expect(periodDays('days7', friday)).toEqual({ from: '2026-10-31', to: '2026-11-06' });
      expect(periodDays('days30', friday)).toEqual({ from: '2026-10-08', to: '2026-11-06' });
    });

    it('goes back across the end of a month and of a year', () => {
      expect(periodDays('days7', new Date('2026-03-02T12:00:00-03:00'))).toEqual({
        from: '2026-02-24',
        to: '2026-03-02',
      });
      expect(periodDays('days30', new Date('2027-01-10T12:00:00-03:00'))).toEqual({
        from: '2026-12-12',
        to: '2027-01-10',
      });
    });

    it('keeps the day of Argentina at 23:30, when UTC is already on the next one', () => {
      const lateNight = new Date('2026-11-06T23:30:00-03:00');
      expect(lateNight.toISOString().slice(0, 10)).toBe('2026-11-07');
      expect(periodDays('today', lateNight)).toEqual({ from: '2026-11-06', to: '2026-11-06' });
      expect(periodDays('days7', lateNight)).toEqual({ from: '2026-10-31', to: '2026-11-06' });
    });
  });
});

describe('periodSalesWindow', () => {
  it('covers the days of the period, a day wider each way', () => {
    expect(periodSalesWindow('2026-10-10', '2026-10-12')).toEqual({
      from: '2026-10-09',
      to: '2026-10-13',
    });
    // Across a month and a year.
    expect(periodSalesWindow('2026-01-01', '2026-12-31')).toEqual({
      from: '2025-12-31',
      to: '2027-01-01',
    });
  });

  it('leaves out a day the period does not set: the whole course reads every sale', () => {
    expect(periodSalesWindow('', '2026-10-12')).toEqual({ to: '2026-10-13' });
    expect(periodSalesWindow('', '')).toEqual({});
  });
});

describe('joinStaffTransactions', () => {
  const itemRow = (id: string, order: string, studentId = 's1'): BackendStaffMovement => ({
    resource: 'ITEMS',
    studentId,
    coins: null,
    lives: null,
    requestedByRole: null,
    transactionRef: `order:${order.toLowerCase()}`,
    item: {
      id,
      itemInstanceId: `x-${id}`,
      itemName: 'Escudo',
      itemType: 'SHIELD',
      movementType: 'ACQUIRED',
      remainingUsesAfter: 2,
      maxCharges: 2,
      challengeId: null,
      orderId: order,
      createdDatetime: '2026-10-08T21:47:01Z',
    },
  });
  const debit = coinsRow(
    { movementType: 'DIRECT_PURCHASE_DEBIT', amount: -50, sourceReferenceId: 'ORDER-1' },
    'order:order-1',
  );

  it('shows a purchase and the units it gave as one row, headed by the debit', () => {
    const rows = joinStaffTransactions(
      toStaffMovements([itemRow('i1', 'order-1'), debit, itemRow('i2', 'order-1')]),
    );
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ id: 'coins-c1', amount: -50, chip: { label: 'purchase' } });
    expect(rows[0].legs?.map(leg => [leg.resource, leg.itemName, leg.amount])).toEqual([
      ['items', 'Escudo', 2],
    ]);
  });

  it('joins a won auction too, and a life bought with its coins', () => {
    const auction = coinsRow(
      { movementType: 'AUCTION_WIN_DEBIT', amount: -80, sourceReferenceId: 'o-2' },
      'order:o-2',
    );
    const lifeRow: BackendStaffMovement = {
      resource: 'LIVES',
      studentId: 's1',
      coins: null,
      item: null,
      requestedByRole: null,
      transactionRef: 'order:o-3',
      lives: {
        id: 'l1',
        quantity: 1,
        livesAfter: 3,
        movementType: 'LIFE_PURCHASE_CREDIT',
        sourceReferenceId: 'o-3',
        description: null,
        createdDatetime: '2026-10-08T21:47:00Z',
        reversionOfId: null,
        reversedByEntryId: null,
      },
    };
    const lifeDebit = coinsRow(
      { id: 'c3', movementType: 'DIRECT_PURCHASE_DEBIT', amount: -30, sourceReferenceId: 'o-3' },
      'order:o-3',
    );
    const rows = joinStaffTransactions(
      toStaffMovements([auction, itemRow('i1', 'o-2'), lifeDebit, lifeRow]),
    );
    expect(rows.map(row => [row.id, row.legs?.map(leg => leg.resource)])).toEqual([
      ['coins-c1', ['items']],
      ['coins-c3', ['lives']],
    ]);
  });

  it('keeps an item whose debit is on another page, or of another student, as its own row', () => {
    const rows = joinStaffTransactions(
      toStaffMovements([debit, itemRow('i1', 'order-1', 's2'), itemRow('i2', 'o-9')]),
    );
    expect(rows.map(row => row.id)).toEqual(['coins-c1', 'items-i1', 'items-i2']);
  });

  // The prize of the chest minigame of the map, by attempt: Accounting joins it with nothing.
  const mapChest = coinsRow({
    id: 'c2',
    movementType: 'CHEST_REWARD_CREDIT',
    amount: 30,
    sourceReferenceId: 'attempt-9',
    createdDatetime: '2026-10-08T21:48:00Z',
  });

  it('leaves the prize of the map chest on its own row, under the chest chip', () => {
    const rows = joinStaffTransactions(toStaffMovements([mapChest, debit]));
    expect(rows.map(row => [row.id, row.legs?.length ?? 0])).toEqual([
      ['coins-c2', 0],
      ['coins-c1', 0],
    ]);
    expect(chipOf(rows[0], new Set()).label).toBe('chest');
  });

  it('joins a store chest with the coins it gave, under its debit, and calls it a chest', () => {
    const prize = coinsRow(
      {
        id: 'c7',
        movementType: 'CHEST_COIN_PRIZE_CREDIT',
        amount: 30,
        sourceReferenceId: 'ORDER-1',
        createdDatetime: '2026-10-08T21:48:00Z',
      },
      'order:order-1',
    );
    const rows = joinStaffTransactions(toStaffMovements([prize, debit]));
    expect(rows.map(row => [row.id, row.legs?.map(leg => leg.amount)])).toEqual([
      ['coins-c1', [30]],
    ]);
    // The prize says it is a chest even when Mercado's sales could not be read.
    expect(chipOf(rows[0], new Set()).label).toBe('chest');
  });

  it('names a losing bid that pays as an auction', () => {
    const [bid] = toStaffMovements([
      coinsRow({ movementType: 'AUCTION_LOSING_BID_DEBIT', amount: -20 }, 'order:o-5'),
    ]);
    expect(bid.chip.label).toBe('auction');
    expect(bid.titleKey).toBe('accounting.movements.kinds.coins.AUCTION_LOSING_BID_DEBIT');
  });

  it('joins by the transaction_ref of Accounting, not by the reference of each entry', () => {
    const rows = joinStaffTransactions(
      toStaffMovements([
        coinsRow({ id: 'c5', sourceReferenceId: 'one' }, 'attempt:a-1'),
        coinsRow({ id: 'c6', sourceReferenceId: 'other', amount: 5 }, 'attempt:a-1'),
      ]),
    );
    // Two credits of the same transaction read as one, their amounts added.
    expect(rows.map(row => [row.id, row.amount])).toEqual([['coins-c5', 155]]);
  });

  it('keeps each rectification of an attempt apart by its revision, whatever the time', () => {
    const fix = (id: string, ref: string, at: string): BackendStaffMovement =>
      coinsRow(
        { id, movementType: 'CHALLENGE_ADJUSTMENT_CREDIT', amount: 10, createdDatetime: at },
        ref,
      );
    const rows = joinStaffTransactions(
      toStaffMovements([
        fix('r2', 'fix:a-1:2', '2026-10-08T22:00:00Z'),
        // The same revision an hour apart is still the same rectification.
        fix('r1b', 'fix:a-1:1', '2026-10-08T21:50:00Z'),
        fix('r1a', 'fix:a-1:1', '2026-10-08T20:50:00Z'),
      ]),
    );
    expect(rows.map(row => [row.id, row.amount])).toEqual([
      ['coins-r2', 10],
      ['coins-r1b', 20],
    ]);
  });

  it('works the reference out when a deploy without #481 does not send transaction_ref', () => {
    /** The row as an older Accounting sends it: no `transaction_ref` at all. */
    const legacy = ({ transactionRef: _ref, ...row }: BackendStaffMovement): BackendStaffMovement =>
      row;
    const rows = joinStaffTransactions(
      toStaffMovements([legacy(itemRow('i1', 'order-1')), legacy(debit)]),
    );
    expect(rows.map(row => [row.id, row.legs?.map(leg => leg.resource)])).toEqual([
      ['coins-c1', ['items']],
    ]);
  });

  it('tells two rectifications apart by time when the reference has no revision', () => {
    /** A rectification of attempt a-1 as an older Accounting sends it: no `transaction_ref`. */
    const fix = (id: string, at: string): BackendStaffMovement => {
      const { transactionRef: _ref, ...row } = coinsRow({
        id,
        movementType: 'CHALLENGE_ADJUSTMENT_CREDIT',
        sourceReferenceId: 'a-1',
        amount: 10,
        createdDatetime: at,
      });
      return row;
    };
    const rows = joinStaffTransactions(
      toStaffMovements([
        fix('second', '2026-10-08T22:00:00Z'),
        // An hour before: another rectification of the same attempt.
        fix('first-b', '2026-10-08T21:00:30Z'),
        fix('first-a', '2026-10-08T21:00:00Z'),
      ]),
    );
    expect(rows.map(row => [row.id, row.amount])).toEqual([
      ['coins-second', 10],
      ['coins-first-b', 20],
    ]);
  });

  it('reads the transaction_ref of Accounting in lower case', () => {
    const rows = joinStaffTransactions(
      toStaffMovements([{ ...itemRow('i1', 'order-1'), transactionRef: 'ORDER:ORDER-1' }, debit]),
    );
    expect(rows.map(row => row.id)).toEqual(['coins-c1']);
  });

  it('shows a movement without a transaction_ref as a row of its own', () => {
    const rows = joinStaffTransactions(
      toStaffMovements([
        coinsRow({ id: 'm1', sourceReferenceId: 'same' }),
        coinsRow({ id: 'm2', sourceReferenceId: 'same' }),
      ]),
    );
    expect(rows.map(row => row.id)).toEqual(['coins-m1', 'coins-m2']);
  });

  describe('applyFilter', () => {
    const rows = (): StaffMovement[] =>
      joinStaffTransactions(
        toStaffMovements([
          debit,
          itemRow('i1', 'order-1'),
          coinsRow(
            { id: 'c4', movementType: 'AUCTION_WIN_DEBIT', amount: -9, sourceReferenceId: 'o-4' },
            'order:o-4',
          ),
          itemRow('i4', 'o-4'),
          mapChest,
        ]),
      );

    it('shows under "Ítems" each order whole: the item and the coins it cost', () => {
      const shown = applyFilter(rows(), 'items', new Set());
      expect(
        shown.map(({ movement, amounts }) => [
          movement.chip.label,
          amounts.map(a => a.resource).sort(),
        ]),
      ).toEqual([
        ['purchase', ['coins', 'items']],
        ['auction', ['coins', 'items']],
      ]);
    });

    it('keeps the orders of the origin of the filter: a chest is not a purchase', () => {
      expect(applyFilter(rows(), 'purchase', new Set()).map(({ movement }) => movement.id)).toEqual(
        ['coins-c1'],
      );
      expect(applyFilter(rows(), 'purchase', new Set(['order-1']))).toEqual([]);
      expect(
        applyFilter(rows(), 'chest', new Set(['order-1'])).map(({ movement }) => movement.id),
      ).toEqual(['coins-c1', 'coins-c2']);
      // The prize of the map chest is a chest too, whatever Mercado says.
      expect(applyFilter(rows(), 'chest', new Set()).map(({ movement }) => movement.id)).toEqual([
        'coins-c2',
      ]);
      expect(applyFilter(rows(), 'auction', new Set()).map(({ movement }) => movement.id)).toEqual([
        'coins-c4',
      ]);
    });
  });
});

describe('coinsBalanceAfter', () => {
  const [coins] = toStaffMovements([coinsRow({ balanceAfter: 1180 })]);
  const [lives] = toStaffMovements([
    {
      resource: 'LIVES',
      studentId: 's1',
      coins: null,
      item: null,
      requestedByRole: null,
      lives: {
        id: 'l1',
        quantity: 1,
        livesAfter: 3,
        movementType: 'LIFE_PURCHASE_CREDIT',
        sourceReferenceId: 'o-3',
        description: null,
        createdDatetime: '2026-10-08T21:47:00Z',
        reversionOfId: null,
        reversedByEntryId: null,
      },
    },
  ]);
  const [item] = toStaffMovements([
    {
      resource: 'ITEMS',
      studentId: 's1',
      coins: null,
      lives: null,
      requestedByRole: null,
      item: {
        id: 'i1',
        itemInstanceId: 'x-1',
        itemName: 'Escudo',
        itemType: 'SHIELD',
        movementType: 'ACQUIRED',
        remainingUsesAfter: 1,
        maxCharges: 1,
        challengeId: null,
        orderId: 'order-1',
        createdDatetime: '2026-10-08T21:47:00Z',
      },
    },
  ]);

  it('takes the balance of a coins movement', () => {
    expect(coinsBalanceAfter(coins)).toBe(1180);
  });

  it('takes the balance of the coins part of a transaction, heading it or not', () => {
    expect(coinsBalanceAfter({ ...coins, legs: [item] })).toBe(1180);
    expect(coinsBalanceAfter({ ...item, legs: [coins] })).toBe(1180);
  });

  it('has no coins balance without a coins part', () => {
    expect(coinsBalanceAfter(lives)).toBeNull();
    expect(coinsBalanceAfter(item)).toBeNull();
    expect(coinsBalanceAfter({ ...item, legs: [lives] })).toBeNull();
  });
});
