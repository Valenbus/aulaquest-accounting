import * as THREE from 'three';
import { mergeGeometries } from 'three/examples/jsm/utils/BufferGeometryUtils.js';

import { resolveItemSprite } from '@2026-p4-fe/ui';

import type { ItemArt } from '../../data-access/item-art';

/** Sprites in the kit use a 20x20 pixel grid. */
const SPRITE_GRID = 20;

/** Thickness of the voxel slab in pixels: enough to read as a 3D solid when turned. */
const DEPTH = 2.5;

interface PixelRun {
  readonly x: number;
  readonly y: number;
  readonly width: number;
  readonly height: number;
  readonly color: string;
}

/**
 * Reads the pixel runs of a sprite from its SVG paths.
 * The kit writes each colour as one path of `M x y h w v h H x z` rectangles.
 */
function parsePixelRuns(markup: string): PixelRun[] {
  const runs: PixelRun[] = [];
  for (const path of markup.matchAll(/<path d="([^"]+)" fill="(#[0-9a-f]{6})"/gi)) {
    const [, d, color] = path;
    for (const rect of d.matchAll(/M(\d+) (\d+)h(\d+)v(\d+)H\d+z/g)) {
      runs.push({
        x: Number(rect[1]),
        y: Number(rect[2]),
        width: Number(rect[3]),
        height: Number(rect[4]),
        color: color.toLowerCase(),
      });
    }
  }
  return runs;
}

/**
 * Builds a 3D voxel representation of an item sprite to drop into or rise out of the backpack.
 * Each pixel run becomes a box, merged per color for performance.
 * Centered at the origin and normalized to 1 unit scale.
 */
export function buildItemDropMesh(art: ItemArt): THREE.Group | null {
  if (!art?.kind) return null;
  const markup = resolveItemSprite(art.kind, { tier: art.tier, variant: art.variant });
  if (!markup) return null;
  const runs = parsePixelRuns(markup);
  if (runs.length === 0) return null;

  const left = Math.min(...runs.map(run => run.x));
  const right = Math.max(...runs.map(run => run.x + run.width));
  const top = Math.min(...runs.map(run => run.y));
  const bottom = Math.max(...runs.map(run => run.y + run.height));
  const centerX = (left + right) / 2;
  const centerY = (top + bottom) / 2;

  const byColor = new Map<string, THREE.BufferGeometry[]>();
  for (const run of runs) {
    const box = new THREE.BoxGeometry(
      run.width / SPRITE_GRID,
      run.height / SPRITE_GRID,
      DEPTH / SPRITE_GRID,
    );
    box.translate(
      (run.x + run.width / 2 - centerX) / SPRITE_GRID,
      (centerY - run.y - run.height / 2) / SPRITE_GRID,
      0,
    );
    const list = byColor.get(run.color) ?? [];
    list.push(box);
    byColor.set(run.color, list);
  }

  const group = new THREE.Group();
  for (const [color, boxes] of byColor) {
    const merged = mergeGeometries(boxes);
    for (const box of boxes) box.dispose();
    if (!merged) continue;
    const material = new THREE.MeshStandardMaterial({
      color: new THREE.Color(color),
      roughness: 0.7,
      metalness: 0.1,
    });
    const mesh = new THREE.Mesh(merged, material);
    mesh.castShadow = true;
    group.add(mesh);
  }
  return group;
}
