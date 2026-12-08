import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { describe, expect, it } from 'vitest';

import en from '../../../assets/i18n/en.json';
import es from '../../../assets/i18n/es.json';
import { I18nPort } from '../../core/i18n';
import { FakeI18nPort } from '../../core/i18n/i18n-testing';
import { ITEM_REJECTION_CODES } from './data-access/accounting-error';
import type { AccountingLoadErrorKind } from './data-access/accounting-error';
import type { BackendItemStatus } from './data-access/accounting-http/backend-accounting.dto';
import {
  COIN_KIND_KEYS,
  LIFE_KIND_KEYS,
  MOVEMENT_DIRECTIONS,
  UNKNOWN_KIND_KEYS,
} from './data-access/accounting-movements';
import type { CustomRangeProblem } from './data-access/accounting-movements';
import { ITEM_MOVEMENT_MEANINGS, UNKNOWN_ITEM_MOVEMENT_KEY } from './data-access/item-ledger';
import { COURSES_FIXTURE } from './data-access/accounting.fixtures';
import { BAG_ROW_SECTIONS, ITEM_SCOPE_SECTIONS } from './data-access/accounting.models';
import { EconomyStatsComponent } from './ui/economy-stats/economy-stats.component';

/** Flattens a nested dictionary into dot-separated keys, e.g. `accounting.page.title`. */
function flatten(node: unknown, prefix = ''): Record<string, string> {
  if (typeof node !== 'object' || node === null) return { [prefix]: String(node) };
  return Object.entries(node).reduce<Record<string, string>>(
    (flat, [key, value]) => ({ ...flat, ...flatten(value, prefix ? `${prefix}.${key}` : key) }),
    {},
  );
}

const ES = flatten(es);
const EN = flatten(en);

/**
 * Every failure the feature explains with its own copy: each one needs its translation. The ones
 * common to every service (session, forbidden, unavailable) show the interceptor message.
 */
const ERROR_KINDS: AccountingLoadErrorKind[] = [
  'no-account',
  'provisioning',
  'inactive',
  'busy',
  'client-error',
  'unknown',
];
const ITEM_STATUSES: BackendItemStatus[] = ['AVAILABLE', 'EQUIPPED', 'RESERVED', 'CONSUMED'];

const RANGE_PROBLEMS: CustomRangeProblem[] = ['incomplete', 'invalid', 'future'];

const keysBuiltInCode = (): string[] => [
  ...ITEM_SCOPE_SECTIONS.map(section => section.labelKey),
  ...BAG_ROW_SECTIONS.flatMap(section => [section.labelKey, section.hintKey]),
  ...ERROR_KINDS.flatMap(kind => [
    `accounting.errors.${kind}.title`,
    `accounting.errors.${kind}.description`,
  ]),
  ...ITEM_STATUSES.map(status => `accounting.itemStatus.${status}`),
  // Taken from the maps the code reads, so a new movement type cannot ship without its name.
  ...Object.values(COIN_KIND_KEYS),
  ...Object.values(LIFE_KIND_KEYS),
  ...Object.values(UNKNOWN_KIND_KEYS),
  ...Object.values(ITEM_MOVEMENT_MEANINGS).map(meaning => meaning.kindKey),
  UNKNOWN_ITEM_MOVEMENT_KEY,
  ...RANGE_PROBLEMS.map(problem => `accounting.movements.range.${problem}`),
  ...MOVEMENT_DIRECTIONS.map(direction => `accounting.movements.direction.${direction}`),
  'accounting.errors.busy.wait',
  'accounting.errors.general.title',
  ...ITEM_REJECTION_CODES.map(code => `accounting.inventory.rejected.${code}`),
  'accounting.inventory.saveBusy',
  'accounting.inventory.saveInactive',
  'accounting.inventory.exams.badge',
  'accounting.inventory.exams.usable',
  'accounting.inventory.exams.notUsable',
  'accounting.slot.examMark',
  'accounting.slot.usableInExams',
  'accounting.slot.units',
  'accounting.slot.uses',
];

describe('accounting translations', () => {
  it('has the same accounting keys in Spanish and English', () => {
    const accountingKeys = (dictionary: Record<string, string>): string[] =>
      Object.keys(dictionary)
        .filter(key => key.startsWith('accounting.'))
        .sort();

    expect(accountingKeys(EN)).toEqual(accountingKeys(ES));
  });

  it('translates every code the backend sends, in both languages', () => {
    const missing = keysBuiltInCode().filter(key => !(key in ES) || !(key in EN));

    expect(missing).toEqual([]);
  });

  it('shows the copy in English and the numbers in the platform format (SYS-04)', async () => {
    const i18n = new FakeI18nPort(EN);
    TestBed.configureTestingModule({
      providers: [{ provide: I18nPort, useValue: i18n }, provideRouter([])],
    });
    await i18n.setLang('en');
    const fixture = TestBed.createComponent(EconomyStatsComponent);
    fixture.componentRef.setInput('course', { ...COURSES_FIXTURE[0], totalXp: 12345 });
    fixture.detectChanges();

    const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
    expect(text).toContain('Lives');
    expect(text).toContain('See movements');
    // The number format no longer follows the language: SYS-04 decides it (es-AR by default).
    expect(text).toContain('12.345');
    expect(text).not.toContain('Vidas');
  });
});
