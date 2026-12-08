import type { AccountingItem, ItemScope } from './accounting.models';
import type { BagLayout, BagRow } from './equip-layout';
import { challengeAllowsEffect, itemSelection, spareUnits, type OwnedUnit } from './item-use';

/** The units a challenge would reserve. */
const unitsForChallenge = (...args: Parameters<typeof itemSelection<OwnedUnit>>): OwnedUnit[] =>
  itemSelection(...args).items;

/** The units that would go in by their row but the challenge's rules leave out. */
const unitsBlockedByChallenge = (
  ...args: Parameters<typeof itemSelection<OwnedUnit>>
): OwnedUnit[] => itemSelection(...args).blocked;

/** The units that would go in once moved to the row the challenge uses. */
const unitsInAnotherRow = (...args: Parameters<typeof itemSelection<OwnedUnit>>): OwnedUnit[] =>
  itemSelection(...args).otherRow;

/** One unit of an item, bought at `bought` with `usesLeft` uses. */
function unit(
  id: string,
  effect: string | undefined,
  scope: ItemScope,
  bought: string,
  usesLeft = 1,
  usableInExams = true,
): [string, AccountingItem] {
  return [
    id,
    {
      id: `item-${id}`,
      name: id,
      art: { kind: 'shield', tier: 1 },
      scope,
      ...(usableInExams ? {} : { usableInExams: false }),
      quantity: 1,
      remainingUses: usesLeft,
      instanceIds: [id],
      instanceCreated: { [id]: bought },
      ...(effect ? { effect } : {}),
    },
  ];
}

/** The backpack with these units in its rows. */
function bag(rows: Partial<Record<keyof BagLayout, string[]>>): BagLayout {
  return {
    PRACTICAL: rows.PRACTICAL ?? [],
    THEORETICAL: rows.THEORETICAL ?? [],
    ALL_CHALLENGES: rows.ALL_CHALLENGES ?? [],
  };
}

const MONDAY = '2026-10-19T10:00:00Z';
const TUESDAY = '2026-10-20T10:00:00Z';

describe('spareUnits', () => {
  it('keeps the shield bought first and leaves the other one as a spare', () => {
    const items = new Map([
      unit('old', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY),
      unit('new', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', TUESDAY),
    ]);

    expect([...spareUnits(bag({ PRACTICAL: ['new', 'old'] }), items)]).toEqual(['new']);
  });

  it('breaks a tie on the purchase date with the uses left, fewer first', () => {
    const items = new Map([
      unit('worn', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY, 1),
      unit('fresh', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY, 3),
    ]);

    expect([...spareUnits(bag({ PRACTICAL: ['worn', 'fresh'] }), items)]).toEqual(['fresh']);
  });

  it('breaks a tie on the date and the uses left with the id', () => {
    const items = new Map([
      unit('b', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY, 2),
      unit('a', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY, 2),
    ]);

    expect([...spareUnits(bag({ PRACTICAL: ['b', 'a'] }), items)]).toEqual(['b']);
  });

  it('marks no shield as a spare when one of them came without a purchase date', () => {
    const items = new Map([
      unit('dated', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY),
      unit('undated', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', ''),
      unit('xp-old', 'BOOST_XP', 'PRACTICAL_ONLY', MONDAY),
      unit('xp-new', 'BOOST_XP', 'PRACTICAL_ONLY', TUESDAY),
    ]);

    expect([
      ...spareUnits(bag({ PRACTICAL: ['dated', 'undated', 'xp-old', 'xp-new'] }), items),
    ]).toEqual(['xp-new']);
  });

  it('does not make units of different effects compete', () => {
    const items = new Map([
      unit('shield', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY),
      unit('xp', 'BOOST_XP', 'PRACTICAL_ONLY', TUESDAY),
    ]);

    expect(spareUnits(bag({ PRACTICAL: ['shield', 'xp'] }), items).size).toBe(0);
  });

  it('reads the row and not the scope: two general shields in different rows never compete', () => {
    const items = new Map([
      unit('in-practical', 'ABSORB_FAILURE', 'ALL', MONDAY),
      unit('in-theoretical', 'ABSORB_FAILURE', 'ALL', TUESDAY),
    ]);

    expect(
      spareUnits(bag({ PRACTICAL: ['in-practical'], THEORETICAL: ['in-theoretical'] }), items).size,
    ).toBe(0);
  });

  it('keeps a shield with an E that loses outside exams, since exams use only it', () => {
    const items = new Map([
      unit('no-exams', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY, 1, false),
      unit('exams-too', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', TUESDAY),
    ]);

    expect(spareUnits(bag({ PRACTICAL: ['no-exams', 'exams-too'] }), items).size).toBe(0);
  });

  it('leaves as a spare a shield without an E that always loses to an older one with it', () => {
    const items = new Map([
      unit('exams-too', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY),
      unit('no-exams', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', TUESDAY, 1, false),
    ]);

    expect([...spareUnits(bag({ PRACTICAL: ['exams-too', 'no-exams'] }), items)]).toEqual([
      'no-exams',
    ]);
  });

  it('makes a Todos los desafíos unit compete in practicals and in theoreticals', () => {
    const items = new Map([
      unit('everywhere', 'BOOST_XP', 'ALL', MONDAY),
      unit('practical', 'BOOST_XP', 'ALL', TUESDAY),
      unit('theoretical', 'BOOST_XP', 'ALL', TUESDAY),
    ]);

    expect([
      ...spareUnits(
        bag({
          PRACTICAL: ['practical'],
          THEORETICAL: ['theoretical'],
          ALL_CHALLENGES: ['everywhere'],
        }),
        items,
      ),
    ]).toEqual(['practical', 'theoretical']);
  });

  it('never marks units with no effect', () => {
    const items = new Map([
      unit('plain-a', undefined, 'ALL', MONDAY),
      unit('plain-b', undefined, 'ALL', TUESDAY),
    ]);

    expect(spareUnits(bag({ PRACTICAL: ['plain-a', 'plain-b'] }), items).size).toBe(0);
  });

  it('reads only the units in the backpack, free slots included', () => {
    const items = new Map([
      unit('old', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', MONDAY),
      unit('new', 'ABSORB_FAILURE', 'PRACTICAL_ONLY', TUESDAY),
    ]);
    const layout: BagLayout = {
      PRACTICAL: ['new', null, null],
      THEORETICAL: [],
      ALL_CHALLENGES: [],
    };

    expect(spareUnits(layout, items).size).toBe(0);
  });
});

describe('unitsForChallenge', () => {
  function owned(
    id: string,
    effect: string | null,
    row: BagRow | null,
    bought: string,
    status = 'EQUIPPED',
  ): OwnedUnit {
    return {
      itemInstanceId: id,
      status,
      itemEffect: effect,
      equippedRow: row,
      createdDatetime: bought,
      remainingUses: 1,
    };
  }

  const ids = (units: OwnedUnit[]): string[] => units.map(unit => unit.itemInstanceId);

  it('takes the units whose backpack row applies, one per effect, oldest first', () => {
    const units = [
      owned('new-shield', 'ABSORB_FAILURE', 'THEORETICAL', TUESDAY),
      owned('old-shield', 'ABSORB_FAILURE', 'PRACTICAL', MONDAY),
      owned('theory', 'BOOST_XP', 'THEORETICAL', MONDAY),
      owned('coins', 'BOOST_COINS', 'PRACTICAL', MONDAY),
      owned('bag', 'BOOST_TIME', null, MONDAY, 'AVAILABLE'),
    ];

    expect(ids(unitsForChallenge(units, 'PRACTICAL'))).toEqual(['coins', 'old-shield']);
    expect(ids(unitsForChallenge(units, 'THEORETICAL'))).toEqual(['theory', 'new-shield']);
  });

  it('uses Todos los desafíos in practicals and in theoreticals', () => {
    const units = [
      owned('practical', 'BOOST_XP', 'PRACTICAL', MONDAY),
      owned('all', 'BOOST_COINS', 'ALL_CHALLENGES', MONDAY),
    ];

    expect(ids(unitsForChallenge(units, 'PRACTICAL'))).toEqual(['all', 'practical']);
    expect(ids(unitsForChallenge(units, 'THEORETICAL'))).toEqual(['all']);
  });

  it('takes into an exam only the units with an E, whatever row they are in', () => {
    const units = [
      { ...owned('no-exams', 'BOOST_XP', 'ALL_CHALLENGES', MONDAY), usableInExams: false },
      owned('exams-too', 'BOOST_XP', 'PRACTICAL', TUESDAY),
    ];

    expect(ids(unitsForChallenge(units, 'PRACTICAL'))).toEqual(['no-exams']);
    expect(ids(unitsForChallenge(units, 'PRACTICAL', true))).toEqual(['exams-too']);
  });

  it('takes every unit with no effect, and none without a row it knows', () => {
    const units = [
      owned('a', null, 'THEORETICAL', MONDAY),
      owned('b', null, 'THEORETICAL', TUESDAY),
      owned('loose', null, null, MONDAY),
      owned('odd', null, 'ACCESSORY' as BagRow, MONDAY),
    ];

    expect(ids(unitsForChallenge(units, 'THEORETICAL'))).toEqual(['a', 'b']);
  });

  it('leaves out the units whose effect the node does not allow, before keeping one per effect', () => {
    const units = [
      owned('old-xp', 'BOOST_XP', 'THEORETICAL', MONDAY),
      owned('shield', 'ABSORB_FAILURE', 'THEORETICAL', TUESDAY),
      owned('coins', 'BOOST_COINS', 'ALL_CHALLENGES', MONDAY),
      owned('plain', null, 'THEORETICAL', MONDAY),
    ];
    const rules = { itemsAllowed: true, allowedEffects: ['SHIELD'] };

    expect(ids(unitsForChallenge(units, 'THEORETICAL', false, rules))).toEqual(['shield']);
    expect(ids(unitsBlockedByChallenge(units, 'THEORETICAL', false, rules))).toEqual([
      'old-xp',
      'coins',
      'plain',
    ]);
  });

  it('blocks every unit whose row applies when the challenge takes no items', () => {
    const units = [
      owned('theory', 'BOOST_XP', 'THEORETICAL', MONDAY),
      owned('practical', 'ABSORB_FAILURE', 'PRACTICAL', MONDAY),
    ];
    const rules = { itemsAllowed: false };

    expect(unitsForChallenge(units, 'THEORETICAL', false, rules)).toEqual([]);
    expect(ids(unitsBlockedByChallenge(units, 'THEORETICAL', false, rules))).toEqual(['theory']);
  });

  describe('with the cap of the item policy', () => {
    const WEDNESDAY = '2026-10-21T10:00:00Z';
    const units = [
      owned('wed', 'BOOST_COINS', 'THEORETICAL', WEDNESDAY),
      owned('mon', 'ABSORB_FAILURE', 'THEORETICAL', MONDAY),
      owned('tue', 'BOOST_XP', 'THEORETICAL', TUESDAY),
    ];

    const cases: [number, string[], string[]][] = [
      [0, [], ['mon', 'tue', 'wed']],
      [1, ['mon'], ['tue', 'wed']],
      [2, ['mon', 'tue'], ['wed']],
      [3, ['mon', 'tue', 'wed'], []],
      [10, ['mon', 'tue', 'wed'], []],
    ];
    for (const [cap, taken, left] of cases) {
      it(`with a cap of ${cap} keeps the oldest effects and blocks the rest`, () => {
        const rules = { itemsAllowed: true, maxItems: cap };

        expect(ids(unitsForChallenge(units, 'THEORETICAL', false, rules))).toEqual(taken);
        expect(ids(unitsBlockedByChallenge(units, 'THEORETICAL', false, rules))).toEqual(left);
      });
    }

    it('has no cap when it is absent or null', () => {
      expect(unitsForChallenge(units, 'THEORETICAL', false, { maxItems: null }).length).toBe(3);
      expect(unitsForChallenge(units, 'THEORETICAL', false, {}).length).toBe(3);
      expect(unitsBlockedByChallenge(units, 'THEORETICAL', false, { maxItems: null })).toEqual([]);
    });

    it('treats a negative cap as no cap, since Accounting never receives one', () => {
      expect(unitsForChallenge(units, 'THEORETICAL', false, { maxItems: -1 }).length).toBe(3);
    });

    it('counts effects: a spare unit of the same effect neither fills the cap nor is blocked', () => {
      const withSpare = [...units, owned('spare', 'ABSORB_FAILURE', 'THEORETICAL', TUESDAY)];
      const rules = { maxItems: 2 };

      expect(ids(unitsForChallenge(withSpare, 'THEORETICAL', false, rules))).toEqual([
        'mon',
        'tue',
      ]);
      expect(ids(unitsBlockedByChallenge(withSpare, 'THEORETICAL', false, rules))).toEqual(['wed']);
    });

    it('cuts after the effect filter, and lists the units blocked by effect first', () => {
      const rules = { allowedEffects: ['BOOST_XP', 'BOOST_COINS'], maxItems: 1 };

      expect(ids(unitsForChallenge(units, 'THEORETICAL', false, rules))).toEqual(['tue']);
      expect(ids(unitsBlockedByChallenge(units, 'THEORETICAL', false, rules))).toEqual([
        'mon',
        'wed',
      ]);
    });

    it('counts units without effect against the cap, as Accounting does', () => {
      const plain = [
        owned('a', null, 'THEORETICAL', MONDAY),
        owned('b', null, 'THEORETICAL', TUESDAY),
      ];

      expect(ids(unitsForChallenge(plain, 'THEORETICAL', false, { maxItems: 1 }))).toEqual(['a']);
      expect(ids(unitsBlockedByChallenge(plain, 'THEORETICAL', false, { maxItems: 1 }))).toEqual([
        'b',
      ]);
    });

    it('does not cut units whose row leaves them out', () => {
      const mixed = [...units, owned('practical', 'BOOST_TIME', 'PRACTICAL', MONDAY)];

      expect(ids(unitsBlockedByChallenge(mixed, 'THEORETICAL', false, { maxItems: 3 }))).toEqual(
        [],
      );
    });

    it('leaves a unit without an E out of an exam before the cap', () => {
      const rows = [
        { ...owned('x', 'BOOST_COINS', 'ALL_CHALLENGES', MONDAY), usableInExams: false },
        owned('t', 'BOOST_XP', 'THEORETICAL', TUESDAY),
      ];

      expect(ids(unitsForChallenge(rows, 'THEORETICAL', true, { maxItems: 1 }))).toEqual(['t']);
      expect(ids(unitsForChallenge(rows, 'THEORETICAL', false, { maxItems: 1 }))).toEqual(['x']);
    });
  });
});

describe('challengeAllowsEffect', () => {
  it('reads the Motor and Accounting names of an effect as the same one', () => {
    expect(challengeAllowsEffect({ allowedEffects: ['ABSORB_FAILURE'] }, 'ABSORB_FAILURE')).toBe(
      true,
    );
    expect(challengeAllowsEffect({ allowedEffects: ['SHIELD'] }, 'ABSORB_FAILURE')).toBe(true);
    expect(challengeAllowsEffect({ allowedEffects: ['XP_MULTIPLIER'] }, 'BOOST_XP')).toBe(true);
    expect(challengeAllowsEffect({ allowedEffects: ['COIN_MULTIPLIER'] }, 'BOOST_COINS')).toBe(
      true,
    );
    expect(challengeAllowsEffect({ allowedEffects: ['XP_MULTIPLIER'] }, 'BOOST_COINS')).toBe(false);
  });

  it('allows everything without rules, and nothing when the challenge takes no items', () => {
    expect(challengeAllowsEffect({}, 'BOOST_XP')).toBe(true);
    expect(challengeAllowsEffect({}, null)).toBe(true);
    expect(challengeAllowsEffect({ itemsAllowed: null }, 'BOOST_XP')).toBe(true);
    expect(challengeAllowsEffect({ itemsAllowed: false }, 'BOOST_XP')).toBe(false);
  });

  it('lets in no unit when the node allows no effect, nor one without effect under a list', () => {
    expect(challengeAllowsEffect({ allowedEffects: [] }, 'BOOST_XP')).toBe(false);
    expect(challengeAllowsEffect({ allowedEffects: ['SHIELD'] }, null)).toBe(false);
  });
});

describe('unitsInAnotherRow (issue #2436)', () => {
  function equipped(id: string, scope: string, row: BagRow, effect = 'ABSORB_FAILURE'): OwnedUnit {
    return {
      itemInstanceId: id,
      status: 'EQUIPPED',
      itemEffect: effect,
      equippedRow: row,
      applicableChallengeScope: scope,
      createdDatetime: MONDAY,
      remainingUses: 1,
    };
  }

  const ids = (units: OwnedUnit[]): string[] => units.map(unit => unit.itemInstanceId);

  it('names a general item equipped in the row the challenge does not use', () => {
    const units = [
      equipped('general-practical', 'ALL', 'PRACTICAL'),
      equipped('general-theory', 'ALL', 'THEORETICAL', 'BOOST_XP'),
      equipped('practical-only', 'PRACTICAL_ONLY', 'PRACTICAL', 'BOOST_COINS'),
    ];

    // Only the general one could move to Teóricos; the others already go in or have no other row.
    expect(ids(unitsInAnotherRow(units, 'THEORETICAL', false, {}))).toEqual(['general-practical']);
    expect(ids(unitsInAnotherRow(units, 'PRACTICAL', false, {}))).toEqual(['general-theory']);
  });

  it('leaves out the units the challenge would not take even from its row', () => {
    const units = [equipped('general', 'ALL', 'PRACTICAL')];

    expect(unitsInAnotherRow(units, 'THEORETICAL', false, { itemsAllowed: false })).toEqual([]);
    expect(
      unitsInAnotherRow(units, 'THEORETICAL', false, { allowedEffects: ['BOOST_XP'] }),
    ).toEqual([]);
    expect(unitsInAnotherRow(units, 'THEORETICAL', false, { maxItems: 0 })).toEqual([]);
  });

  it('leaves out units that are not equipped or whose scope is unknown', () => {
    const units = [
      { ...equipped('in-bag', 'ALL', 'PRACTICAL'), status: 'AVAILABLE' },
      equipped('odd-scope', 'SOMETHING_NEW', 'PRACTICAL'),
      equipped('odd-row', 'ALL', 'EXAMS' as BagRow),
    ];

    expect(unitsInAnotherRow(units, 'THEORETICAL', false, {})).toEqual([]);
  });

  it('reads a unit without scope as a general item, as Accounting does', () => {
    const units = [{ ...equipped('no-scope', 'ALL', 'PRACTICAL'), applicableChallengeScope: null }];

    expect(ids(unitsInAnotherRow(units, 'THEORETICAL', false, {}))).toEqual(['no-scope']);
  });

  it('leaves out an effect the challenge already takes from its own row', () => {
    const units = [
      equipped('practical-shield', 'ALL', 'PRACTICAL'),
      equipped('theory-shield', 'THEORETICAL_ONLY', 'THEORETICAL'),
    ];

    expect(unitsInAnotherRow(units, 'THEORETICAL', false, {})).toEqual([]);
  });

  it('names one unit per effect, the one the challenge would pick first', () => {
    const units = [
      { ...equipped('new', 'ALL', 'PRACTICAL'), createdDatetime: TUESDAY },
      equipped('old', 'ALL', 'PRACTICAL'),
    ];

    expect(ids(unitsInAnotherRow(units, 'THEORETICAL', false, {}))).toEqual(['old']);
  });

  it('names no more units than the free slots of the row the challenge uses', () => {
    const general = [
      equipped('shield', 'ALL', 'PRACTICAL'),
      equipped('xp', 'ALL', 'PRACTICAL', 'BOOST_XP'),
    ];
    const theory = (count: number): OwnedUnit[] =>
      Array.from({ length: count }, (_, i) =>
        equipped(`theory-${i}`, 'THEORETICAL_ONLY', 'THEORETICAL', `OTHER_${i}`),
      );

    // A row holds three units: with two taken, only one of the two would fit.
    expect(ids(unitsInAnotherRow([...general, ...theory(2)], 'THEORETICAL', false, {}))).toEqual([
      'shield',
    ]);
    expect(unitsInAnotherRow([...general, ...theory(3)], 'THEORETICAL', false, {})).toEqual([]);
  });

  it('names none when the cap is already full, and no more than the cap leaves room for', () => {
    const units = [
      equipped('shield', 'ALL', 'PRACTICAL'),
      equipped('xp', 'ALL', 'PRACTICAL', 'BOOST_XP'),
      equipped('theory', 'THEORETICAL_ONLY', 'THEORETICAL', 'BOOST_COINS'),
    ];

    expect(unitsInAnotherRow(units, 'THEORETICAL', false, { maxItems: 1 })).toEqual([]);
    expect(ids(unitsInAnotherRow(units, 'THEORETICAL', false, { maxItems: 2 }))).toEqual([
      'shield',
    ]);
  });
});
