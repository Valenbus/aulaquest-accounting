import type { ArcadeTone, GenericIconName } from '@2026-p4-fe/ui';

import type { BackendEquipmentRow } from './accounting-http/backend-accounting.dto';
import type { ItemArt } from './item-art';

/** Appearances supported by `generic-badge` (the kit does not export its own type). */
export type BadgeAppearance = 'soft' | 'solid' | 'outline';

/**
 * Challenges an item applies to, as Accounting reports it (`applicable_challenge_scope`):
 * always one of these three. Whether the item also goes into exams is not a scope: it is
 * `AccountingItem.usableInExams` (tpi-accounting#470).
 */
export type ItemScope = 'ALL' | 'PRACTICAL_ONLY' | 'THEORETICAL_ONLY';

/**
 * How one item scope is rendered with `generic-badge`, wherever it appears. The label is an i18n
 * key (`accounting.scopes.<scope>.label`), translated by the views.
 */
export interface ItemScopeSection {
  scope: ItemScope;
  labelKey: string;
  tone: ArcadeTone;
  appearance: BadgeAppearance;
}

/**
 * Item scopes in display order. A scope is a kind of item, not a state, so no scope uses the
 * state tones `danger` (reads as an error) or `success` (reads as passed). Teóricos is `primary`,
 * the colour of the kit tile marker for theory items (`scope-theory`); Prácticos is `secondary`.
 * TODO(ui-kit): the kit tile marker for practical items is still `--accent-danger-fill`.
 */
export const ITEM_SCOPE_SECTIONS: readonly ItemScopeSection[] = [
  {
    scope: 'ALL',
    labelKey: 'accounting.scopes.ALL.label',
    tone: 'gold',
    appearance: 'solid',
  },
  {
    scope: 'PRACTICAL_ONLY',
    labelKey: 'accounting.scopes.PRACTICAL_ONLY.label',
    tone: 'secondary',
    appearance: 'solid',
  },
  {
    scope: 'THEORETICAL_ONLY',
    labelKey: 'accounting.scopes.THEORETICAL_ONLY.label',
    tone: 'primary',
    appearance: 'solid',
  },
];

/**
 * How a scope is rendered; every scope has exactly one section.
 * @param scope scope of an item or a backpack row
 * @returns its section
 */
export function sectionOfScope(scope: ItemScope): ItemScopeSection {
  return ITEM_SCOPE_SECTIONS.find(section => section.scope === scope)!;
}

/**
 * How one row of the backpack is named and drawn. The label and the line under it (`hintKey`)
 * are i18n keys (`accounting.rows.<row>.*`), translated by the views.
 */
export interface BagRowSection {
  row: BackendEquipmentRow;
  /** Scope of the items the row holds, whose kit marker leads its name. */
  scope: ItemScope;
  labelKey: string;
  tone: ArcadeTone;
  appearance: BadgeAppearance;
  hintKey: string;
}

/**
 * Rows of the backpack in display order. Each is drawn like the scope it holds, so a row and the
 * badge of its items match: Prácticos, Teóricos and the general items for Todos los desafíos.
 */
export const BAG_ROW_SECTIONS: readonly BagRowSection[] = (
  [
    ['PRACTICAL', 'PRACTICAL_ONLY'],
    ['THEORETICAL', 'THEORETICAL_ONLY'],
    ['ALL_CHALLENGES', 'ALL'],
  ] as const
).map(([row, scope]) => ({
  row,
  scope,
  labelKey: `accounting.rows.${row}.label`,
  tone: sectionOfScope(scope).tone,
  appearance: sectionOfScope(scope).appearance,
  hintKey: `accounting.rows.${row}.hint`,
}));

/**
 * How a row is rendered; every row has exactly one section.
 * @param row row of the backpack
 * @returns its section
 */
export function sectionOfRow(row: BackendEquipmentRow): BagRowSection {
  return BAG_ROW_SECTIONS.find(section => section.row === row)!;
}

/** Items of one scope, in accounting order. */
export interface ScopedItems {
  section: ItemScopeSection;
  items: AccountingItem[];
}

/**
 * Color family of a course backpack. Each value is resolved to a UI Kit
 * accent token, so the backpack adapts automatically to light/dark themes.
 */
export type BackpackTone = 'red' | 'green' | 'cyan' | 'gold' | 'magenta';

/**
 * Visual description of a course backpack. `imageUrl` is reserved for the
 * definitive asset; while it is absent, a pixel placeholder is drawn in the accent
 * the user picked (the theme's own accent when they picked none).
 */
export interface CourseBackpack {
  tone?: BackpackTone;
  /** Library icon drawn on the front pocket. Takes precedence over `emblemText`. */
  emblemIcon?: GenericIconName;
  /** Short text (1-2 chars) drawn on the front pocket, e.g. "A" or "JS". */
  emblemText?: string;
  imageUrl?: string;
  /**
   * glTF/GLB model of the backpack for the 3D showcase. No backpack model exists yet, so no
   * course sets it and the showcase shows the picture above; setting it is all a model needs.
   */
  modelUrl?: string;
}

/**
 * Units of the same catalog item, in the same state and with the same charges left, that
 * the student owns in a course. Each unit is an Accounting item instance.
 */
export interface AccountingItem {
  id: string;
  name: string;
  /** Pixel-art sprite the item is drawn with. */
  art: ItemArt;
  /**
   * What the item is, as Accounting names it (`SHIELD`, `BOOST_XP`, ...). The art is only
   * how it is drawn, so rules must read this and never the art.
   */
  kind?: string;
  /** What the item does, as Accounting names it (`ABSORB_FAILURE`, ...). */
  effect?: string;
  /** Challenges the item applies to. */
  scope: ItemScope;
  /**
   * Whether the item also goes into exams (Accounting `usable_in_exams`). `false` leaves it out
   * of every exam, whatever row it is in; missing means it goes in, as before the field existed.
   */
  usableInExams?: boolean;
  description?: string;
  /** Units grouped into this item. */
  quantity: number;
  /** Uses left before each unit is consumed (Accounting `remaining_uses`). */
  remainingUses?: number;
  /** Uses each unit was created with (Accounting `max_charges`). */
  maxCharges?: number;
  /** Expiration timestamp for time-based items; null while the item was never equipped. */
  expiresAt?: string | null;
  /** Duration in minutes for time-based items; null for items with charges. */
  durationMinutes?: number | null;
  /** Accounting item instances grouped into this item, one per unit. */
  instanceIds?: string[];
  /**
   * When each unit was bought (Accounting `created_datetime`), by instance id. A challenge
   * reserves the oldest unit of each effect first, so the backpack can tell which ones wait.
   */
  instanceCreated?: Record<string, string>;
  /**
   * Row each equipped unit is in (Accounting `equipped_row`), by instance id. Units of one item
   * can sit in different rows, so the row is kept per unit; a unit that is not equipped has none.
   */
  instanceRows?: Record<string, BackendEquipmentRow>;
}

/** Whether an item goes into exams; the absent wire field keeps the pre-contract behaviour. */
export function goesIntoExams(item: Pick<AccountingItem, 'usableInExams'>): boolean {
  return item.usableInExams !== false;
}

/**
 * One course the student is enrolled in, as Course lists it: `courseId` is the cohort id
 * Accounting and Roadmap use. The backpack is derived from the course, since no service
 * defines it.
 */
export interface CourseRef {
  courseId: string;
  courseName: string;
  backpack: CourseBackpack;
  /** First day of the cohort (`yyyy-MM-dd`), when Course sends it. */
  startDate?: string;
  /** Last day of the cohort (`yyyy-MM-dd`), when Course sends it. */
  endDate?: string;
}

/** Accounting and progress of the student inside a single course. */
export interface CourseAccounting extends CourseRef {
  level: number;
  /** Coins the student can spend now (`availableBalance`). */
  coins: number;
  /** Coins held by open auction bids or purchases in progress (`reservedBalance`). */
  reservedCoins: number;
  lives: number;
  maxLives: number;
  /** XP the student has accumulated in this course (Roadmap `xpTotal`). */
  totalXp: number;
  /** XP inside the current level, drawn by the XP bar. */
  currentXp: number;
  /** XP the current level requires. */
  levelXp: number;
  /**
   * `true` when Roadmap did not answer: level and XP are then not known and must not be
   * shown as if they were.
   */
  xpUnavailable?: boolean;
  /** Items ready to use (`AVAILABLE`). */
  unlockedItems: AccountingItem[];
  /** Items the student equipped (`EQUIPPED`). */
  equippedItems: AccountingItem[];
  /** Items reserved by a challenge in progress (`RESERVED`); they cannot be touched. */
  reservedItems: AccountingItem[];
}

/** Balance and lives of the student in one course, from Accounting `/me`. */
export interface CourseBalance {
  courseId: string;
  courseName: string;
  coins: number;
  lives: number;
  maxLives: number;
  /** Lives held by open attempts: they are the student's, but they cannot be played. */
  reservedLives?: number;
}

/**
 * Balances of the signed-in student across their courses. A course whose account could
 * not be read is left out of `courses`, so a reader never sees an invented balance, and its id
 * is listed in `failedCourseIds` so a screen can say the balance is not available.
 *
 * A course whose enrollment is still waiting for approval is left out of `courses` too, and its
 * account is never asked for: Accounting, Roadmap and Market answer 403 until the enrollment is
 * validated. Its id is listed in `pendingCourseIds`, so a screen can skip its own reads.
 */
export interface UserAccounting {
  userId: string;
  courses: CourseBalance[];
  failedCourseIds: string[];
  pendingCourseIds: string[];
}
