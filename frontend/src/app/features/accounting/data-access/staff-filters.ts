import {
  MOVEMENT_FILTERS,
  applyFilter,
  staffMovementParts,
  type FilteredMovement,
  type MovementFilter,
  type MovementFilterParams,
  type StaffMovement,
} from './staff-economy';

/** Query params of the types picked: with several, a movement of any of them matches. */
export function typeParams(types: readonly MovementFilter[]): Record<string, string | string[]> {
  const filters = types.map((type): MovementFilterParams => MOVEMENT_FILTERS[type]);
  const resources = new Set(filters.flatMap(filter => filter.resource ?? []));
  const movementTypes = new Set(filters.flatMap(filter => filter.movement_type ?? []));
  return {
    ...(resources.size ? { resource: [...resources] } : {}),
    ...(movementTypes.size ? { movement_type: [...movementTypes] } : {}),
    ...(types.length > 1 ? { match: 'any' } : {}),
  };
}

/**
 * Whether only Mercado's sales can tell what these types show: a chest is paid as a purchase.
 * Both of them at once, or every movement of coins, take the two alike: Accounting answers alone.
 */
export function needsSalesToFilter(types: readonly MovementFilter[]): boolean {
  return !types.includes('coins') && types.includes('purchase') !== types.includes('chest');
}

/** Whether the server lists the transaction for this type alone. */
function matchesType(movement: StaffMovement, type: MovementFilter): boolean {
  const { resource, movement_type }: MovementFilterParams = MOVEMENT_FILTERS[type];
  return staffMovementParts(movement).some(
    part =>
      resource?.includes(part.resource.toUpperCase()) === true ||
      movement_type?.includes(part.movementType) === true,
  );
}

/**
 * The transactions of any of several types, in the order of the list. None picked is every type.
 * A transaction two types take shows once. The server answers the union of the types, so each
 * one only takes its own here: "Vidas" never lets a chest in beside "Compras".
 */
export function applyTypes(
  transactions: readonly StaffMovement[],
  types: readonly MovementFilter[],
  chestOrders: ReadonlySet<string>,
): FilteredMovement[] {
  if (types.length <= 1) return applyFilter(transactions, types[0] ?? 'all', chestOrders);
  const shown = new Map<string, FilteredMovement>();
  for (const type of types) {
    const own = transactions.filter(movement => matchesType(movement, type));
    for (const item of applyFilter(own, type, chestOrders)) {
      if (!shown.has(item.movement.id)) shown.set(item.movement.id, item);
    }
  }
  return transactions.flatMap(movement => shown.get(movement.id) ?? []);
}

/** Which side of the coins ledger a transaction is on; labels are `…staffEconomy.filters.direction.*`. */
export type MovementDirection = 'all' | 'credit' | 'debit';
export const MOVEMENT_DIRECTIONS: readonly MovementDirection[] = ['all', 'credit', 'debit'];

/** Amount filter in absolute coins; an unset bound leaves that side open. */
export interface AmountRange {
  min: number | null;
  max: number | null;
}

/** No direction and no range: every transaction stays. */
export const OPEN_AMOUNT_RANGE: AmountRange = { min: null, max: null };

/**
 * Signed coins amount of a transaction: what its amount column shows.
 * Null when it moved no coins (e.g. a lost life), or when the amount is unknown.
 */
export function coinsAmountOf(item: FilteredMovement): number | null {
  return item.amounts.find(part => part.resource === 'coins')?.amount ?? null;
}

/** Most coins an entry holds (DECIMAL(12,2) in Accounting): a larger bound is a 400. */
const LARGEST_AMOUNT = 9_999_999_999.99;

/**
 * Query params of the direction and the range. Accounting compares them with the net coins of the
 * transaction, and a transaction without coins passes neither.
 */
export function coinsParams(
  direction: MovementDirection,
  { min, max }: AmountRange,
): Record<string, string | number> {
  return {
    ...(direction === 'all' ? {} : { direction }),
    ...(min === null ? {} : { min_amount: Math.min(min, LARGEST_AMOUNT) }),
    ...(max === null ? {} : { max_amount: Math.min(max, LARGEST_AMOUNT) }),
  };
}

/** A number of coins as typed: digits of a whole amount. */
const AMOUNT_TEXT = /^\d+$/;

/**
 * Parses what the person typed: empty → null (that side is open); not a whole number of 0 or more →
 * undefined (invalid). Coins are whole integer amounts; decimals and thousands separators are rejected.
 */
export function parseAmountBound(text: string): number | null | undefined {
  const clean = text.trim();
  if (!clean) return null;
  if (!AMOUNT_TEXT.test(clean)) return undefined;
  const value = Number(clean);
  return Number.isSafeInteger(value) ? value : undefined;
}

/** Null when ok; 'invalid' when a bound is not a number of 0 or more; 'order' when min > max. */
export function amountRangeProblem(min: string, max: string): null | 'invalid' | 'order' {
  const low = parseAmountBound(min);
  const high = parseAmountBound(max);
  if (low === undefined || high === undefined) return 'invalid';
  return low !== null && high !== null && low > high ? 'order' : null;
}

/** The range of two typed bounds; open on both sides while they have a problem. */
export function amountRangeOf(min: string, max: string): AmountRange {
  if (amountRangeProblem(min, max)) return OPEN_AMOUNT_RANGE;
  return { min: parseAmountBound(min) ?? null, max: parseAmountBound(max) ?? null };
}
