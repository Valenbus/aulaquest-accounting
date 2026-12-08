import { ITEM_ICON_VARIANTS } from '@2026-p4-fe/ui';
import type { ItemIconVariant, ItemKind, ItemScope as TileScope } from '@2026-p4-fe/ui';

import type { ItemScope } from './accounting.models';

/** Pixel-art sprite of an item, as `generic-item-icon` draws it. */
export interface ItemArt {
  kind: ItemKind;
  /** Strength tier; the kit clamps it to what the kind supports. */
  tier: number;
  /** Colour the professor chose in Mercado; absent keeps the kit's own palette. */
  variant?: ItemIconVariant;
}

/** Sprite of each known Accounting `itemType`. */
const ITEM_TYPE_KINDS: Readonly<Record<string, ItemKind>> = {
  SHIELD: 'shield',
  LIFE: 'heart',
  BOOST_XP: 'xp-boost',
  BOOST_COINS: 'coins-boost',
  STREAK_FREEZE: 'fire',
  LOOT_CHEST: 'chest',
  // Never an Accounting item: only the detail of a Mercado purchase of AI credits draws it.
  AI_CREDITS: 'ai-token',
};

/** Sprite of an item whose type this screen does not know yet. */
const DEFAULT_KIND: ItemKind = 'chest';

/** Icon the professor chose in Mercado for the offer (tpi-accounting#390), as Accounting returns it. */
export interface ChosenIcon {
  shape?: number | null;
  variant?: string | null;
}

/**
 * Sprite of an Accounting item. When the professor chose the icon in Mercado, its shape is the
 * tier and its colour the variant; Accounting already dropped the values it could not use, so a
 * missing or unknown one keeps the previous drawing. Without a chosen shape, a shield grows with
 * the charges it was created with, as in the Mercado, and the other items use the first tier.
 * @param itemType Accounting `itemType`, e.g. `SHIELD`
 * @param maxCharges uses each unit was created with
 * @param icon shape and colour chosen in Mercado, absent on items bought before it
 * @returns the sprite to draw
 */
export function itemArt(
  itemType: string | undefined,
  maxCharges?: number,
  icon?: ChosenIcon,
): ItemArt {
  const kind = (itemType === undefined ? undefined : ITEM_TYPE_KINDS[itemType]) ?? DEFAULT_KIND;
  const shape = icon?.shape;
  const tier =
    typeof shape === 'number' && Number.isInteger(shape) && shape >= 1
      ? shape
      : kind === 'shield'
        ? (maxCharges ?? 1)
        : 1;
  const variant = ITEM_ICON_VARIANTS.find(known => known === icon?.variant);
  return variant ? { kind, tier, variant } : { kind, tier };
}

/** Colour marker of an item tile, by scope. */
const TILE_SCOPES: Readonly<Record<ItemScope, TileScope>> = {
  ALL: 'general',
  PRACTICAL_ONLY: 'practice',
  THEORETICAL_ONLY: 'theory',
};

/**
 * Marker colour `generic-item-tile` paints for a scope.
 * @param scope scope of the item
 * @returns the kit scope of the marker
 */
export function tileScope(scope: ItemScope): TileScope {
  return TILE_SCOPES[scope];
}
