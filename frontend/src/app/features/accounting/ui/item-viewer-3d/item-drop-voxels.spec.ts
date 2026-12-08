import { describe, expect, it } from 'vitest';

import { buildItemDropMesh } from './item-drop-voxels';

describe('buildItemDropMesh', () => {
  it('returns null for empty or invalid item art', () => {
    expect(buildItemDropMesh(null as unknown as never)).toBeNull();
    expect(buildItemDropMesh({ kind: '' as never, tier: 1 })).toBeNull();
  });

  it('builds a voxel group for a shield item', () => {
    const mesh = buildItemDropMesh({ kind: 'shield', tier: 1 });
    expect(mesh).not.toBeNull();
    expect(mesh?.children.length).toBeGreaterThan(0);
  });

  it('builds a voxel group for a tiered heart with variant', () => {
    const mesh = buildItemDropMesh({ kind: 'heart', tier: 2, variant: 'crimson' });
    expect(mesh).not.toBeNull();
    expect(mesh?.children.length).toBeGreaterThan(0);
  });

  it('builds a voxel group for a chest', () => {
    const mesh = buildItemDropMesh({ kind: 'chest', tier: 1 });
    expect(mesh).not.toBeNull();
    expect(mesh?.children.length).toBeGreaterThan(0);
  });
});
