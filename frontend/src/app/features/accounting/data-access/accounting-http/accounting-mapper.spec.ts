import type { StudentLevel } from '../../../roadmap/data-access/roadmap/roadmap.models';
import { CourseRef } from '../accounting.models';
import {
  backendItemsToAccountingItems,
  itemsByStatus,
  toCourseAccounting,
  unknownScopes,
} from './accounting-mapper';
import { BackendAccountState, BackendInventoryItem } from './backend-accounting.dto';

const instance = (
  id: string,
  overrides: Partial<BackendInventoryItem> = {},
): BackendInventoryItem => ({
  itemInstanceId: id,
  catalogItemId: 'cat-shield',
  itemName: 'Escudo',
  itemType: 'SHIELD',
  itemEffect: 'ABSORB_FAILURE',
  applicableChallengeScope: 'ALL',
  usableInExams: true,
  status: 'AVAILABLE',
  createdDatetime: '2026-09-26T00:00:00Z',
  maxCharges: 2,
  remainingUses: 2,
  ...overrides,
});

const ACCOUNT: BackendAccountState = {
  availableBalance: 120,
  totalBalance: 150,
  reservedBalance: 30,
  currentLives: 2,
  maxLives: 4,
  reservedLives: 1,
  totalLivesLost: 3,
  isActive: true,
};

const COURSE: CourseRef = {
  courseId: 'c-1',
  courseName: 'Course',
  backpack: { emblemText: 'CO' },
};

describe('backendItemsToAccountingItems', () => {
  it('groups units of the same catalog item, with their scope, effect and charges', () => {
    const items = backendItemsToAccountingItems([instance('i-1'), instance('i-2')]);

    expect(items).toEqual([
      {
        id: 'cat-shield:2',
        name: 'Escudo',
        art: { kind: 'shield', tier: 2 },
        kind: 'SHIELD',
        effect: 'ABSORB_FAILURE',
        scope: 'ALL',
        quantity: 2,
        maxCharges: 2,
        remainingUses: 2,
        instanceIds: ['i-1', 'i-2'],
        instanceCreated: { 'i-1': '2026-09-26T00:00:00Z', 'i-2': '2026-09-26T00:00:00Z' },
      },
    ]);
  });

  it('keeps when each grouped unit was bought, so the backpack knows which one a challenge uses first', () => {
    const [item] = backendItemsToAccountingItems([
      instance('i-1', { createdDatetime: '2026-10-20T10:00:00Z' }),
      instance('i-2', { createdDatetime: '2026-10-19T10:00:00Z' }),
    ]);

    expect(item.instanceCreated).toEqual({
      'i-1': '2026-10-20T10:00:00Z',
      'i-2': '2026-10-19T10:00:00Z',
    });
  });

  it('keeps the row of each equipped unit, since units of one item can sit in different rows', () => {
    const [item] = backendItemsToAccountingItems([
      instance('i-1', { status: 'EQUIPPED', equippedRow: 'PRACTICAL' }),
      instance('i-2', { status: 'EQUIPPED', equippedRow: 'THEORETICAL' }),
      instance('i-3', { status: 'EQUIPPED', equippedRow: null }),
    ]);

    expect(item.quantity).toBe(3);
    expect(item.instanceRows).toEqual({ 'i-1': 'PRACTICAL', 'i-2': 'THEORETICAL' });
  });

  it('drops a row outside the closed set, so an older or newer Accounting cannot break the backpack', () => {
    const [item] = backendItemsToAccountingItems([
      instance('i-1', { status: 'EQUIPPED', equippedRow: 'PRACTICAL' }),
      instance('i-2', {
        status: 'EQUIPPED',
        equippedRow: 'ACCESSORY' as BackendInventoryItem['equippedRow'],
      }),
    ]);

    expect(item.quantity).toBe(2);
    expect(item.instanceRows).toEqual({ 'i-1': 'PRACTICAL' });
  });

  it('gives no rows to units that are not equipped', () => {
    const [item] = backendItemsToAccountingItems([instance('i-1'), instance('i-2')]);

    expect(item.instanceRows).toBeUndefined();
  });

  it('keeps the dates of the later units when the first one of the group came without one', () => {
    const { createdDatetime: _undated, ...first } = instance('i-1');
    const [item] = backendItemsToAccountingItems([
      first,
      instance('i-2', { createdDatetime: '2026-10-19T10:00:00Z' }),
    ]);

    expect(item.instanceCreated).toEqual({ 'i-2': '2026-10-19T10:00:00Z' });
  });

  it('keeps apart units of the same item with different charges left', () => {
    const items = backendItemsToAccountingItems([
      instance('i-1'),
      instance('i-2', { remainingUses: 1 }),
    ]);

    expect(items.map(i => [i.remainingUses, i.quantity])).toEqual([
      [2, 1],
      [1, 1],
    ]);
  });

  it('maps durationMinutes and expiresAt and keeps apart activated TTL items with different expirations', () => {
    const items = backendItemsToAccountingItems([
      instance('i-1', {
        durationMinutes: 60,
        expiresAt: null,
        remainingUses: undefined,
        maxCharges: undefined,
      }),
      instance('i-2', {
        durationMinutes: 60,
        expiresAt: null,
        remainingUses: undefined,
        maxCharges: undefined,
      }),
      instance('i-3', {
        durationMinutes: 60,
        expiresAt: '2026-11-22T20:00:00Z',
        remainingUses: undefined,
        maxCharges: undefined,
      }),
      instance('i-4', {
        durationMinutes: 60,
        expiresAt: '2026-11-22T21:00:00Z',
        remainingUses: undefined,
        maxCharges: undefined,
      }),
    ]);

    expect(items.length).toBe(3);
    expect(items[0].quantity).toBe(2);
    expect(items[0].durationMinutes).toBe(60);
    expect(items[0].expiresAt).toBeNull();
    expect(items[1].quantity).toBe(1);
    expect(items[1].expiresAt).toBe('2026-11-22T20:00:00Z');
    expect(items[2].quantity).toBe(1);
    expect(items[2].expiresAt).toBe('2026-11-22T21:00:00Z');
  });

  it('draws each unit with the icon the professor chose and keeps differently drawn units apart', () => {
    const items = backendItemsToAccountingItems([
      instance('i-1', { iconShape: 3, iconVariant: 'azure' }),
      instance('i-2', { iconShape: 3, iconVariant: 'azure' }),
      instance('i-3', { iconShape: 1, iconVariant: 'crimson' }),
      instance('i-4'),
    ]);

    expect(items.map(i => [i.art, i.quantity])).toEqual([
      [{ kind: 'shield', tier: 3, variant: 'azure' }, 2],
      [{ kind: 'shield', tier: 1, variant: 'crimson' }, 1],
      [{ kind: 'shield', tier: 2 }, 1],
    ]);
  });

  it('leaves out an item without a scope, which Accounting never sends', () => {
    const missing = null as unknown as BackendInventoryItem['applicableChallengeScope'];

    expect(
      backendItemsToAccountingItems([instance('i-1', { applicableChallengeScope: missing })]),
    ).toEqual([]);
  });

  it('leaves out an item with a scope outside the closed set and names that scope once', () => {
    const odd = 'EXAMS_ONLY' as BackendInventoryItem['applicableChallengeScope'];
    const instances = [
      instance('i-1', { applicableChallengeScope: odd }),
      instance('i-2', { applicableChallengeScope: odd, catalogItemId: 'other' }),
      instance('i-3', { applicableChallengeScope: 'PRACTICAL_ONLY', catalogItemId: 'kept' }),
    ];

    expect(backendItemsToAccountingItems(instances).map(i => i.scope)).toEqual(['PRACTICAL_ONLY']);
    expect(unknownScopes(instances)).toEqual(['EXAMS_ONLY']);
    const missing = null as unknown as BackendInventoryItem['applicableChallengeScope'];
    expect(unknownScopes([instance('i-4', { applicableChallengeScope: missing })])).toEqual([
      'null',
    ]);
  });

  it('reads the old NO_EXAMS scope as unknown, since Accounting no longer stores it', () => {
    const old = 'NO_EXAMS' as BackendInventoryItem['applicableChallengeScope'];

    expect(
      backendItemsToAccountingItems([instance('i-1', { applicableChallengeScope: old })]),
    ).toEqual([]);
    expect(unknownScopes([instance('i-1', { applicableChallengeScope: old })])).toEqual([
      'NO_EXAMS',
    ]);
  });

  it('keeps an item out of exams apart from the same item that goes into them', () => {
    const items = backendItemsToAccountingItems([
      instance('i-1', { usableInExams: true }),
      instance('i-2', { usableInExams: false }),
      instance('i-3'),
    ]);

    expect(items.map(item => [item.instanceIds, item.usableInExams])).toEqual([
      [['i-1', 'i-3'], undefined],
      [['i-2'], false],
    ]);
  });

  it('groups by type and name when the catalog id is missing, with a default sprite', () => {
    const items = backendItemsToAccountingItems([
      instance('i-1', { catalogItemId: undefined, itemType: 'MYSTERY', itemName: 'Misterio' }),
    ]);

    expect(items.map(i => [i.id, i.art.kind])).toEqual([['MYSTERY:Misterio:2', 'chest']]);
  });
});

describe('itemsByStatus', () => {
  it('splits the inventory by state and leaves consumed units out', () => {
    const split = itemsByStatus([
      instance('a'),
      instance('e', { status: 'EQUIPPED' }),
      instance('r', { status: 'RESERVED' }),
      instance('c', { status: 'CONSUMED', remainingUses: 0 }),
    ]);

    expect(split.available.flatMap(i => i.instanceIds)).toEqual(['a']);
    expect(split.equipped.flatMap(i => i.instanceIds)).toEqual(['e']);
    expect(split.reserved.flatMap(i => i.instanceIds)).toEqual(['r']);
  });
});

/** Level of a student as Roadmap answers it: the thresholds, not a progress. */
const LEVEL: StudentLevel = {
  level: 3,
  totalXp: 1250,
  currentLevelXp: 1200,
  nextLevelXp: 2200,
  xpToNextLevel: 950,
  maxLevel: false,
};

describe('toCourseAccounting', () => {
  it('takes balance, lives and max lives from the account state', () => {
    const course = toCourseAccounting(COURSE, ACCOUNT, [], LEVEL);

    expect(course.courseId).toBe('c-1');
    expect(course.courseName).toBe('Course');
    expect(course.backpack).toEqual({ emblemText: 'CO' });
    expect(course.coins).toBe(120);
    expect(course.lives).toBe(2);
    expect(course.maxLives).toBe(4);
  });

  it('takes the level from Roadmap and the bar from its thresholds', () => {
    const course = toCourseAccounting(COURSE, ACCOUNT, [], LEVEL);

    expect(course.totalXp).toBe(1250);
    expect(course.level).toBe(3);
    // 1250 of a level that spans 1200 to 2200: 50 of 1000.
    expect(course.currentXp).toBe(50);
    expect(course.levelXp).toBe(1000);
    expect(course.xpUnavailable).toBeUndefined();
  });

  it('fills the bar on the last level of the curve, which has no next threshold', () => {
    const top: StudentLevel = {
      level: 10,
      totalXp: 13000,
      currentLevelXp: 12000,
      nextLevelXp: null,
      xpToNextLevel: null,
      maxLevel: true,
    };

    const course = toCourseAccounting(COURSE, ACCOUNT, [], top);

    expect(course.currentXp).toBe(1000);
    expect(course.levelXp).toBe(1000);
  });

  it('marks the XP as unavailable when Roadmap did not answer', () => {
    expect(toCourseAccounting(COURSE, ACCOUNT, [], null).xpUnavailable).toBe(true);
  });

  it('places each item by its state', () => {
    const course = toCourseAccounting(
      COURSE,
      ACCOUNT,
      [instance('a'), instance('e', { status: 'EQUIPPED' }), instance('r', { status: 'RESERVED' })],
      LEVEL,
    );

    expect(course.unlockedItems.map(i => i.instanceIds)).toEqual([['a']]);
    expect(course.equippedItems.map(i => i.instanceIds)).toEqual([['e']]);
    expect(course.reservedItems.map(i => i.instanceIds)).toEqual([['r']]);
  });
});
