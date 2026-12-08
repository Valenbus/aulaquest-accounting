import en from '../../../assets/i18n/en.json';
import es from '../../../assets/i18n/es.json';
import pt from '../../../assets/i18n/pt.json';
import { MARKET_CATALOG_HELP_SOURCES } from '../marketplace/help-sources';
import { MARKET_CATALOG_HELP_TOPICS } from '../marketplace/help-topics';
import { ACCOUNTING_HELP_SOURCES, STAFF_ECONOMY_HELP_SOURCES } from './help-sources';
import { ACCOUNTING_HELP_TOPICS, STAFF_ECONOMY_HELP_TOPICS } from './help-topics';

/** Reads a dot-separated key out of a nested dictionary; `undefined` when it is not there. */
function lookup(dictionary: unknown, key: string): unknown {
  return key
    .split('.')
    .reduce<unknown>(
      (node, part) =>
        typeof node === 'object' && node !== null
          ? (node as Record<string, unknown>)[part]
          : undefined,
      dictionary,
    );
}

/** The text of a key, or an empty string when it is missing or not a text. */
function textOf(dictionary: unknown, key: string): string {
  const value = lookup(dictionary, key);
  return typeof value === 'string' ? value.trim() : '';
}

describe('staff economy and catalog help', () => {
  const sets = [
    [STAFF_ECONOMY_HELP_TOPICS, STAFF_ECONOMY_HELP_SOURCES],
    [MARKET_CATALOG_HELP_TOPICS, MARKET_CATALOG_HELP_SOURCES],
  ] as const;

  for (const [topics, sources] of sets) {
    for (const topic of Object.values(topics)) {
      it(`has "${topic.id}" in the three languages, brief and with a source`, () => {
        const keys = [
          topic.titleKey,
          ...topic.stepKeys,
          ...(topic.staffKey ? [topic.staffKey] : []),
        ];
        for (const dictionary of [es, en, pt]) {
          expect(keys.filter(key => textOf(dictionary, key) === '')).toEqual([]);
        }
        expect(topic.stepKeys.length).toBeLessThanOrEqual(3);
        expect((sources as Record<string, readonly string[]>)[topic.id].length).toBeGreaterThan(0);
      });
    }
  }
});

describe('ACCOUNTING_HELP_TOPICS', () => {
  const topics = Object.values(ACCOUNTING_HELP_TOPICS);

  it('has a help for coins, auction coins, lives, movements, items, available items, equipping and item use, and none for XP', () => {
    expect(Object.keys(ACCOUNTING_HELP_TOPICS).sort()).toEqual([
      'auctionCoins',
      'available',
      'coins',
      'equip',
      'itemUse',
      'items',
      'lives',
      'movements',
    ]);
  });

  for (const topic of topics) {
    it(`has the title and each step of "${topic.id}" written in Spanish and in English`, () => {
      const keys = [topic.titleKey, ...topic.stepKeys, ...(topic.staffKey ? [topic.staffKey] : [])];
      expect(keys.filter(key => textOf(es, key) === '')).toEqual([]);
      expect(keys.filter(key => textOf(en, key) === '')).toEqual([]);
    });

    it(`keeps "${topic.id}" brief (one to three steps) and backs it with a source`, () => {
      expect(topic.stepKeys.length).toBeGreaterThanOrEqual(1);
      expect(topic.stepKeys.length).toBeLessThanOrEqual(3);
      const sources = ACCOUNTING_HELP_SOURCES[topic.id as keyof typeof ACCOUNTING_HELP_SOURCES];
      expect(sources.length).toBeGreaterThanOrEqual(1);
    });
  }

  it('has sources for the topics that exist and for no other', () => {
    expect(Object.keys(ACCOUNTING_HELP_SOURCES).sort()).toEqual(
      Object.keys(ACCOUNTING_HELP_TOPICS).sort(),
    );
  });

  it('does not repeat the id or the keys of another topic', () => {
    const keys = topics.flatMap(topic => [
      topic.titleKey,
      ...topic.stepKeys,
      ...(topic.staffKey ? [topic.staffKey] : []),
    ]);
    expect(new Set(topics.map(topic => topic.id)).size).toBe(topics.length);
    expect(new Set(keys).size).toBe(keys.length);
  });
});
