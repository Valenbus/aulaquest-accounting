import { itemArt, tileScope } from './item-art';

describe('itemArt', () => {
  it('draws each known Accounting item type with its sprite', () => {
    expect(itemArt('LIFE').kind).toBe('heart');
    expect(itemArt('BOOST_XP').kind).toBe('xp-boost');
    expect(itemArt('BOOST_COINS').kind).toBe('coins-boost');
    expect(itemArt('STREAK_FREEZE').kind).toBe('fire');
    expect(itemArt('LOOT_CHEST').kind).toBe('chest');
  });

  it('grows a shield with the charges it was created with', () => {
    expect(itemArt('SHIELD', 3)).toEqual({ kind: 'shield', tier: 3 });
    expect(itemArt('SHIELD')).toEqual({ kind: 'shield', tier: 1 });
  });

  it('uses the first tier for items whose strength the inventory does not report', () => {
    expect(itemArt('BOOST_XP', 4).tier).toBe(1);
  });

  it('falls back to a chest for an item type it does not know', () => {
    expect(itemArt('MYSTERY')).toEqual({ kind: 'chest', tier: 1 });
    expect(itemArt(undefined)).toEqual({ kind: 'chest', tier: 1 });
  });

  it('draws the shape and colour the professor chose in Mercado', () => {
    expect(itemArt('SHIELD', 1, { shape: 4, variant: 'amethyst' })).toEqual({
      kind: 'shield',
      tier: 4,
      variant: 'amethyst',
    });
    expect(itemArt('BOOST_XP', 1, { shape: 2, variant: 'emerald' })).toEqual({
      kind: 'xp-boost',
      tier: 2,
      variant: 'emerald',
    });
  });

  it('keeps the previous drawing for a unit bought before the icon could be chosen', () => {
    expect(itemArt('SHIELD', 3, { shape: null, variant: null })).toEqual({
      kind: 'shield',
      tier: 3,
    });
    expect(itemArt('BOOST_XP', 1, {})).toEqual({ kind: 'xp-boost', tier: 1 });
  });

  it('ignores a colour the kit does not draw and a shape that is not a whole tier', () => {
    expect(itemArt('SHIELD', 2, { shape: 0, variant: 'pink' })).toEqual({
      kind: 'shield',
      tier: 2,
    });
    expect(itemArt('SHIELD', 2, { shape: 1.5 })).toEqual({ kind: 'shield', tier: 2 });
  });
});

describe('tileScope', () => {
  it('maps each scope to the marker colour of the kit tile', () => {
    expect(tileScope('ALL')).toBe('general');
    expect(tileScope('PRACTICAL_ONLY')).toBe('practice');
    expect(tileScope('THEORETICAL_ONLY')).toBe('theory');
  });
});
