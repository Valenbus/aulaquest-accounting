import { afterEach, describe, expect, it } from 'vitest';

import type { BackendInventoryItem } from './accounting-http/backend-accounting.dto';
import {
  hideAttemptItems,
  isAttemptItemsHidden,
  readAttemptItems,
  saveAttemptItems,
  stateOf,
} from './attempt-items';

function unit(
  id: string,
  status: BackendInventoryItem['status'],
  extra: Partial<BackendInventoryItem> = {},
): BackendInventoryItem {
  return {
    itemInstanceId: id,
    itemName: `Item ${id}`,
    itemType: 'SHIELD',
    applicableChallengeScope: 'ALL',
    usableInExams: true,
    status,
    createdDatetime: '2026-10-19T10:00:00Z',
    ...extra,
  };
}

describe('attempt items', () => {
  afterEach(() => sessionStorage.clear());

  it('tells whether the Motor took each confirmed item while the attempt runs', () => {
    const items = [
      unit('a', 'RESERVED'),
      unit('b', 'EQUIPPED'),
      unit('c', 'AVAILABLE'),
      unit('d', 'CONSUMED'),
    ];

    expect(stateOf({ id: 'a', name: 'A' }, items)).toBe('reserved');
    expect(stateOf({ id: 'b', name: 'B' }, items)).toBe('notTaken');
    expect(stateOf({ id: 'c', name: 'C' }, items)).toBe('notTaken');
    // Spent, or gone from the inventory: never told it stays equipped and unspent.
    expect(stateOf({ id: 'd', name: 'D' }, items)).toBe('spent');
    expect(stateOf({ id: 'gone', name: 'Gone' }, items)).toBe('spent');
  });

  it('keeps the entry items of each attempt for the tab', () => {
    expect(readAttemptItems('att-1')).toBeNull();

    saveAttemptItems('att-1', {
      items: [{ id: 'a', name: 'Escudo' }],
      courseId: 'c-1',
      challengeId: 'chal-1',
    });

    expect(readAttemptItems('att-1')).toEqual({
      items: [{ id: 'a', name: 'Escudo' }],
      courseId: 'c-1',
      challengeId: 'chal-1',
    });
    expect(readAttemptItems('att-2')).toBeNull();
  });

  it('ignores a stored value that is not an entry', () => {
    sessionStorage.setItem('educa_attempt_items:att-1', '[{"id":"a","name":"A"}]');
    expect(readAttemptItems('att-1')).toBeNull();

    sessionStorage.setItem(
      'educa_attempt_items:att-1',
      '{"items":[{"id":"a"},{"id":"b","name":"B"}],"courseId":7}',
    );
    expect(readAttemptItems('att-1')).toEqual({ items: [{ id: 'b', name: 'B' }] });
  });

  it('remembers for the tab that the student hid the items of an attempt', () => {
    expect(isAttemptItemsHidden('att-1')).toBe(false);

    hideAttemptItems('att-1');

    expect(isAttemptItemsHidden('att-1')).toBe(true);
    expect(isAttemptItemsHidden('att-2')).toBe(false);
  });
});
