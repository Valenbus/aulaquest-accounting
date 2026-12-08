import { formatCreditDecimal } from '../../../shared/ai-credits/data-access/ai-credit-format';
import { MAX_SHOWN_FIGURE, shownDecimalText, shownFigure } from './shown-figure';

describe('shownFigure', () => {
  const es = (value: number): string => new Intl.NumberFormat('es-AR').format(value);
  const en = (value: number): string => new Intl.NumberFormat('en-US').format(value);

  it('writes 999.999 whole: the cap is the largest figure shown', () => {
    expect(MAX_SHOWN_FIGURE).toBe(999_999);
    expect(shownFigure(999_999, es)).toEqual({ shown: '999.999', full: '999.999', capped: false });
  });

  it('caps 1.000.000 at "999.999+" and keeps the whole figure', () => {
    expect(shownFigure(1_000_000, es)).toEqual({
      shown: '999.999+',
      full: '1.000.000',
      capped: true,
    });
  });

  it('writes the cap the way the language does', () => {
    expect(shownFigure(1_000_000, en)).toEqual({
      shown: '999,999+',
      full: '1,000,000',
      capped: true,
    });
    expect(shownFigure(4_540, en).shown).toBe('4,540');
  });

  it('caps a negative figure past the cap, keeping its sign', () => {
    expect(shownFigure(-999_999, es).capped).toBe(false);
    expect(shownFigure(-12_000_000, es)).toEqual({
      shown: '-999.999+',
      full: '-12.000.000',
      capped: true,
    });
  });
});

describe('shownDecimalText', () => {
  const es = (text: string): string => formatCreditDecimal(text, 'es-AR');
  const en = (text: string): string => formatCreditDecimal(text, 'en-US');

  it('reads the text: up to six whole digits it is shown whole', () => {
    expect(shownDecimalText('999999.75', es)).toEqual({
      shown: es('999999.75'),
      full: es('999999.75'),
      capped: false,
    });
  });

  it('caps from seven whole digits, in either language', () => {
    expect(shownDecimalText('1000000', es)).toEqual({
      shown: `${es('999999')}+`,
      full: es('1000000'),
      capped: true,
    });
    expect(shownDecimalText('1234567.5', en)).toEqual({
      shown: `${en('999999')}+`,
      full: en('1234567.5'),
      capped: true,
    });
  });

  it('ignores leading zeros when counting the digits', () => {
    expect(shownDecimalText('0000123', es).capped).toBe(false);
  });
});
