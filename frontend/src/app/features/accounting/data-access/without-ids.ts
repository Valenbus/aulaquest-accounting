const INTERNAL_ID =
  /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}|\b[0-9a-f]{32}\b/gi;

/**
 * A text of another service, safe to show: the screen never shows an id, and these texts are free
 * (a reversal keeps what its author wrote, as it was typed). Each id becomes an ellipsis, and a text
 * with nothing else reads as missing, so the screen uses its fallback.
 */
export function withoutIds(text: string | null | undefined): string | null {
  const clean = (text ?? '').replace(INTERNAL_ID, '…').trim();
  return clean.replace(/[…\s:;,.·-]/g, '') ? clean : null;
}

/** Coins a professor of the cohort or an admin moved by hand. */
export const MANUAL_GRANT_TYPES: ReadonlySet<string> = new Set([
  'MANUAL_GRANT_CREDIT',
  'MANUAL_GRANT_DEBIT',
]);

/**
 * What a manual adjustment says about itself: the label of its concept or the text the person
 * wrote, which is written for the student to read. Null for any other movement, whose
 * `description` carries internal ids.
 */
export function manualGrantNote(movementType: string, description: string | null): string | null {
  return MANUAL_GRANT_TYPES.has(movementType) ? withoutIds(description) : null;
}
