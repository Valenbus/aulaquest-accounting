import type { HelpSources } from '../../core/ui/help-hint/help-hint.models';
import type { ACCOUNTING_HELP_TOPICS, STAFF_ECONOMY_HELP_TOPICS } from './help-topics';

/** Accounting document the definitions rest on, at the commit they were checked against. */
const MODEL = 'tpi-accounting@a95634c9:docs/accounting-modelo.md';

/** The definitions were written and approved by the owner of the topic. */
const OWNER = 'defined by Julieta Abadin Arce (Group 12, Accounting), 2026-10-16';

/** How the Mochila screen equips and removes items (drag, chosen slot, double click). */
const EQUIP_FLOW =
  '2026-PIV-TPI-FE:src/app/features/accounting/ui/economy-inventory/economy-inventory.component.ts (quickEquip, quickRemove, chooseSlot, dropOnSlot)';

/** Where the screen builds the lists of items, which is what the items help says about them. */
const ITEM_LISTS =
  '2026-PIV-TPI-FE:src/app/features/accounting/data-access/accounting-http/accounting-mapper.ts (itemsByStatus)';

/**
 * Evidence behind the text of each help. Only the spec and the documentation read this file, so
 * nothing here travels in the bundle. The type asks for one entry per topic of
 * `ACCOUNTING_HELP_TOPICS` and each entry for at least one source: a help without evidence does not
 * compile.
 */
export const ACCOUNTING_HELP_SOURCES: Readonly<
  Record<keyof typeof ACCOUNTING_HELP_TOPICS, HelpSources>
> = {
  coins: [`${MODEL} (L13, L57, L400-402)`, OWNER],
  auctionCoins: [
    '2026-PIV-TPI-FE:src/app/features/accounting/data-access/accounting-http/backend-accounting.dto.ts (reservedBalance)',
    '2026-PIV-TPI-FE:src/assets/i18n/es.json (marketplace.header.wallet.tooltip, marketplace.professor.auctions.form.reservedBody)',
    'defined by Melina Abril (Inventario screen), 2026-10-27',
  ],
  lives: [
    `${MODEL} (L61, L193, L1080-1090)`,
    OWNER,
    // Step 2, reserved while a professor grades: the hold stays PENDING until CHALLENGE_COMPLETED,
    // which Motor publishes once the attempt is graded (PENDING_MANUAL until then).
    'tpi-accounting@5ce74ece:CLAUDE.md (holds de vidas: no vencen por tiempo, solo un evento de Motor)',
    'tpi-engine-challenge@657de1c:src/main/java/ar/edu/utn/frc/tup/p4/attempts/service/AttemptLifeOutcomeQuery.java (PENDING_MANUAL)',
  ],
  movements: [
    `${MODEL} (L400-406, L566-570)`,
    'tpi-accounting@a95634c9:CLAUDE.md (reglas del dinero)',
    OWNER,
  ],
  items: [
    `${MODEL} (L238, L265-269, L688, L1204)`,
    ITEM_LISTS,
    OWNER,
    '2026-PIV-TPI-FE:src/assets/i18n/es.json (accounting.inventory.kindDescriptions)',
    'defined by Flor Colombetti (412289-COLOMBETTI, Accounting), 2026-10-24',
  ],
  available: [
    '2026-PIV-TPI-FE:src/app/features/accounting/data-access/item-art.ts (tileScope)',
    '2026-PIV-TPI-FE:src/app/features/accounting/data-access/equip-layout.ts (canEquipIn)',
    'defined by Melina Abril (Mochila screen), 2026-10-23',
    '2026-PIV-TPI-FE:src/app/features/accounting/data-access/inventory-filters.ts (InventoryEntry)',
    'defined by Flor Colombetti (412289-COLOMBETTI, Accounting), 2026-10-24',
  ],
  equip: [EQUIP_FLOW, 'defined by Melina Abril (Mochila screen), 2026-10-23'],
  itemUse: [
    'tpi-engine-challenge@fee87f9a:src/main/java/ar/edu/utn/frc/tup/p4/challenges/model/SettingsValidation.java (MAX_ITEMS = 3, maxItemsPerAttempt from 0 to 3, absent means no cap)',
    'tpi-accounting@22fd3740:src/main/java/ar/edu/utn/frc/tup/p4/services/impl/inventory/ChallengeItemSelector.java (L26-29 order, L39-52 one per effect then the cap)',
    'defined by Flor Colombetti (412289-COLOMBETTI, Accounting), 2026-10-25',
  ],
};

/** Accounting document the staff definitions rest on, at the merge of its movements feed. */
const STAFF_MODEL = 'tpi-accounting@c3d69b35:docs/accounting-modelo.md';

/** The Spanish texts were approved by the owner of the screen. */
const STAFF_OWNER = 'defined by Aylen Garcia Maestri (Group 12, Accounting), 2026-11-01';

/** Evidence behind the help of the staff economy screen; see `ACCOUNTING_HELP_SOURCES`. */
export const STAFF_ECONOMY_HELP_SOURCES: Readonly<
  Record<keyof typeof STAFF_ECONOMY_HELP_TOPICS, HelpSources>
> = {
  spent: [`${STAFF_MODEL} (Resumen economico por cohorte)`, STAFF_OWNER],
  reserved: [`${STAFF_MODEL} (Resumen economico por cohorte)`, STAFF_OWNER],
  lost: [`${STAFF_MODEL} (Resumen economico por cohorte)`, STAFF_OWNER],
  items: [`${STAFF_MODEL} (Resumen economico por cohorte)`, STAFF_OWNER],
};
