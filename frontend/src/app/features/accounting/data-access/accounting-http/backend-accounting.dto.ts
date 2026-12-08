/**
 * Backend DTOs for the Accounting microservice (`tpi-accounting`, base `/api/accounting`).
 * camelCase as the backend speaks it. Accounting returns its records as-is, without the
 * `ApiResponse<T>` envelope, so these types describe the raw response bodies.
 */

/** Balance and lives of one student account in one course (`AccountStateResponse`). */
export interface BackendAccountState {
  availableBalance: number;
  totalBalance: number;
  reservedBalance: number;
  currentLives: number;
  /** Maximum lives in this course (PAR-12), defined by Backoffice. */
  maxLives: number;
  reservedLives: number;
  totalLivesLost: number;
  /**
   * Always `true` on `GET .../accounts/me`: a closed account answers 409
   * `ACCOUNTING_ACCOUNT_INACTIVE` there instead (tpi-accounting#228).
   */
  isActive: boolean;
}

/** Challenges an item applies to (`ApplicableChallengeScope`). */
export type BackendChallengeScope = 'ALL' | 'PRACTICAL_ONLY' | 'THEORETICAL_ONLY';

/** Lifecycle of one item instance (`ItemStatus`). */
export type BackendItemStatus = 'AVAILABLE' | 'EQUIPPED' | 'RESERVED' | 'CONSUMED';

/**
 * Rows of the backpack (`EquipmentRow`, tpi-accounting#395). The row a unit is equipped in
 * decides which challenges use it, so it is part of the contract and not a choice of this screen.
 * - `PRACTICAL` / `THEORETICAL`: challenges of that kind.
 * - `ALL_CHALLENGES`: practical and theoretical challenges; it takes only general (`ALL`) items.
 * In any row, an exam takes the unit only when `usableInExams` is true (tpi-accounting#470).
 */
export const BACKEND_EQUIPMENT_ROWS = ['PRACTICAL', 'THEORETICAL', 'ALL_CHALLENGES'] as const;

/** Row a unit is equipped in. */
export type BackendEquipmentRow = (typeof BACKEND_EQUIPMENT_ROWS)[number];

/**
 * One owned item instance (`InventoryItemResponse`). Each purchased unit is its own row.
 * `itemType` is an open catalog value such as `SHIELD`, `BOOST_XP`, `LIFE` or `LOOT_CHEST`.
 */
export interface BackendInventoryItem {
  itemInstanceId: string;
  itemName: string;
  itemType: string;
  status: BackendItemStatus;
  createdDatetime: string;
  // Sent by Accounting since tpi-accounting#173; optional so readers written before stay valid.
  /** Id of the item in the Mercado catalog. */
  catalogItemId?: string;
  /** What the item does, e.g. `ABSORB_FAILURE`; open catalog value. */
  itemEffect?: string | null;
  /** Challenges the item applies to; Accounting always sends it (tpi-accounting#470). */
  applicableChallengeScope: BackendChallengeScope;
  /**
   * Whether the item also goes into exams (tpi-accounting#470): `true` means "exams too", never
   * "only exams"; `false` keeps it out of every exam. Accounting always sends it.
   */
  usableInExams: boolean;
  /** Uses each instance was created with. */
  maxCharges?: number;
  /** Uses left before the instance is consumed. */
  remainingUses?: number;
  /** Expiration timestamp for time-based items; null while the item was never equipped. */
  expiresAt?: string | null;
  /** Duration in minutes for time-based items; null for items with charges. */
  durationMinutes?: number | null;
  /** Row the instance is equipped in; `null` when it is not equipped (tpi-accounting#395). */
  equippedRow?: BackendEquipmentRow | null;
  // Sent by Accounting since tpi-accounting#390; null on items bought before it or without a choice.
  /** Icon shape the professor chose in Mercado (1 to 4 on a shield, 1 to 3 on a boost). */
  iconShape?: number | null;
  /** Icon colour the professor chose in Mercado, one of the `GenericItemIcon` variants. */
  iconVariant?: string | null;
}

/** Inventory of one student in one course (`InventoryResponse`). */
export interface BackendInventory {
  items: BackendInventoryItem[];
}

/**
 * One item instance of the equipment summary (`EquipSummaryItem`): the same fields as the
 * inventory, without the creation date.
 */
export type BackendEquipSummaryItem = Omit<BackendInventoryItem, 'createdDatetime'>;

/** Page envelope shared by every Accounting history endpoint (zero-based `page`). */
export interface BackendHistoryPage<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
}

/** Kinds of coins movement (`CoinMovementType`). */
export type BackendCoinMovementType =
  | 'CHALLENGE_CREDIT'
  /** Bonus of an approved challenge, after its `CHALLENGE_CREDIT` (tpi-accounting#591). */
  | 'CHALLENGE_BONUS_CREDIT'
  | 'DIRECT_PURCHASE_DEBIT'
  | 'AUCTION_WIN_DEBIT'
  /** A losing bid of an auction where the losing bids pay (tpi-accounting#453). */
  | 'AUCTION_LOSING_BID_DEBIT'
  | 'COLLECTIVE_PURCHASE_DEBIT'
  | 'COLLECTIVE_FORFEIT_DEBIT'
  | 'CHALLENGE_ADJUSTMENT_CREDIT'
  | 'CHALLENGE_ADJUSTMENT_DEBIT'
  /** The prize of the chest minigame of the map, by attempt: it joins nothing. */
  | 'CHEST_REWARD_CREDIT'
  /** The coins a store chest gave, in the Mercado order that bought it (tpi-accounting#419). */
  | 'CHEST_COIN_PRIZE_CREDIT'
  | 'COINS_REVERSAL'
  /** A professor of the cohort or an admin credited or debited coins by hand. */
  | 'MANUAL_GRANT_CREDIT'
  | 'MANUAL_GRANT_DEBIT'
  // Legacy: casino feature removed; historical movements only.
  | 'CASINO_BUY_IN_DEBIT'
  | 'CASINO_PAYOUT_CREDIT';

/** One immutable coins ledger entry (`LedgerEntryView`). */
export interface BackendCoinsMovement {
  id: string;
  /** Signed coin delta: positive for credits, negative for debits (assumed by UI totals). */
  amount: number;
  balanceAfter: number;
  movementType: BackendCoinMovementType;
  sourceReferenceId: string | null;
  description: string | null;
  createdDatetime: string;
  reversionOfId: string | null;
  reversedByEntryId: string | null;
}

/** Kinds of lives movement (`LifeMovementType`). */
export type BackendLifeMovementType =
  | 'INITIAL_CREDIT'
  | 'CHALLENGE_DEDUCT'
  | 'CHALLENGE_RECOVERY_CREDIT'
  | 'LIFE_PURCHASE_CREDIT'
  | 'CHALLENGE_LOSS_ADJUSTMENT_DEBIT'
  | 'CHALLENGE_LOSS_ADJUSTMENT_CREDIT'
  | 'CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT'
  | 'CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT'
  | 'LIFE_REVERSAL';

/** Entries Accounting writes when a professor rectifies a grade, in either ledger. */
export const GRADE_CORRECTION_TYPES: ReadonlySet<
  BackendCoinMovementType | BackendLifeMovementType
> = new Set<BackendCoinMovementType | BackendLifeMovementType>([
  'CHALLENGE_ADJUSTMENT_CREDIT',
  'CHALLENGE_ADJUSTMENT_DEBIT',
  'CHALLENGE_LOSS_ADJUSTMENT_DEBIT',
  'CHALLENGE_LOSS_ADJUSTMENT_CREDIT',
  'CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT',
  'CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT',
]);

/** One immutable lives ledger entry (`LivesLedgerEntryView`). */
export interface BackendLivesMovement {
  id: string;
  /** Signed lives delta: positive for credits/recovery, negative for deductions (assumed by UI totals). */
  quantity: number;
  livesAfter: number;
  movementType: BackendLifeMovementType;
  sourceReferenceId: string | null;
  description: string | null;
  createdDatetime: string;
  reversionOfId: string | null;
  reversedByEntryId: string | null;
}

/** Kinds of item movement the ledger lists (`ItemTransitionType`, without the internal ones). */
export type BackendItemMovementType =
  | 'ACQUIRED'
  | 'REVOKED'
  | 'RESOLVED'
  | 'CHARGE_RESTORED'
  | 'RECTIFICATION_SPENT'
  | 'RECTIFICATION_RESTORED';

/** One entry of the item ledger (`ItemMovementEntryResponse`). */
export interface BackendItemMovement {
  id: string;
  itemInstanceId: string;
  itemName: string;
  itemType: string;
  movementType: BackendItemMovementType;
  chargeSpent?: boolean | null;
  remainingUsesAfter: number;
  maxCharges: number;
  /** Attempt that caused it; null in `ACQUIRED` and `REVOKED`. */
  challengeId: string | null;
  orderId: string;
  createdDatetime: string;
}

/**
 * One row of `GET .../accounts/me/movements`: the entry its own history returns, in the field its
 * `resource` names.
 */
export interface BackendOwnMovement {
  resource: 'COINS' | 'LIVES' | 'ITEMS';
  coins: BackendCoinsMovement | null;
  lives: BackendLivesMovement | null;
  item: BackendItemMovement | null;
  /** Transaction of the movement; null on one that joins nothing. */
  transactionRef: string | null;
}

/**
 * Totals of one student (`StudentEconomySummaryResponse`): the sums are of the window asked for,
 * the balances and lives of now. A reversal counts on the side of what it reverses, so a sum can
 * be negative when the original is older than the window.
 */
export interface BackendStudentEconomySummary {
  totalBalance: number;
  reservedBalance: number;
  availableBalance: number;
  coinsEarned: number;
  /** A positive amount, net of refunds. */
  coinsSpent: number;
  /** Lives lost, less the losses undone. */
  livesLost: number;
  currentLives: number;
  active: boolean;
}

/** Item history row, ADMIN only (`ItemHistoryEntryResponse`). */
export interface BackendItemHistoryEntry {
  itemInstanceId: string;
  itemName: string;
  itemType: string;
  status: BackendItemStatus;
  orderId: string;
  consumedChallengeId: string | null;
  consumedDatetime: string | null;
  createdDatetime: string;
}

/** One instance of the selection and the row it goes in (`EquipSelectionItem`). */
export interface BackendEquipSelectionItem {
  itemInstanceId: string;
  row: BackendEquipmentRow;
}

/**
 * Body of the equipment selection (`EquipSelectionRequest`): the complete selection, so what
 * is listed ends up EQUIPPED in its row and what is equipped and not listed is unequipped. An
 * equipped instance listed in another row moves without being unequipped. At most 50 items.
 */
export interface BackendEquipSelectionRequest {
  items: BackendEquipSelectionItem[];
}

/** Why one selected instance could not be equipped (`ItemRejectionReason`). */
export type BackendItemRejectionReason =
  | 'ITEM_NOT_AVAILABLE'
  | 'ITEM_NOT_OWNED_BY_STUDENT'
  | 'PURCHASE_NOT_CONFIRMED'
  | 'ROW_NOT_ALLOWED'
  | 'DUPLICATE_EFFECT_IN_ROW';

/** One selected instance that could not be equipped (`RejectedItemView`). */
export interface BackendRejectedItem {
  itemInstanceId: string;
  /** Legacy name of the reason; the front translates `code`. */
  reason: BackendItemRejectionReason;
  /** Stable code of the reason (`AccountingResultCode`), e.g. `ACCOUNTING_ITEM_NOT_AVAILABLE`. */
  code?: string;
}

/** Result of confirming a selection (`EquipSelectionResponse`). */
export interface BackendEquipSelection {
  /** Every instance that is EQUIPPED now, not only what this request turned on. */
  equipped: string[];
  /** Row of every instance that is EQUIPPED now. */
  items: BackendEquipSelectionItem[];
  /** Instances this request unequipped. */
  unequipped: string[];
  /** Selected instances that could not be equipped. */
  rejected: BackendRejectedItem[];
}
