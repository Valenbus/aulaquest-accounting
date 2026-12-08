import { describe, expect, it } from 'vitest';

import { goesIntoExams, ITEM_SCOPE_SECTIONS, sectionOfScope } from './accounting.models';
import type { ItemScope } from './accounting.models';

describe('ITEM_SCOPE_SECTIONS', () => {
  const sections = [...ITEM_SCOPE_SECTIONS];

  it('has one section for each of the three scopes Accounting stores', () => {
    const scopes: ItemScope[] = ['ALL', 'PRACTICAL_ONLY', 'THEORETICAL_ONLY'];

    expect(sections.map(section => section.scope).sort()).toEqual([...scopes].sort());
    expect(scopes.map(scope => sectionOfScope(scope).scope)).toEqual(scopes);
  });

  it('never paints a scope with a state tone (danger reads as an error, success as passed)', () => {
    const stateToned = sections.filter(
      section => section.tone === 'danger' || section.tone === 'success',
    );

    expect(stateToned).toEqual([]);
  });

  it('paints Teóricos primary, the colour of the kit tile marker for theory items', () => {
    expect(sectionOfScope('THEORETICAL_ONLY').tone).toBe('primary');
    expect(sectionOfScope('PRACTICAL_ONLY').tone).toBe('secondary');
  });

  it('gives every category a distinct tone + appearance', () => {
    const looks = sections.map(section => `${section.tone}/${section.appearance}`);

    expect(new Set(looks).size).toBe(looks.length);
  });
});

describe('goesIntoExams', () => {
  it('defaults a missing usableInExams value to true', () => {
    expect(goesIntoExams({})).toBe(true);
    expect(goesIntoExams({ usableInExams: true })).toBe(true);
    expect(goesIntoExams({ usableInExams: false })).toBe(false);
  });
});
