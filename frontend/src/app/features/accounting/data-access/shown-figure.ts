/**
 * Largest figure the wallet writes whole (XP, coins, AI credits). Above it the cell shows
 * "999.999+" so a huge balance never runs out of its card; the whole figure stays for screen
 * readers and on hover. A negative balance (a reversal can leave one) is capped the same way,
 * at "-999.999+".
 */
export const MAX_SHOWN_FIGURE = 999_999;

/** A figure as a card shows it: the text on screen, the whole one, and whether it was capped. */
export interface ShownFigure {
  readonly shown: string;
  readonly full: string;
  readonly capped: boolean;
}

/** The cap as a card writes it: the largest figure and a plus, after the sign of the value. */
function capOf(negative: boolean, format: (value: number) => string): string {
  return `${format(negative ? -MAX_SHOWN_FIGURE : MAX_SHOWN_FIGURE)}+`;
}

/**
 * Caps a figure for display. `format` writes a number the way the language of the user does, so
 * the cap reads "999.999+" or "999,999+" like the figure it replaces.
 */
export function shownFigure(value: number, format: (value: number) => string): ShownFigure {
  const full = format(value);
  return Math.abs(value) > MAX_SHOWN_FIGURE
    ? { shown: capOf(value < 0, format), full, capped: true }
    : { shown: full, full, capped: false };
}

/**
 * Caps a decimal that comes as text (the AI credits of LLM), reading the text and never turning it
 * into a number: it is capped when its whole part has seven digits or more, so from 1.000.000 on.
 * `format` writes a decimal text the way the language of the user does.
 */
export function shownDecimalText(text: string, format: (text: string) => string): ShownFigure {
  const full = format(text);
  const match = /^(-?)0*(\d+)/.exec(text);
  return match && match[2].length > String(MAX_SHOWN_FIGURE).length
    ? {
        shown: `${format(`${match[1]}${MAX_SHOWN_FIGURE}`)}+`,
        full,
        capped: true,
      }
    : { shown: full, full, capped: false };
}
