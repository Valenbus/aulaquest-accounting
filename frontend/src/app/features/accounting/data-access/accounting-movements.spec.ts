import { registerLocaleData } from '@angular/common';
import localeEsAr from '@angular/common/locales/es-AR';
import { TestBed } from '@angular/core/testing';
import { beforeAll, describe, expect, it, vi } from 'vitest';

import {
  DEFAULT_SYSTEM_SETTINGS,
  SystemSettingsService,
} from '../../../core/config/system-settings';
import { createSystemSettingsStub } from '../../../core/config/system-settings/system-settings.testing';
import { RegionalFormatService } from '../../../core/format';
import type {
  BackendCoinsMovement,
  BackendLivesMovement,
} from './accounting-http/backend-accounting.dto';
import {
  coinsBalanceOf,
  customWindow,
  filterMovements,
  groupMovementsByDay,
  hasChallengeMovements,
  isMovementPeriod,
  isMovementResourceFilter,
  isUnchanged,
  joinWalletTransactions,
  itemsToWalletMovements,
  mergeMovements,
  periodMonths,
  netXp,
  periodStart,
  toWalletMovements,
  xpMovementKind,
} from './accounting-movements';
import type { WalletMovement } from './accounting-movements';
import type { BackendXpMovement } from './roadmap-http/roadmap-xp-api.service';
import { SPANISH_DAYS, translateEs } from './accounting.fixtures';
import type { ItemLedgerEntry } from './item-ledger';

const coin = (
  id: string,
  amount: number,
  at: string,
  description: string | null = null,
  type?: BackendCoinsMovement['movementType'],
): BackendCoinsMovement => ({
  id,
  amount,
  balanceAfter: 0,
  movementType: type ?? (amount >= 0 ? 'CHALLENGE_CREDIT' : 'DIRECT_PURCHASE_DEBIT'),
  sourceReferenceId: null,
  description,
  createdDatetime: at,
  reversionOfId: null,
  reversedByEntryId: null,
});

const life = (id: string, quantity: number, at: string): BackendLivesMovement => ({
  id,
  quantity,
  livesAfter: 0,
  movementType: 'CHALLENGE_DEDUCT',
  sourceReferenceId: null,
  description: null,
  createdDatetime: at,
  reversionOfId: null,
  reversedByEntryId: null,
});

/** The real formatter over stubbed system settings: SYS-02 is `timeZone`. */
const formatIn = (timeZone: string): RegionalFormatService => {
  TestBed.resetTestingModule();
  TestBed.configureTestingModule({
    providers: [
      {
        provide: SystemSettingsService,
        useValue: createSystemSettingsStub({
          ...DEFAULT_SYSTEM_SETTINGS,
          timeZone,
        }),
      },
    ],
  });
  return TestBed.inject(RegionalFormatService);
};

/** Zone of the machine running the specs, so local-time fixtures keep their day. */
const BROWSER_ZONE = Intl.DateTimeFormat().resolvedOptions().timeZone;

beforeAll(() => registerLocaleData(localeEsAr, 'es-AR'));

const xpMovement = (
  xp: number,
  at: string,
  overrides: Partial<BackendXpMovement> = {},
): BackendXpMovement => ({
  idAttempt: 'a-1',
  challengeId: 'ch-1',
  nodeId: 'n-1',
  sectionId: 's-1',
  roadmapId: 'r-1',
  xp,
  countedInCourse: true,
  resultRevision: 1,
  previousResultRevision: null,
  postPassRepeat: false,
  status: 'APPROVED',
  attemptNumber: 1,
  score: null,
  maxScore: null,
  requiredMinimumsMet: null,
  recordedAt: at,
  ...overrides,
});

describe('accounting movements', () => {
  const movements = toWalletMovements(
    [
      coin('a', 20, '2026-10-07T10:00:00', 'Quiz: queries'),
      coin('b', -500, '2026-10-05T18:00:00', 'Poción'),
    ],
    [life('c', -1, '2026-10-06T09:00:00')],
    translateEs,
  );

  it('merges both ledgers newest first', () => {
    expect(movements.map(m => m.id)).toEqual(['coins-a', 'lives-c', 'coins-b']);
  });

  it('names each movement from its kind, never from the backend description', () => {
    const [purchase] = toWalletMovements(
      [coin('p', -150, '2026-10-07T10:00:00', 'Coin hold 3cd62bbc-fd1f-4ab9-abdd confirmed')],
      [],
      translateEs,
    );

    expect(purchase.title).toBe('Compra en la tienda');
    expect(movements[0].title).toBe('Desafío resuelto');
    expect(movements[1].title).toBe('Vida perdida en un desafío');
  });

  it('names a manual adjustment and keeps its concept for the student, without ids', () => {
    const [debit, credit, challenge] = toWalletMovements(
      [
        coin(
          'm2',
          -10,
          '2026-10-07T12:00:00',
          'Corrección de una acreditación',
          'MANUAL_GRANT_DEBIT',
        ),
        coin(
          'm1',
          5,
          '2026-10-07T11:00:00',
          'Premio 3cd62bbc-fd1f-4ab9-abdd-0123456789ab',
          'MANUAL_GRANT_CREDIT',
        ),
        coin('c1', 20, '2026-10-07T10:00:00', 'Coin hold confirmed'),
      ],
      [],
      translateEs,
    );

    expect(debit.title).toBe('Descuento manual');
    expect(debit.note).toBe('Corrección de una acreditación');
    expect(credit.title).toBe('Acreditación manual');
    expect(credit.note).toBe('Premio …');
    expect(challenge.note).toBeNull();
  });

  it('keeps the Mercado order of purchases and won auctions only', () => {
    const [purchase, auction, credit] = toWalletMovements(
      [
        { ...coin('p', -150, '2026-10-07T10:00:00'), sourceReferenceId: 'order-1' },
        {
          ...coin('a', -90, '2026-10-06T10:00:00', null, 'AUCTION_WIN_DEBIT'),
          sourceReferenceId: 'order-2',
        },
        { ...coin('c', 20, '2026-10-05T10:00:00'), sourceReferenceId: 'challenge-1' },
      ],
      [{ ...life('l', 1, '2026-10-04T10:00:00'), sourceReferenceId: 'order-3' }],
      translateEs,
    );

    expect(purchase.orderId).toBe('order-1');
    expect(auction.orderId).toBe('order-2');
    expect(credit.orderId).toBeNull();
    expect(movements.find(m => m.resource === 'lives')?.orderId).toBeNull();
  });

  it('filters by resource and accent-insensitive query on the title', () => {
    expect(filterMovements(movements, 'lives', '')).toHaveLength(1);
    expect(filterMovements(movements, 'all', 'compra')).toHaveLength(1);
    expect(filterMovements(movements, 'all', 'DESAFIO')).toHaveLength(2);
  });

  it('groups by day naming yesterday', () => {
    const groups = groupMovementsByDay(
      movements,
      SPANISH_DAYS,
      formatIn(BROWSER_ZONE),
      new Date('2026-10-08T12:00:00'),
    );
    expect(groups).toHaveLength(3);
    expect(groups[0].label).toBe('Ayer');
  });

  it('groups by the SYS-02 day, whatever the browser zone is', () => {
    const rows = toWalletMovements(
      [coin('late', 10, '2026-10-20T12:00:00Z'), coin('early', 10, '2026-10-20T00:30:00Z')],
      [],
      translateEs,
    );

    const groups = groupMovementsByDay(
      rows,
      SPANISH_DAYS,
      formatIn('America/Argentina/Buenos_Aires'),
      new Date('2026-10-25T12:00:00Z'),
    );

    // 00:30 UTC is still the 19th in Buenos Aires: two groups, not one.
    expect(groups.map(group => group.key)).toEqual(['2026-10-20', '2026-10-19']);
    expect(groups.map(group => group.movements.map(row => row.id))).toEqual([
      ['coins-late'],
      ['coins-early'],
    ]);
    expect(groups.map(group => group.label)).toEqual(['20/10/2026', '19/10/2026']);
  });

  it('names today and yesterday by the SYS-02 day, not the browser one', () => {
    const rows = toWalletMovements(
      [coin('today', 10, '2026-10-20T12:00:00Z'), coin('yesterday', 10, '2026-10-20T00:30:00Z')],
      [],
      translateEs,
    );

    // 01:00 UTC on the 21st is still the 20th (22:00) in Buenos Aires.
    const groups = groupMovementsByDay(
      rows,
      SPANISH_DAYS,
      formatIn('America/Argentina/Buenos_Aires'),
      new Date('2026-10-21T01:00:00Z'),
    );

    expect(groups.map(group => group.label)).toEqual(['Hoy', 'Ayer']);
  });

  it('finds yesterday across a daylight saving change without subtracting 24 hours', () => {
    // Madrid went back to winter time on 2026-10-25: that day has 25 hours.
    const rows = toWalletMovements(
      [
        coin('now', 10, '2026-10-26T08:00:00Z'),
        coin('yesterday', 10, '2026-10-25T00:30:00Z'),
        coin('before', 10, '2026-10-24T12:00:00Z'),
      ],
      [],
      translateEs,
    );

    const groups = groupMovementsByDay(
      rows,
      SPANISH_DAYS,
      formatIn('Europe/Madrid'),
      new Date('2026-10-26T09:00:00Z'),
    );

    expect(groups.map(group => group.label)).toEqual(['Hoy', 'Ayer', '24/10/2026']);
  });
});

describe('challenge title of a movement', () => {
  const at = '2026-10-07T10:00:00';
  const attempt = 'AAAA-1111';
  const titles = new Map([['aaaa-1111', 'Quiz de SQL']]);
  const credit = { ...coin('c', 20, at), sourceReferenceId: attempt };
  const deduct = { ...life('d', -1, at), sourceReferenceId: attempt };

  it('adds the title to a challenge credit and to a life lost or recovered', () => {
    const [lost, recovered] = toWalletMovements(
      [],
      [deduct, { ...deduct, id: 'r', movementType: 'CHALLENGE_RECOVERY_CREDIT', quantity: 1 }],
      translateEs,
      titles,
    );
    const [solved] = toWalletMovements([credit], [], translateEs, titles);

    expect(solved.title).toBe('Desafío resuelto - Quiz de SQL');
    expect(lost.title).toBe('Vida perdida - Quiz de SQL');
    expect(recovered.title).toBe('Vida recuperada - Quiz de SQL');
  });

  it('keeps the name of the kind, and never the id, when no title is known', () => {
    const [unknown] = toWalletMovements([credit], [], translateEs, new Map());
    const [noReference] = toWalletMovements(
      [{ ...credit, sourceReferenceId: null }],
      [],
      translateEs,
      titles,
    );
    const [withoutMap] = toWalletMovements([credit], [], translateEs);

    expect(unknown.title).toBe('Desafío resuelto');
    expect(noReference.title).toBe('Desafío resuelto');
    expect(withoutMap.title).toBe('Desafío resuelto');
    expect(unknown.title).not.toContain(attempt);
  });

  it('names the bonus of a challenge on its own, with and without the title', () => {
    const bonus = { ...credit, id: 'b', movementType: 'CHALLENGE_BONUS_CREDIT' as const };

    const [named] = toWalletMovements([bonus], [], translateEs, titles);
    const [unnamed] = toWalletMovements([bonus], [], translateEs, new Map());

    expect(named.title).toBe('Bono del desafío - Quiz de SQL');
    expect(unnamed.title).toBe('Bono del desafío');
    expect(unnamed.title).not.toContain(attempt);
  });

  it('does not name the movements that are not about a challenge', () => {
    const [purchase] = toWalletMovements(
      [{ ...coin('p', -150, at, null, 'DIRECT_PURCHASE_DEBIT'), sourceReferenceId: attempt }],
      [],
      translateEs,
      titles,
    );

    expect(purchase.title).toBe('Compra en la tienda');
  });

  it('finds the movement by the challenge title', () => {
    const rows = toWalletMovements([credit, coin('o', 5, at)], [deduct], translateEs, titles);

    expect(filterMovements(rows, 'all', 'quiz de sql').map(m => m.id)).toEqual([
      'coins-c',
      'lives-d',
    ]);
    expect(filterMovements(rows, 'coins', 'SQL')).toHaveLength(1);
  });

  it('says whether some movement carries an attempt id', () => {
    expect(hasChallengeMovements([credit], [])).toBe(true);
    expect(hasChallengeMovements([], [deduct])).toBe(true);
    expect(hasChallengeMovements([coin('o', 5, at)], [life('l', -1, at)])).toBe(false);
    expect(hasChallengeMovements([], [{ ...deduct, movementType: 'LIFE_PURCHASE_CREDIT' }])).toBe(
      false,
    );
  });
});

describe('movement origin and state', () => {
  const at = '2026-10-07T10:00:00';
  const rowOf = (
    coins: BackendCoinsMovement[],
    lives: BackendLivesMovement[] = [],
  ): ReturnType<typeof toWalletMovements> => toWalletMovements(coins, lives, translateEs);

  it('names the starting lives and a reversal from their kind', () => {
    const [initial] = rowOf([], [{ ...life('l', 3, at), movementType: 'INITIAL_CREDIT' }]);
    const [reversal] = rowOf([coin('r', 300, at, null, 'COINS_REVERSAL')]);

    expect(initial.title).toBe('Vidas iniciales');
    expect(reversal.title).toBe('Reversión de un movimiento');
  });

  it('names both collective goal debits instead of falling back to the generic title', () => {
    const [settled, forfeited] = rowOf([
      coin('s', -50, '2026-10-07T11:00:00', null, 'COLLECTIVE_PURCHASE_DEBIT'),
      coin('f', -30, at, null, 'COLLECTIVE_FORFEIT_DEBIT'),
    ]);

    expect(settled.title).toBe('Aporte a una meta colectiva');
    expect(forfeited.title).toBe('Monedas perdidas en una meta colectiva');
  });

  it('names the coins prize of the map chest (DEC-034)', () => {
    const [prize] = rowOf([coin('c', 150, at, null, 'CHEST_REWARD_CREDIT')]);

    expect(prize.title).toBe('Recompensa del cofre en el mapa');
    const [store] = rowOf([coin('s', 30, at, null, 'CHEST_COIN_PRIZE_CREDIT')]);
    expect(store.title).toBe('Premio en monedas de un cofre');
    const [bid] = rowOf([coin('b', -20, at, null, 'AUCTION_LOSING_BID_DEBIT')]);
    expect(bid.title).toBe('Oferta perdedora cobrada en una subasta');
    expect(bid.auction).toBe(true);
  });

  it('names every ledger entry of a grade rectification as a correction', () => {
    const coins: BackendCoinsMovement['movementType'][] = [
      'CHALLENGE_ADJUSTMENT_CREDIT',
      'CHALLENGE_ADJUSTMENT_DEBIT',
    ];
    const lives: BackendLivesMovement['movementType'][] = [
      'CHALLENGE_LOSS_ADJUSTMENT_DEBIT',
      'CHALLENGE_LOSS_ADJUSTMENT_CREDIT',
      'CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT',
      'CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT',
    ];
    const rows = rowOf(
      coins.map((type, index) => coin(`c${index}`, 10, at, null, type)),
      lives.map((movementType, index) => ({ ...life(`l${index}`, 1, at), movementType })),
    );

    expect(rows.map(row => row.title)).toEqual(Array(6).fill('Corrección de nota'));
  });

  it('adds the challenge to the name of a correction when the attempt is known', () => {
    const titles = new Map([['a-1', 'Recursión']]);
    const entry = {
      ...coin('c', -10, at, null, 'CHALLENGE_ADJUSTMENT_DEBIT'),
      sourceReferenceId: 'a-1',
    };

    const [row] = toWalletMovements([entry], [], translateEs, titles);

    expect(row.title).toBe('Corrección de nota - Recursión');
    expect(hasChallengeMovements([entry], [])).toBe(true);
  });

  it('keeps a lives correction worth 0 in the list', () => {
    const [row] = rowOf(
      [],
      [{ ...life('l', 0, at), movementType: 'CHALLENGE_LOSS_ADJUSTMENT_DEBIT' }],
    );

    expect(row).toMatchObject({ title: 'Corrección de nota', amount: 0 });
  });

  it('names a movement type the front does not know yet, instead of showing its key', () => {
    const unknown = (type: string): BackendCoinsMovement['movementType'] =>
      type as BackendCoinsMovement['movementType'];
    const [coins] = rowOf([coin('n', 10, at, null, unknown('ADMIN_ADJUSTMENT'))]);
    const [lives] = rowOf([], [{ ...life('m', 1, at), movementType: 'ADMIN_ADJUSTMENT' as never }]);
    const [inherited] = rowOf([coin('o', 10, at, null, unknown('toString'))]);

    expect(coins.title).toBe('Otro movimiento de monedas');
    expect(lives.title).toBe('Otro movimiento de vidas');
    expect(inherited.title).toBe('Otro movimiento de monedas');
  });

  it('translates each kind once, however many entries share it', () => {
    const translate = vi.fn(translateEs);
    toWalletMovements(
      [coin('a', -150, at), coin('b', -80, at), coin('c', 20, at)],
      [life('d', -1, at), life('e', -1, at)],
      translate,
    );

    expect(translate).toHaveBeenCalledTimes(3);
  });

  it('marks as reverted only the movement a later entry undid', () => {
    const [reverted, plain] = rowOf([
      { ...coin('a', -150, at), reversedByEntryId: 'entry-1' },
      coin('b', 20, at),
    ]);

    expect(reverted.reversed).toBe(true);
    expect(plain.reversed).toBe(false);
  });
});

describe('item movements in the full list', () => {
  const entry = (id: string, at: string): ItemLedgerEntry => ({
    id,
    kindKey: 'accounting.itemLedger.kinds.RESOLVED',
    purchase: false,
    itemName: 'Escudo',
    art: { kind: 'shield', tier: 2 },
    amount: -1,
    unit: 'use',
    orderId: null,
    usesLeft: 1,
    maxUses: 2,
    occurredAt: new Date(at),
  });
  const items = itemsToWalletMovements([entry('a', '2026-10-02T10:00:00Z')], (key, params) =>
    params ? `${params['kind']} - ${params['item']}` : key,
  );

  it('are named after the movement and the item, so the search finds them by item', () => {
    expect(items[0]).toMatchObject({ id: 'items-a', resource: 'items', amount: -1 });
    expect(filterMovements(items, 'items', 'escudo')).toHaveLength(1);
    expect(filterMovements(items, 'coins', '')).toHaveLength(0);
  });

  it('merge with the others newest first', () => {
    const older = { ...items[0], id: 'older', occurredAt: new Date('2026-10-01T10:00:00Z') };
    expect(mergeMovements([older], items).map(movement => movement.id)).toEqual([
      'items-a',
      'older',
    ]);
  });
});

describe('periodStart', () => {
  /** Local year, month (1-based) and day of an ISO instant, noon-based inputs keep it timezone-proof. */
  const ymd = (iso: string): [number, number, number] => {
    const date = new Date(iso);
    return [date.getFullYear(), date.getMonth() + 1, date.getDate()];
  };

  it('goes back the given months keeping the day', () => {
    expect(ymd(periodStart(3, new Date(2026, 9, 8, 12)))).toEqual([2026, 7, 8]);
    expect(ymd(periodStart(3, new Date(2026, 0, 31, 12)))).toEqual([2025, 10, 31]);
  });

  it('clamps to the last day of a shorter month instead of overflowing into the next', () => {
    expect(ymd(periodStart(1, new Date(2026, 2, 31, 12)))).toEqual([2026, 2, 28]);
    expect(ymd(periodStart(3, new Date(2026, 4, 31, 12)))).toEqual([2026, 2, 28]);
  });

  it('clamps a leap day when the target year has no 29th of February', () => {
    expect(ymd(periodStart(12, new Date(2024, 1, 29, 12)))).toEqual([2023, 2, 28]);
  });
});

describe('movement periods', () => {
  it('knows the offered periods and nothing else', () => {
    expect(['1', '3', '12', 'custom'].every(isMovementPeriod)).toBe(true);
    expect(isMovementPeriod('6')).toBe(false);
    expect(isMovementPeriod('')).toBe(false);
  });

  it('counts the months of each fixed period', () => {
    expect(periodMonths('1')).toBe(1);
    expect(periodMonths('3')).toBe(3);
    expect(periodMonths('12')).toBe(12);
  });
});

describe('customWindow', () => {
  // The machine zone keeps the local-time fixtures below on their day.
  const local = BROWSER_ZONE;
  const argentina = 'America/Argentina/Buenos_Aires';

  it('includes both days: from the start of the first to the start of the day after the last', () => {
    expect(customWindow('2026-09-01', '2026-09-30', local)).toEqual({
      from: new Date(2026, 8, 1).toISOString(),
      to: new Date(2026, 9, 1).toISOString(),
    });
  });

  it('accepts a single day', () => {
    expect(customWindow('2026-02-28', '2026-02-28', local)).toEqual({
      from: new Date(2026, 1, 28).toISOString(),
      to: new Date(2026, 2, 1).toISOString(),
    });
  });

  it('is incomplete while a day is missing or is not a real day', () => {
    expect(customWindow('', '2026-09-30', local)).toBe('incomplete');
    expect(customWindow('2026-09-01', '', local)).toBe('incomplete');
    expect(customWindow('2026-02-30', '2026-03-01', local)).toBe('incomplete');
  });

  it('is invalid when "from" is after "to"', () => {
    expect(customWindow('2026-10-02', '2026-10-01', local)).toBe('invalid');
  });

  it('is incomplete while the year is still being typed, instead of reading 0002 as 1902', () => {
    expect(customWindow('0002-01-01', '2026-09-30', local)).toBe('incomplete');
    expect(customWindow('0020-01-01', '2026-09-30', local)).toBe('incomplete');
    expect(customWindow('0202-01-01', '2026-09-30', local)).toBe('incomplete');
    expect(customWindow('2026-09-01', '0002-01-01', local)).toBe('incomplete');
  });

  it('rejects a "to" day after today but accepts today', () => {
    const now = new Date(2026, 9, 13, 15, 30);

    expect(customWindow('2026-10-01', '2026-10-14', local, now)).toBe('future');
    expect(customWindow('2026-10-01', '2026-10-13', local, now)).toEqual({
      from: new Date(2026, 9, 1).toISOString(),
      to: new Date(2026, 9, 14).toISOString(),
    });
  });

  it('takes "today" as the day of the zone near midnight, whatever the UTC day already is', () => {
    // 23:30 in the zone can already be the next day in UTC: the day of the zone still decides.
    const lateNight = new Date(2026, 9, 13, 23, 30);
    const earlyMorning = new Date(2026, 9, 14, 0, 30);

    expect(customWindow('2026-10-01', '2026-10-13', local, lateNight)).toEqual({
      from: new Date(2026, 9, 1).toISOString(),
      to: new Date(2026, 9, 14).toISOString(),
    });
    expect(customWindow('2026-10-01', '2026-10-14', local, lateNight)).toBe('future');
    expect(customWindow('2026-10-01', '2026-10-14', local, earlyMorning)).toEqual({
      from: new Date(2026, 9, 1).toISOString(),
      to: new Date(2026, 9, 15).toISOString(),
    });
  });

  it('cuts the days in the platform zone, whatever the zone of the browser is', () => {
    expect(customWindow('2026-10-01', '2026-10-31', argentina)).toEqual({
      from: '2026-10-01T03:00:00.000Z',
      to: '2026-11-01T03:00:00.000Z',
    });
    expect(customWindow('2026-10-01', '2026-10-01', 'Europe/Madrid')).toEqual({
      from: '2026-09-30T22:00:00.000Z',
      to: '2026-10-01T22:00:00.000Z',
    });
  });

  it('keeps a movement late at night inside the day the list shows it on', () => {
    // 22:00 of 31 Oct in Argentina is already 1 Nov in UTC: the list groups it under 31 Oct.
    const lateMovement = Date.parse('2026-10-31T22:00:00-03:00');
    const range = customWindow('2026-10-01', '2026-10-31', argentina) as {
      from: string;
      to: string;
    };

    expect(formatIn(argentina).dayKey('2026-10-31T22:00:00-03:00')).toBe('2026-10-31');
    expect(lateMovement >= Date.parse(range.from) && lateMovement < Date.parse(range.to)).toBe(
      true,
    );
  });

  it('starts each day at its own midnight across a daylight saving change', () => {
    // Madrid leaves summer time on 25 Oct 2026: that day lasts 25 hours.
    expect(customWindow('2026-10-25', '2026-10-25', 'Europe/Madrid')).toEqual({
      from: '2026-10-24T22:00:00.000Z',
      to: '2026-10-25T23:00:00.000Z',
    });
    // And enters it on 29 Mar 2026: that day lasts 23 hours.
    expect(customWindow('2026-03-29', '2026-03-29', 'Europe/Madrid')).toEqual({
      from: '2026-03-28T23:00:00.000Z',
      to: '2026-03-29T22:00:00.000Z',
    });
  });

  it('takes "today" in the platform zone, not in the browser one', () => {
    // 01:00 UTC of 14 Oct is still 13 Oct in Argentina.
    const now = new Date('2026-10-14T01:00:00Z');

    expect(customWindow('2026-10-01', '2026-10-14', argentina, now)).toBe('future');
    expect(customWindow('2026-10-01', '2026-10-13', argentina, now)).not.toBe('future');
  });
});

describe('XP movements', () => {
  const at = '2026-10-07T10:00:00';

  it('merges the XP of Roadmap into the same list, newest first', () => {
    const rows = toWalletMovements(
      [coin('a', 20, '2026-10-05T10:00:00')],
      [],
      translateEs,
      new Map(),
      [xpMovement(50, at)],
    );

    expect(rows.map(row => [row.resource, row.amount])).toEqual([
      ['xp', 50],
      ['coins', 20],
    ]);
    expect(rows[0].title).toBe('Desafío aprobado');
  });

  it('adds the grade to the title when Roadmap sends both numbers', () => {
    const [row] = toWalletMovements([], [], translateEs, new Map(), [
      xpMovement(50, at, { score: 80, maxScore: 100 }),
    ]);

    expect(row.title).toBe('Desafío aprobado · 80/100');
  });

  it('names the challenge of the attempt, like the coins and lives movements do', () => {
    const titles = new Map([['a-1', 'Recursión']]);

    const [row] = toWalletMovements([], [], translateEs, titles, [xpMovement(50, at)]);

    expect(row.title).toBe('Desafío aprobado - Recursión');
  });

  it('names a correction of the XP with the challenge, like the coins and lives ones', () => {
    const titles = new Map([['a-1', 'Recursión']]);

    const [row] = toWalletMovements([], [], translateEs, titles, [
      xpMovement(-30, at, { resultRevision: 2, previousResultRevision: 1 }),
    ]);

    expect(row.title).toContain('Corrección de nota - Recursión');
  });

  it('reads a correction of the grade as one, with its sign, whatever the status says', () => {
    const [row] = toWalletMovements([], [], translateEs, new Map(), [
      xpMovement(-30, at, { resultRevision: 2, previousResultRevision: 1 }),
    ]);

    expect(row.title).toBe('Corrección de nota');
    expect(row.amount).toBe(-30);
  });

  it('leaves out the XP of a roadmap that does not add to the course total', () => {
    const rows = toWalletMovements([], [], translateEs, new Map(), [
      xpMovement(50, at, { countedInCourse: false }),
    ]);

    expect(rows).toEqual([]);
  });

  it('names a repeat of an already-passed node instead of showing a bare zero', () => {
    const [row] = toWalletMovements([], [], translateEs, new Map(), [
      xpMovement(0, at, { postPassRepeat: true }),
    ]);

    expect(row.title).toBe('Repetición, sin XP');
  });

  it('sums the XP of the period with its sign', () => {
    const xp = [
      xpMovement(50, at),
      xpMovement(-30, at, { resultRevision: 2 }),
      // A roadmap with its own scope does not add to the course.
      xpMovement(99, at, { countedInCourse: false }),
    ];

    expect(netXp(xp)).toBe(20);
  });

  it('reads the kind of each XP movement, with the correction first', () => {
    expect(xpMovementKind(xpMovement(50, at))).toBe('APPROVED');
    expect(xpMovementKind(xpMovement(0, at, { status: 'DISAPPROVE' }))).toBe('DISAPPROVED');
    expect(xpMovementKind(xpMovement(0, at, { status: null }))).toBe('OTHER');
    // A correction of a repeat is a correction: the revision decides.
    expect(xpMovementKind(xpMovement(-5, at, { resultRevision: 3, postPassRepeat: true }))).toBe(
      'RECTIFICATION',
    );
  });

  it('reads the prize of a Mercado chest from its source alone (DEC-033)', () => {
    const chest = xpMovement(300, at, {
      sourceType: 'MARKET_CHEST',
      referenceId: 'o-1',
      idAttempt: null,
      challengeId: null,
      nodeId: null,
      status: null,
      resultRevision: null,
    });

    expect(xpMovementKind(chest)).toBe('MARKET_CHEST');
    expect(xpMovementKind(xpMovement(50, at, { sourceType: 'CHALLENGE' }))).toBe('APPROVED');
    const [row] = toWalletMovements([], [], translateEs, new Map(), [chest]);
    expect(row).toMatchObject({
      resource: 'xp',
      amount: 300,
      title: 'Premio en XP de un cofre',
      transactionRef: 'order:o-1',
    });
    expect(hasChallengeMovements([], [], [chest])).toBe(false);
  });

  it('asks Motor for the attempts when only the XP carries one', () => {
    expect(hasChallengeMovements([], [], [xpMovement(50, at)])).toBe(true);
    expect(hasChallengeMovements([], [], [xpMovement(50, at, { idAttempt: null })])).toBe(false);
  });

  it('accepts the XP as a resource filter of the list', () => {
    expect(isMovementResourceFilter('xp')).toBe(true);
  });

  describe('bonus XP (tpi-roadmap#518)', () => {
    const parts = (rows: WalletMovement[]): (string | number | undefined)[][] =>
      rows.map(row => [row.kind, row.amount]);

    it('splits the bonus Roadmap reports inside the XP into a part of the same transaction', () => {
      const rows = toWalletMovements([], [], translateEs, new Map(), [
        xpMovement(251, at, { bonusXp: 1 }),
      ]);

      expect(parts(rows)).toEqual([
        ['XP', 250],
        ['XP_BONUS', 1],
      ]);
      expect(new Set(rows.map(row => row.transactionRef))).toEqual(new Set(['attempt:a-1']));
      expect(new Set(rows.map(row => row.id)).size).toBe(2);
      // The split never changes how much XP the period moved.
      expect(rows.reduce((sum, row) => sum + row.amount, 0)).toBe(251);
    });

    it('keeps the XP whole without a bonus, as before Roadmap sent it', () => {
      for (const bonusXp of [undefined, null, 0]) {
        const rows = toWalletMovements([], [], translateEs, new Map(), [
          xpMovement(50, at, { bonusXp }),
        ]);

        expect(parts(rows)).toEqual([['XP', 50]]);
      }
    });

    it('keeps the XP whole when the bonus does not fit inside it', () => {
      for (const bonusXp of [60, -5]) {
        const rows = toWalletMovements([], [], translateEs, new Map(), [
          xpMovement(50, at, { bonusXp }),
        ]);

        expect(parts(rows)).toEqual([['XP', 50]]);
      }
    });

    it('leaves only the bonus part when the bonus is all the XP', () => {
      const rows = toWalletMovements([], [], translateEs, new Map(), [
        xpMovement(30, at, { bonusXp: 30 }),
      ]);

      expect(parts(rows)).toEqual([['XP_BONUS', 30]]);
    });

    it('splits a correction that takes the bonus back, with its sign', () => {
      const rows = toWalletMovements([], [], translateEs, new Map(), [
        xpMovement(-251, at, { resultRevision: 2, previousResultRevision: 1, bonusXp: -1 }),
      ]);

      expect(parts(rows)).toEqual([
        ['XP', -250],
        ['XP_BONUS', -1],
      ]);
    });
  });
});

describe('one row per transaction', () => {
  const purchaseDebit = (id: string, order: string, at: string): BackendCoinsMovement => ({
    ...coin(id, -50, at, 'Coin hold 3cd62bbc confirmed', 'DIRECT_PURCHASE_DEBIT'),
    sourceReferenceId: order,
  });
  const acquired = (id: string, order: string | null, at: string): ItemLedgerEntry => ({
    id,
    kindKey: 'accounting.itemLedger.kinds.ACQUIRED',
    purchase: true,
    itemName: 'Escudo',
    art: { kind: 'shield', tier: 2 },
    amount: 1,
    unit: 'unit',
    orderId: order,
    transactionRef: order ? `order:${order.toLowerCase()}` : null,
    usesLeft: 2,
    maxUses: 2,
    occurredAt: new Date(at),
  });
  const list = (coins: BackendCoinsMovement[], items: ItemLedgerEntry[]): WalletMovement[] =>
    joinWalletTransactions(
      mergeMovements(
        toWalletMovements(coins, [], translateEs),
        itemsToWalletMovements(items, translateEs),
      ),
      translateEs,
    );

  it('shows a purchase as the coins it cost and the item it gave, in one row', () => {
    const rows = list(
      [purchaseDebit('c1', 'ORDER-1', '2026-10-10T10:00:00Z')],
      [acquired('i1', 'order-1', '2026-10-10T10:00:01Z')],
    );
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({
      id: 'coins-c1',
      resource: 'coins',
      amount: -50,
      title: 'Compra en la tienda - Escudo',
    });
    expect(rows[0].legs?.map(leg => [leg.resource, leg.amount])).toEqual([['items', 1]]);
  });

  it('joins the bonus of a challenge with its credit, as two legs that are not added up', () => {
    const at = '2026-10-10T10:00:00Z';
    const rows = list(
      [
        { ...coin('c1', 20, at), sourceReferenceId: 'ATTEMPT-1' },
        { ...coin('c2', 5, at, null, 'CHALLENGE_BONUS_CREDIT'), sourceReferenceId: 'attempt-1' },
      ],
      [],
    );
    expect(rows).toHaveLength(1);
    const parts = [rows[0], ...(rows[0].legs ?? [])];
    expect(parts).toHaveLength(2);
    expect(parts.map(part => [part.title, part.amount])).toEqual(
      expect.arrayContaining([
        ['Bono del desafío', 5],
        ['Desafío resuelto', 20],
      ]),
    );
  });

  it('puts each bonus right after what the challenge gave of the same resource', () => {
    const at = '2026-10-10T10:00:00Z';
    // The ledgers write the bonus first here: the row still reads it after its credit.
    const coins = [
      { ...coin('c2', 114, at, null, 'CHALLENGE_BONUS_CREDIT'), sourceReferenceId: 'a-1' },
      { ...coin('c1', 100, at), sourceReferenceId: 'a-1' },
    ];
    const rows = joinWalletTransactions(
      toWalletMovements(coins, [], translateEs, new Map(), [xpMovement(251, at, { bonusXp: 1 })]),
      translateEs,
    );

    expect(rows).toHaveLength(1);
    expect([rows[0], ...(rows[0].legs ?? [])].map(part => [part.kind, part.amount])).toEqual([
      ['XP', 250],
      ['XP_BONUS', 1],
      ['CHALLENGE_CREDIT', 100],
      ['CHALLENGE_BONUS_CREDIT', 114],
    ]);
  });

  it('reads several units of one item as one leg', () => {
    const rows = list(
      [purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')],
      [
        acquired('i1', 'o-1', '2026-10-10T10:00:01Z'),
        acquired('i2', 'o-1', '2026-10-10T10:00:01Z'),
      ],
    );
    expect(rows).toHaveLength(1);
    expect(rows[0].title).toBe('Compra en la tienda - Escudo ×2');
    expect(rows[0].legs?.map(leg => leg.amount)).toEqual([2]);
  });

  it('joins a life bought in Mercado with the coins it cost, under the title of the life', () => {
    const lifePurchase: BackendLivesMovement = {
      ...life('l1', 1, '2026-10-10T10:00:01Z'),
      movementType: 'LIFE_PURCHASE_CREDIT',
      sourceReferenceId: 'o-2',
    };
    const rows = joinWalletTransactions(
      toWalletMovements(
        [purchaseDebit('c1', 'o-2', '2026-10-10T10:00:00Z')],
        [lifePurchase],
        translateEs,
      ),
      translateEs,
    );
    expect(rows).toHaveLength(1);
    expect(rows[0].title).toBe('Vida comprada en la tienda');
    expect(rows[0].legs?.map(leg => [leg.resource, leg.amount])).toEqual([['lives', 1]]);
  });

  it('keeps an item whose purchase is outside the list, and other item movements, as rows', () => {
    const rows = list(
      [purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')],
      [
        acquired('i1', 'o-9', '2026-10-11T10:00:00Z'),
        {
          ...acquired('i2', 'o-1', '2026-10-12T10:00:00Z'),
          purchase: false,
          amount: -1,
          transactionRef: null,
        },
      ],
    );
    expect(rows.map(row => row.id)).toEqual(['items-i2', 'items-i1', 'coins-c1']);
    expect(rows.every(row => !row.legs?.length)).toBe(true);
  });

  it('shows a challenge as its XP, coins, life and the charge it spent, in one row', () => {
    const credit = { ...coin('c1', 30, '2026-10-10T10:00:00Z'), sourceReferenceId: 'A-1' };
    const lost = { ...life('l1', -1, '2026-10-10T10:00:00Z'), sourceReferenceId: 'a-1' };
    const used: ItemLedgerEntry = {
      ...acquired('i1', 'o-1', '2026-10-10T10:00:00Z'),
      kindKey: 'accounting.itemLedger.kinds.RESOLVED',
      purchase: false,
      amount: -1,
      unit: 'use',
      transactionRef: 'attempt:a-1',
    };
    const rows = joinWalletTransactions(
      mergeMovements(
        toWalletMovements([credit], [lost], translateEs, new Map(), [
          xpMovement(100, '2026-10-10T10:00:30Z'),
        ]),
        itemsToWalletMovements([used], translateEs),
      ),
      translateEs,
    );
    expect(rows).toHaveLength(1);
    expect(rows[0].resource).toBe('xp');
    expect(rows[0].legs?.map(leg => [leg.resource, leg.amount])).toEqual([
      ['coins', 30],
      ['lives', -1],
      ['items', -1],
    ]);
  });

  it('shows the reversal of a challenge as one row, its coins added up', () => {
    const reversal = (id: string, amount: number): BackendCoinsMovement => ({
      ...coin(id, amount, '2026-10-12T10:00:00Z', null, 'COINS_REVERSAL'),
      sourceReferenceId: 'a-1',
    });
    const lifeBack: BackendLivesMovement = {
      ...life('l1', 1, '2026-10-12T10:00:00Z'),
      movementType: 'LIFE_REVERSAL',
      sourceReferenceId: 'a-1',
    };
    const rows = joinWalletTransactions(
      toWalletMovements([reversal('r1', -30), reversal('r2', -10)], [lifeBack], translateEs),
      translateEs,
    );
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ resource: 'coins', amount: -40 });
    expect(rows[0].legs?.map(leg => [leg.resource, leg.amount])).toEqual([['lives', 1]]);
  });

  it('keeps the closure of a challenge apart from its rectification', () => {
    const credit = { ...coin('c1', 30, '2026-10-10T10:00:00Z'), sourceReferenceId: 'a-1' };
    const fix = {
      ...coin('c2', -10, '2026-10-11T10:00:00Z', null, 'CHALLENGE_ADJUSTMENT_DEBIT'),
      sourceReferenceId: 'a-1',
    };
    const rows = joinWalletTransactions(
      toWalletMovements([credit, fix], [], translateEs, new Map(), [
        xpMovement(-20, '2026-10-11T10:00:05Z', { resultRevision: 2 }),
        xpMovement(100, '2026-10-10T10:00:05Z'),
      ]),
      translateEs,
    );
    expect(rows.map(row => [row.resource, ...(row.legs ?? []).map(leg => leg.id)])).toEqual([
      ['xp', 'coins-c2'],
      ['xp', 'coins-c1'],
    ]);
  });

  it('names a chest after the chest, with the item it gave', () => {
    const rows = list(
      [purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')],
      [acquired('i1', 'o-1', '2026-10-10T10:00:01Z')],
    );
    const chest = joinWalletTransactions(
      mergeMovements(
        toWalletMovements([purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')], [], translateEs),
        itemsToWalletMovements([acquired('i1', 'o-1', '2026-10-10T10:00:01Z')], translateEs),
      ),
      translateEs,
      new Set(['o-1']),
    );
    expect(rows[0].title).toBe('Compra en la tienda - Escudo');
    expect(chest[0].title).toBe('Cofre de la tienda - Escudo');
  });

  it("names a purchase of AI credits after its pack: only the coins, the credits are LLM's", () => {
    const coins = toWalletMovements(
      [
        purchaseDebit('c1', 'O-1', '2026-10-10T10:00:00Z'),
        purchaseDebit('c2', 'o-2', '2026-10-10T09:00:00Z'),
        purchaseDebit('c3', 'o-3', '2026-10-10T08:00:00Z'),
      ],
      [],
      translateEs,
    );
    const rows = joinWalletTransactions(
      coins,
      translateEs,
      new Set(),
      new Map([
        ['o-1', 'Paquete 5.000 créditos'],
        ['o-2', null],
      ]),
    );
    expect(rows.map(row => [row.title, row.resource, row.amount])).toEqual([
      ['Compra de créditos de IA - Paquete 5.000 créditos', 'coins', expect.any(Number)],
      ['Compra de créditos de IA', 'coins', expect.any(Number)],
      ['Compra en la tienda', 'coins', expect.any(Number)],
    ]);
  });

  it('keeps a chest a chest even when Mercado lists its order as AI credits', () => {
    const [row] = joinWalletTransactions(
      toWalletMovements([purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')], [], translateEs),
      translateEs,
      new Set(['o-1']),
      new Map([['o-1', 'Paquete']]),
    );
    expect(row.title).toBe('Cofre de la tienda');
  });

  it('leaves the prize of the map chest on its own: it is no Mercado order', () => {
    const prize: BackendCoinsMovement = {
      ...coin('c2', 30, '2026-10-10T10:00:05Z', null, 'CHEST_REWARD_CREDIT'),
      sourceReferenceId: 'o-1',
    };
    const rows = joinWalletTransactions(
      toWalletMovements(
        [prize, purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')],
        [],
        translateEs,
      ),
      translateEs,
    );
    expect(rows.map(row => [row.id, row.legs?.length ?? 0])).toEqual([
      ['coins-c2', 0],
      ['coins-c1', 0],
    ]);
  });

  it('keeps the coins a store chest gave under its debit, and calls it a chest without Mercado', () => {
    const prize: BackendCoinsMovement = {
      ...coin('c2', 30, '2026-10-10T10:00:05Z', null, 'CHEST_COIN_PRIZE_CREDIT'),
      sourceReferenceId: 'o-1',
    };
    const rows = joinWalletTransactions(
      toWalletMovements(
        [prize, purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')],
        [],
        translateEs,
      ),
      translateEs,
    );
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ id: 'coins-c1', amount: -50, title: 'Cofre de la tienda' });
    expect(rows[0].legs?.map(leg => leg.amount)).toEqual([30]);
  });

  it('keeps the XP a chest gave under its debit, and calls it a chest without Mercado (DEC-033)', () => {
    const prize: BackendXpMovement = {
      idAttempt: null,
      challengeId: null,
      nodeId: null,
      sectionId: null,
      roadmapId: null,
      xp: 300,
      countedInCourse: true,
      resultRevision: null,
      previousResultRevision: null,
      postPassRepeat: false,
      status: null,
      attemptNumber: null,
      score: null,
      maxScore: null,
      requiredMinimumsMet: null,
      sourceType: 'MARKET_CHEST',
      // Roadmap keeps the order id as Mercado sent it; Accounting may write it in another case.
      referenceId: 'O-1',
      recordedAt: '2026-10-10T10:00:07Z',
    };
    const rows = joinWalletTransactions(
      toWalletMovements(
        [purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')],
        [],
        translateEs,
        new Map(),
        [prize],
      ),
      translateEs,
    );
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ id: 'coins-c1', amount: -50, title: 'Cofre de la tienda' });
    expect(rows[0].legs?.map(leg => [leg.resource, leg.amount])).toEqual([['xp', 300]]);
  });

  describe('coins balance of a row', () => {
    const at = '2026-10-10T10:00:00Z';
    const withBalance = (
      entry: BackendCoinsMovement,
      balanceAfter: number,
    ): BackendCoinsMovement => ({
      ...entry,
      balanceAfter,
    });

    it('is the balance of a coins movement, 0 included', () => {
      const [spent, emptied] = toWalletMovements(
        [
          withBalance(coin('a', -20, '2026-10-11T10:00:00Z'), 180),
          withBalance(coin('b', -200, at), 0),
        ],
        [],
        translateEs,
      );
      expect(coinsBalanceOf(spent)).toBe(180);
      expect(coinsBalanceOf(emptied)).toBe(0);
    });

    it('is the one of the coins part of a purchase that gave an item', () => {
      const rows = list(
        [withBalance(purchaseDebit('c1', 'o-1', at), 150)],
        [acquired('i1', 'o-1', '2026-10-10T10:00:01Z')],
      );
      expect(coinsBalanceOf(rows[0])).toBe(150);
    });

    it('is the one left after the prize of a chest, not after its debit', () => {
      const prize: BackendCoinsMovement = {
        ...coin('c2', 30, '2026-10-10T10:00:05Z', null, 'CHEST_COIN_PRIZE_CREDIT'),
        sourceReferenceId: 'o-1',
      };
      const [chest] = joinWalletTransactions(
        toWalletMovements(
          [withBalance(prize, 180), withBalance(purchaseDebit('c1', 'o-1', at), 150)],
          [],
          translateEs,
        ),
        translateEs,
      );
      expect(coinsBalanceOf(chest)).toBe(180);
    });

    it('reads the coins of a challenge that the XP heads', () => {
      const attempt = 'a-1';
      const [row] = joinWalletTransactions(
        toWalletMovements(
          [withBalance({ ...coin('c1', 40, at), sourceReferenceId: attempt }, 240)],
          [],
          translateEs,
          new Map(),
          [xpMovement(50, at)],
        ),
        translateEs,
      );
      expect(row.resource).toBe('xp');
      expect(coinsBalanceOf(row)).toBe(240);
    });

    it('is the balance of the reversal entry itself', () => {
      const [reversal] = toWalletMovements(
        [withBalance(coin('r', 300, at, null, 'COINS_REVERSAL'), 480)],
        [],
        translateEs,
      );
      expect(coinsBalanceOf(reversal)).toBe(480);
    });

    it('is null for what moved no coins', () => {
      const [lost] = toWalletMovements([], [life('l', -1, at)], translateEs);
      const [earned] = toWalletMovements([], [], translateEs, new Map(), [xpMovement(50, at)]);
      const [item] = itemsToWalletMovements([acquired('i1', null, at)], translateEs);
      expect(coinsBalanceOf(lost)).toBeNull();
      expect(coinsBalanceOf(earned)).toBeNull();
      expect(coinsBalanceOf(item)).toBeNull();
    });
  });

  it('filters by every resource a joined row moved', () => {
    const rows = list(
      [purchaseDebit('c1', 'o-1', '2026-10-10T10:00:00Z')],
      [acquired('i1', 'o-1', '2026-10-10T10:00:01Z')],
    );
    expect(filterMovements(rows, 'items', '')).toHaveLength(1);
    expect(filterMovements(rows, 'coins', '')).toHaveLength(1);
    expect(filterMovements(rows, 'lives', '')).toHaveLength(0);
    expect(filterMovements(rows, 'all', 'escudo')).toHaveLength(1);
  });
});

describe('isUnchanged', () => {
  const part = (resource: WalletMovement['resource'], amount: number): WalletMovement =>
    ({ id: `${resource}-${amount}`, resource, amount }) as WalletMovement;

  it('is true for a grade correction worth 0 in every resource', () => {
    expect(isUnchanged({ ...part('xp', 0), legs: [part('coins', 0)] })).toBe(true);
  });

  it('is false when any part moved something', () => {
    expect(isUnchanged({ ...part('xp', 0), legs: [part('coins', 5)] })).toBe(false);
  });

  it('never counts an item of unknown type (amount 0) as unchanged', () => {
    expect(isUnchanged(part('items', 0))).toBe(false);
  });
});
