import { describe, expect, it } from 'vitest';

import type {
  BackendCoinsMovement,
  BackendOwnMovement,
} from './accounting-http/backend-accounting.dto';
import type { BackendXpMovement } from './roadmap-http/roadmap-xp-api.service';
import { oldestStart, xpForPage } from './wallet-page';

const at = (time: string): string => `2026-10-07T${time}:00Z`;

const coins = (
  attempt: string,
  time: string,
  movementType: BackendCoinsMovement['movementType'] = 'CHALLENGE_CREDIT',
): BackendOwnMovement => ({
  resource: 'COINS',
  lives: null,
  item: null,
  transactionRef: null,
  coins: {
    id: `${attempt}-${time}`,
    amount: 20,
    balanceAfter: 20,
    movementType,
    sourceReferenceId: attempt,
    description: null,
    createdDatetime: at(time),
    reversionOfId: null,
    reversedByEntryId: null,
  },
});

const spentItem = (attempt: string, time: string): BackendOwnMovement => ({
  resource: 'ITEMS',
  coins: null,
  lives: null,
  transactionRef: `attempt:${attempt}`,
  item: {
    id: `item-${attempt}`,
    itemInstanceId: 'instance',
    itemName: 'Escudo',
    itemType: 'SHIELD',
    movementType: 'RESOLVED',
    remainingUsesAfter: 0,
    maxCharges: 1,
    challengeId: attempt,
    orderId: 'order',
    createdDatetime: at(time),
  },
});

const xp = (idAttempt: string, time: string, resultRevision = 1): BackendXpMovement => ({
  idAttempt,
  challengeId: null,
  nodeId: null,
  sectionId: null,
  roadmapId: null,
  xp: 50,
  countedInCourse: true,
  resultRevision,
  previousResultRevision: null,
  postPassRepeat: false,
  status: 'APPROVED',
  attemptNumber: 1,
  score: null,
  maxScore: null,
  requiredMinimumsMet: null,
  recordedAt: at(time),
});

const attempts = (shown: readonly BackendXpMovement[]): (string | null)[] =>
  shown.map(entry => entry.idAttempt);

describe('oldestStart', () => {
  it('is the last row of the page: the first entry of its oldest transaction', () => {
    expect(oldestStart([coins('b', '12:00'), coins('a', '10:00')])).toBe(Date.parse(at('10:00')));
    expect(oldestStart([])).toBeUndefined();
  });
});

describe('xpForPage', () => {
  const page = [coins('a', '12:00'), spentItem('b', '10:00')];
  const from = Date.parse(at('10:00'));
  const to = Date.parse(at('14:00'));

  it('joins the XP of a transaction of the page, whenever it was recorded', () => {
    const shown = xpForPage(page, [xp('A', '18:00'), xp('b', '09:00'), xp('z', '11:00')], null);

    expect(attempts(shown)).toEqual(['A', 'b']);
  });

  it('lists the XP alone on the page whose stretch holds it, the end excluded', () => {
    const history = [xp('newer', '14:00'), xp('here', '13:00'), xp('older', '09:59')];

    expect(attempts(xpForPage(page, history, { from, to }))).toEqual(['here']);
    expect(attempts(xpForPage(page, history, { to }))).toEqual(['here', 'older']);
    expect(attempts(xpForPage(page, history, { from }))).toEqual(['newer', 'here']);
  });

  it('does not repeat the XP of the transaction that closes the page before', () => {
    const before = [coins('before', '14:00')];

    expect(xpForPage(page, [xp('before', '13:59')], { from, to, before })).toEqual([]);
  });

  it('shows each XP on one page when the pages are read one after the other', () => {
    const newer = [coins('c', '16:00'), coins('d', '14:00')];
    const history = [xp('c', '16:01'), xp('alone-1', '15:00'), xp('alone-2', '11:00')];

    const first = xpForPage(newer, history, { from: oldestStart(newer) });
    const second = xpForPage(page, history, { to, before: [newer[1]] });

    expect(attempts(first)).toEqual(['c', 'alone-1']);
    expect(attempts(second)).toEqual(['alone-2']);
  });

  it('tells two rectifications of one attempt apart by time', () => {
    const fixed = [coins('a', '12:00', 'CHALLENGE_ADJUSTMENT_CREDIT')];

    const shown = xpForPage(fixed, [xp('a', '12:01', 2), xp('a', '20:00', 3)], null);

    expect(shown.map(entry => entry.resultRevision)).toEqual([2]);
  });
});
