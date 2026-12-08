import { describe, expect, it } from 'vitest';

import type { BackendLivesMovement } from './accounting-http/backend-accounting.dto';
import { lostALife } from './attempt-rewards';

function movement(
  movementType: string,
  sourceReferenceId: string | null,
  quantity = movementType === 'CHALLENGE_DEDUCT' ? -1 : 1,
): BackendLivesMovement {
  return {
    id: `m-${movementType}-${sourceReferenceId}`,
    quantity,
    livesAfter: 2,
    movementType: movementType as BackendLivesMovement['movementType'],
    sourceReferenceId,
    description: null,
    createdDatetime: '2026-10-30T07:45:54Z',
    reversionOfId: null,
    reversedByEntryId: null,
  };
}

describe('lostALife', () => {
  it('finds the deduction of this attempt only', () => {
    expect(lostALife([movement('CHALLENGE_DEDUCT', 'att-1')], 'att-1')).toBe(true);
    expect(lostALife([movement('CHALLENGE_DEDUCT', 'att-2')], 'att-1')).toBe(false);
    expect(lostALife([movement('INITIAL_CREDIT', 'att-1')], 'att-1')).toBe(false);
    expect(lostALife(undefined, 'att-1')).toBe(false);
  });

  it('follows the corrections of the professor on the same attempt', () => {
    const deduct = movement('CHALLENGE_DEDUCT', 'att-1');

    expect(lostALife([deduct, movement('LIFE_REVERSAL', 'att-1')], 'att-1')).toBe(false);
    expect(
      lostALife([deduct, movement('CHALLENGE_LOSS_ADJUSTMENT_CREDIT', 'att-1')], 'att-1'),
    ).toBe(false);
    expect(lostALife([movement('CHALLENGE_LOSS_ADJUSTMENT_DEBIT', 'att-1', -1)], 'att-1')).toBe(
      true,
    );
  });
});
