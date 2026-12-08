import { describe, expect, it } from 'vitest';

import type { BackendItemMovement } from './accounting-http/backend-accounting.dto';
import { toItemLedgerEntries, withItemOrigins } from './item-ledger';

function movement(overrides: Partial<BackendItemMovement>): BackendItemMovement {
  return {
    id: 'm-1',
    itemInstanceId: 'i-1',
    itemName: 'Escudo',
    itemType: 'SHIELD',
    movementType: 'ACQUIRED',
    remainingUsesAfter: 2,
    maxCharges: 2,
    challengeId: null,
    orderId: 'o-1',
    createdDatetime: '2026-10-27T10:15:00Z',
    ...overrides,
  };
}

describe('toItemLedgerEntries', () => {
  it('reads a purchase as one more unit, with the art of the item', () => {
    expect(toItemLedgerEntries([movement({})])[0]).toEqual({
      id: 'm-1',
      kindKey: 'accounting.itemLedger.kinds.ACQUIRED',
      type: 'ACQUIRED',
      purchase: true,
      itemName: 'Escudo',
      art: { kind: 'shield', tier: 2 },
      amount: 1,
      unit: 'unit',
      orderId: 'o-1',
      transactionRef: 'order:o-1',
      usesLeft: 2,
      maxUses: 2,
      occurredAt: new Date('2026-10-27T10:15:00Z'),
    });
  });

  it('names an item after the auction, the goal or the chest it came from', () => {
    const [chest, plain] = withItemOrigins(
      toItemLedgerEntries([movement({ orderId: 'O-1' }), movement({ id: 'm-2', orderId: 'o-2' })]),
      new Map([['o-1', 'chest' as const]]),
    );
    expect(chest.kindKey).toBe('accounting.itemLedger.kinds.CHEST');
    expect(plain.kindKey).toBe('accounting.itemLedger.kinds.ACQUIRED');
  });

  it('joins a charge to the attempt that moved it, and a revocation to its order', () => {
    const [used, revoked] = toItemLedgerEntries([
      movement({ movementType: 'RESOLVED', challengeId: 'A-1' }),
      movement({ movementType: 'REVOKED' }),
    ]);
    expect(used.transactionRef).toBe('attempt:a-1');
    expect(revoked.transactionRef).toBe('undo:o-1');
  });

  it.each([
    ['REVOKED', -1, 'unit'],
    ['RESOLVED', -1, 'use'],
    ['CHARGE_RESTORED', 1, 'use'],
    ['RECTIFICATION_SPENT', -1, 'use'],
    ['RECTIFICATION_RESTORED', 1, 'use'],
  ] as const)('counts %s as %i %s', (movementType, amount, unit) => {
    const [entry] = toItemLedgerEntries([movement({ movementType })]);
    expect(entry).toMatchObject({ amount, unit, purchase: false });
  });

  it('names a type it does not know without inventing an amount', () => {
    const [entry] = toItemLedgerEntries([
      movement({ movementType: 'NEW_TYPE' as BackendItemMovement['movementType'] }),
    ]);
    expect(entry).toMatchObject({ kindKey: 'accounting.itemLedger.kinds.other', amount: null });
  });

  it('keeps the order of the backend', () => {
    const rows = toItemLedgerEntries([movement({ id: 'new' }), movement({ id: 'old' })]);
    expect(rows.map(row => row.id)).toEqual(['new', 'old']);
  });
});
