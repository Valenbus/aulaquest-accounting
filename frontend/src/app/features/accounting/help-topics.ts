import type { HelpTopic } from '../../core/ui/help-hint/help-hint.models';

/**
 * Help of each concept of the economy screens (wallet and inventory). The texts live in the
 * `accounting.help.*` dictionaries; XP has no help because Accounting does not handle it. The
 * evidence behind each text is in `help-sources.ts`, which only the spec reads, so it does not
 * travel in the bundle.
 */
export const ACCOUNTING_HELP_TOPICS: Readonly<
  Record<
    'coins' | 'auctionCoins' | 'lives' | 'movements' | 'items' | 'available' | 'equip' | 'itemUse',
    HelpTopic
  >
> = {
  coins: {
    id: 'coins',
    titleKey: 'accounting.help.coins.title',
    stepKeys: [
      'accounting.help.coins.step1',
      'accounting.help.coins.step2',
      'accounting.help.coins.step3',
    ],
  },
  auctionCoins: {
    id: 'auctionCoins',
    titleKey: 'accounting.help.auctionCoins.title',
    stepKeys: ['accounting.help.auctionCoins.step1', 'accounting.help.auctionCoins.step2'],
  },
  lives: {
    id: 'lives',
    titleKey: 'accounting.help.lives.title',
    stepKeys: [
      'accounting.help.lives.step1',
      'accounting.help.lives.step2',
      'accounting.help.lives.step3',
    ],
  },
  movements: {
    id: 'movements',
    titleKey: 'accounting.help.movements.title',
    stepKeys: [
      'accounting.help.movements.step1',
      'accounting.help.movements.step2',
      'accounting.help.movements.step3',
    ],
  },
  items: {
    id: 'items',
    titleKey: 'accounting.help.items.title',
    stepKeys: [
      'accounting.help.items.step1',
      'accounting.help.items.step2',
      'accounting.help.items.step3',
    ],
  },
  available: {
    id: 'available',
    titleKey: 'accounting.help.available.title',
    stepKeys: [
      'accounting.help.available.step1',
      'accounting.help.available.step2',
      'accounting.help.available.step3',
    ],
  },
  equip: {
    id: 'equip',
    titleKey: 'accounting.help.equip.title',
    stepKeys: [
      'accounting.help.equip.step1',
      'accounting.help.equip.step2',
      'accounting.help.equip.step3',
    ],
  },
  itemUse: {
    id: 'itemUse',
    titleKey: 'accounting.help.itemUse.title',
    stepKeys: [
      'accounting.help.itemUse.step1',
      'accounting.help.itemUse.step2',
      'accounting.help.itemUse.step3',
    ],
  },
};

/**
 * Help of the economy screen of the teaching staff. Apart from `ACCOUNTING_HELP_TOPICS`: the same
 * words mean the figures of a whole course here, and what the student has there.
 */
export const STAFF_ECONOMY_HELP_TOPICS: Readonly<
  Record<'spent' | 'reserved' | 'lost' | 'items', HelpTopic>
> = {
  spent: {
    id: 'spent',
    titleKey: 'accounting.staffEconomy.help.spent.title',
    stepKeys: [
      'accounting.staffEconomy.help.spent.step1',
      'accounting.staffEconomy.help.spent.step2',
      'accounting.staffEconomy.help.spent.step3',
    ],
    staffKey: 'accounting.staffEconomy.help.spent.staff',
  },
  reserved: {
    id: 'reserved',
    titleKey: 'accounting.staffEconomy.help.reserved.title',
    stepKeys: [
      'accounting.staffEconomy.help.reserved.step1',
      'accounting.staffEconomy.help.reserved.step2',
    ],
  },
  lost: {
    id: 'lost',
    titleKey: 'accounting.staffEconomy.help.lost.title',
    stepKeys: [
      'accounting.staffEconomy.help.lost.step1',
      'accounting.staffEconomy.help.lost.step2',
    ],
  },
  items: {
    id: 'items',
    titleKey: 'accounting.staffEconomy.help.items.title',
    stepKeys: [
      'accounting.staffEconomy.help.items.step1',
      'accounting.staffEconomy.help.items.step2',
    ],
  },
};
