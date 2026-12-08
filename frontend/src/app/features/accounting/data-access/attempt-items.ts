import type { BackendInventoryItem } from './accounting-http/backend-accounting.dto';
import type { ItemArt } from './item-art';

/** An item instance an attempt entered with. */
export interface AttemptItem {
  id: string;
  name: string;
  /** Sprite of the item; missing when it was kept without one. */
  art?: ItemArt;
}

/**
 * Where an item of the attempt stands while it runs: reserved, not taken by the challenge, or
 * already spent (consumed, or gone from the inventory).
 */
export type AttemptItemOutcome = 'reserved' | 'notTaken' | 'spent';

const STORAGE_PREFIX = 'educa_attempt_items:';
const HIDDEN_PREFIX = 'educa_attempt_items_hidden:';

/**
 * Where an entry item stands while the attempt runs: the Motor reserved it, the challenge did not
 * take it (its policy accepts fewer items, or the reservation is not visible yet: it is still
 * equipped or available), or it was already spent (consumed, or no longer in the inventory). An
 * instance is reserved for one attempt at a time, so a reserved entry item is this attempt's.
 */
export function stateOf(
  item: AttemptItem,
  items: readonly BackendInventoryItem[],
): AttemptItemOutcome {
  const now = items.find(unit => unit.itemInstanceId === item.id);
  if (now?.status === 'RESERVED') return 'reserved';
  if (now?.status === 'EQUIPPED' || now?.status === 'AVAILABLE') return 'notTaken';
  return 'spent';
}

/**
 * The items an attempt entered with, as this tab saw them, with the course and challenge they
 * belong to, so the attempt screen does not depend on its address to read them again.
 */
export interface AttemptEntry {
  items: AttemptItem[];
  courseId?: string;
  challengeId?: string;
}

/** The entry of an attempt kept for the tab; null when this tab never saw it. */
export function readAttemptItems(attemptId: string): AttemptEntry | null {
  try {
    const raw = sessionStorage.getItem(STORAGE_PREFIX + attemptId);
    if (!raw) return null;
    const parsed: unknown = JSON.parse(raw);
    if (typeof parsed !== 'object' || parsed === null) return null;
    const { items, courseId, challengeId } = parsed as Record<string, unknown>;
    if (!Array.isArray(items)) return null;
    return {
      items: items.filter(isAttemptItem),
      ...(typeof courseId === 'string' ? { courseId } : {}),
      ...(typeof challengeId === 'string' ? { challengeId } : {}),
    };
  } catch {
    return null;
  }
}

/**
 * Keeps the items an attempt entered with, so the result can tell which were spent after
 * Accounting moves them out of RESERVED.
 */
export function saveAttemptItems(attemptId: string, entry: AttemptEntry): void {
  try {
    sessionStorage.setItem(STORAGE_PREFIX + attemptId, JSON.stringify(entry));
  } catch {
    // Without storage the result falls back to what Accounting records.
  }
}

/** True when the student closed the items of this attempt. */
export function isAttemptItemsHidden(attemptId: string): boolean {
  try {
    return sessionStorage.getItem(HIDDEN_PREFIX + attemptId) === '1';
  } catch {
    return false;
  }
}

/** Remembers for the tab that the student closed the items of this attempt. */
export function hideAttemptItems(attemptId: string): void {
  try {
    sessionStorage.setItem(HIDDEN_PREFIX + attemptId, '1');
  } catch {
    // Without storage the box is closed only until the page is opened again.
  }
}

function isAttemptItem(value: unknown): value is AttemptItem {
  if (typeof value !== 'object' || value === null) return false;
  const item = value as Record<string, unknown>;
  return (
    typeof item['id'] === 'string' &&
    typeof item['name'] === 'string' &&
    (item['art'] === undefined || isItemArt(item['art']))
  );
}

function isItemArt(value: unknown): value is ItemArt {
  if (typeof value !== 'object' || value === null) return false;
  const art = value as Record<string, unknown>;
  return typeof art['kind'] === 'string' && typeof art['tier'] === 'number';
}
