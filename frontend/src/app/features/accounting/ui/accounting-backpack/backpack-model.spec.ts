import { afterEach, describe, expect, it, vi } from 'vitest';
import * as THREE from 'three';

import { findTextPlate } from '../item-viewer-3d/item-stage';
import type { StageTheme, TextPlate } from '../item-viewer-3d/item-stage';
import { buildBackpackModel } from './backpack-model';

/** A theme that counts how often the font is read: each read touches the page. */
function countingTheme(): { theme: StageTheme; fontReads: () => number } {
  const font = vi.fn(() => 'sans-serif');
  return {
    theme: { color: () => new THREE.Color(0.2, 0.4, 0.8), font },
    fontReads: () => font.mock.calls.length,
  };
}

/** A 2D context that records the texts drawn on it; jsdom has no canvas of its own. */
function recordTexts(): string[] {
  const texts: string[] = [];
  const context = {
    clearRect: vi.fn(),
    beginPath: vi.fn(),
    roundRect: vi.fn(),
    fill: vi.fn(),
    fillText: (text: string): void => {
      texts.push(text);
    },
  };
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(
    context as unknown as ReturnType<HTMLCanvasElement['getContext']>,
  );
  return texts;
}

function plateOf(model: THREE.Object3D): TextPlate {
  const plate = findTextPlate(model);
  if (!plate) throw new Error('the backpack has no text plate');
  return plate;
}

function textureOf(plate: TextPlate): THREE.Texture | null {
  return (plate.material as THREE.MeshStandardMaterial).map;
}

describe('buildBackpackModel', () => {
  afterEach(() => vi.restoreAllMocks());

  it('starts the plate with the course emblem', () => {
    const texts = recordTexts();

    buildBackpackModel({ emblemText: 'PR' }, countingTheme().theme);

    expect(texts).toEqual(['PR']);
  });

  it('writes another text on the same plate, in place, without reading the page again', () => {
    const texts = recordTexts();
    const { theme, fontReads } = countingTheme();
    const plate = plateOf(buildBackpackModel({ emblemText: 'PR' }, theme));
    const texture = textureOf(plate);
    const version = texture?.version ?? 0;
    const readsAtBuild = fontReads();

    plate.writeText('3');
    plate.writeText('4');

    expect(texts).toEqual(['PR', '3', '4']);
    // Same texture, marked for upload: the next frame shows the new text.
    expect(textureOf(plate)).toBe(texture);
    expect(texture?.version).toBeGreaterThan(version);
    expect(fontReads()).toBe(readsAtBuild);
  });

  it('brings back the course emblem when the text is cleared', () => {
    const texts = recordTexts();
    const plate = plateOf(buildBackpackModel({ emblemText: 'PR' }, countingTheme().theme));

    plate.writeText('3');
    plate.writeText(null);

    expect(texts).toEqual(['PR', '3', 'PR']);
  });

  it('keeps the plate writable in a copy of the model', () => {
    const texts = recordTexts();
    const copy = buildBackpackModel({ emblemText: 'PR' }, countingTheme().theme).clone();

    plateOf(copy).writeText('5');

    expect(texts).toEqual(['PR', '5']);
  });

  it('uploads nothing where the canvas cannot draw', () => {
    vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockReturnValue(null);
    const plate = plateOf(buildBackpackModel({ emblemText: 'PR' }, countingTheme().theme));
    const version = textureOf(plate)?.version;

    plate.writeText('3');

    expect(textureOf(plate)?.version).toBe(version);
  });
});
