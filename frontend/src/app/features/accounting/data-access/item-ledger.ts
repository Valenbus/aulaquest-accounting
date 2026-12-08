import type { BackendItemMovement } from './accounting-http/backend-accounting.dto';
import { itemArt } from './item-art';
import type { ItemArt } from './item-art';
import { phaseOf, transactionRef, type OrderOrigin } from './movement-transactions';

/** What a movement counts: whole items (bought, revoked) or the charges of one item. */
export type ItemLedgerUnit = 'unit' | 'use';

/** One row of the item ledger. The `id` only tells the rows apart for the view. */
export interface ItemLedgerEntry {
  id: string;
  /** i18n key of what happened: "Compra", "Uso en desafío"... */
  kindKey: string;
  /** Ledger type, e.g. `ACQUIRED`; missing in rows built by hand. */
  type?: string;
  /** True for a purchase, the one movement drawn in the colour of the coins it cost. */
  purchase: boolean;
  itemName: string;
  art: ItemArt;
  /** Signed change in `unit`s; null for a type the front does not know yet. */
  amount: number | null;
  unit: ItemLedgerUnit;
  /**
   * Mercado order the item came from. The coins debit of the purchase keeps the same one, so the
   * two are one transaction. Never shown.
   */
  orderId: string | null;
  /**
   * Transaction of the movement (see `transactionRef`): the order of a purchase or a refund, the
   * attempt that spent or gave back a charge. Never shown.
   */
  transactionRef?: string | null;
  /** Charges the item had left after the movement. */
  usesLeft: number;
  /** Charges the item was bought with. */
  maxUses: number;
  occurredAt: Date;
}

interface ItemMovementMeaning {
  kindKey: string;
  amount: number;
  unit: ItemLedgerUnit;
}

/**
 * Meaning of each type the endpoint lists. Exhaustive over the known types, so a type added to
 * the DTO does not compile until it has one. Each row is one item, or one charge of it.
 */
export const ITEM_MOVEMENT_MEANINGS: Readonly<
  Record<BackendItemMovement['movementType'], ItemMovementMeaning>
> = {
  ACQUIRED: { kindKey: 'accounting.itemLedger.kinds.ACQUIRED', amount: 1, unit: 'unit' },
  REVOKED: { kindKey: 'accounting.itemLedger.kinds.REVOKED', amount: -1, unit: 'unit' },
  RESOLVED: { kindKey: 'accounting.itemLedger.kinds.RESOLVED', amount: -1, unit: 'use' },
  CHARGE_RESTORED: {
    kindKey: 'accounting.itemLedger.kinds.CHARGE_RESTORED',
    amount: 1,
    unit: 'use',
  },
  RECTIFICATION_SPENT: {
    kindKey: 'accounting.itemLedger.kinds.RECTIFICATION_SPENT',
    amount: -1,
    unit: 'use',
  },
  RECTIFICATION_RESTORED: {
    kindKey: 'accounting.itemLedger.kinds.RECTIFICATION_RESTORED',
    amount: 1,
    unit: 'use',
  },
};

/** Name of a movement whose type the front does not know yet: Accounting can send a new one. */
export const UNKNOWN_ITEM_MOVEMENT_KEY = 'accounting.itemLedger.kinds.other';

/** Rows of the ledger, in the order the backend sends them (newest first). */
export function toItemLedgerEntries(movements: readonly BackendItemMovement[]): ItemLedgerEntry[] {
  return movements.map(movement => {
    const meaning = Object.hasOwn(ITEM_MOVEMENT_MEANINGS, movement.movementType)
      ? ITEM_MOVEMENT_MEANINGS[movement.movementType]
      : null;
    return {
      id: movement.id,
      kindKey: meaning?.kindKey ?? UNKNOWN_ITEM_MOVEMENT_KEY,
      type: movement.movementType,
      purchase: movement.movementType === 'ACQUIRED',
      itemName: movement.itemName,
      art: itemArt(movement.itemType, movement.maxCharges),
      amount: meaning?.amount ?? null,
      unit: meaning?.unit ?? 'unit',
      orderId: movement.orderId || null,
      // A purchase and its revocation name the order; a charge, the attempt that moved it.
      transactionRef: transactionRef(
        phaseOf(movement.movementType),
        movement.movementType === 'ACQUIRED' || movement.movementType === 'REVOKED'
          ? movement.orderId
          : movement.challengeId,
      ),
      usesLeft: movement.remainingUsesAfter,
      maxUses: movement.maxCharges,
      occurredAt: new Date(movement.createdDatetime),
    };
  });
}

/** Name of an item received from each origin that is not a plain purchase. */
const ORIGIN_KIND_KEYS: Readonly<Partial<Record<OrderOrigin, string>>> = {
  auction: 'accounting.itemLedger.kinds.AUCTION',
  goal: 'accounting.itemLedger.kinds.GOAL',
  chest: 'accounting.itemLedger.kinds.CHEST',
};

/**
 * The items received from an auction, a collective goal or a chest, named after it instead of
 * "Compra". `origins` maps an order (lower case) to its origin; an order it does not know stays a
 * purchase.
 */
export function withItemOrigins(
  entries: readonly ItemLedgerEntry[],
  origins: ReadonlyMap<string, OrderOrigin>,
): ItemLedgerEntry[] {
  return entries.map(entry => {
    const origin =
      entry.purchase && entry.orderId ? origins.get(entry.orderId.toLowerCase()) : undefined;
    const kindKey = origin ? ORIGIN_KIND_KEYS[origin] : undefined;
    return kindKey ? { ...entry, kindKey } : entry;
  });
}
