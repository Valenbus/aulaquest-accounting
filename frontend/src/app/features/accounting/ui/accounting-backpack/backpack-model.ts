import * as THREE from 'three';
import { RoundedBoxGeometry } from 'three/examples/jsm/geometries/RoundedBoxGeometry.js';

import type { BackpackTone, CourseBackpack } from '../../data-access/accounting.models';
import { FLAP_NAME, MOUTH_NAME, TextPlate } from '../item-viewer-3d/item-stage';
import type { PlateWriter, StageTheme } from '../item-viewer-3d/item-stage';

/** UI Kit accent of each backpack tone a course may set. */
const TONE_TOKENS: Record<BackpackTone, string> = {
  red: '--accent-danger-fill',
  green: '--accent-success-fill',
  cyan: '--accent-secondary-fill',
  gold: '--accent-gold-fill',
  magenta: '--accent-primary-fill',
};

/** Pixels of the emblem plate texture; enough to stay sharp at the size the showcase draws. */
const PLATE_WIDTH = 256;
const PLATE_HEIGHT = 176;

/** Turned a little to the left, so the side pocket shows, as a game item showcase does. */
const SHOWCASE_TURN = -0.45;

/** Back top edge of the flap: the flap swings open around it when an item is stored. */
const FLAP_HINGE = new THREE.Vector3(0, 1.3, -0.36);

/**
 * Three.js model of a course backpack, built from geometries: a rounded body in the course
 * color, a flap with a gold clasp, a carry handle, side pockets and a front pocket with a
 * plate. The plate shows the course emblem until the stage writes another text on it
 * ({@link TextPlate}), e.g. how many items are equipped. Lit by the stage, so it has real
 * volume and shadows. Every geometry, material and texture belongs to the returned group; the
 * stage frees them.
 * @param backpack the course backpack: its tone and its emblem
 * @param theme reads the theme colors and fonts
 * @returns the backpack standing at the origin, turned three quarters
 */
export function buildBackpackModel(backpack: CourseBackpack, theme: StageTheme): THREE.Group {
  // Without a course tone it takes the accent the user picked, as the 2D backpack does:
  // `AccentService` rewrites this token, and without a choice it is the theme's own accent.
  const pack = theme.color(backpack.tone ? TONE_TOKENS[backpack.tone] : '--accent-primary-fill');
  const light = pack.clone().lerp(new THREE.Color(1, 1, 1), 0.06);
  const shade = pack.clone().multiplyScalar(0.62);
  const deep = pack.clone().multiplyScalar(0.28);
  const gold = theme.color('--accent-gold-fill');

  const fabric = (color: THREE.Color): THREE.MeshStandardMaterial =>
    new THREE.MeshStandardMaterial({ color, roughness: 0.6, metalness: 0.05 });
  const box = (
    size: [number, number, number],
    radius: number,
    material: THREE.Material,
    position: [number, number, number],
  ): THREE.Mesh => {
    const mesh = new THREE.Mesh(new RoundedBoxGeometry(...size, 4, radius), material);
    mesh.position.set(...position);
    return mesh;
  };

  // Dark lining of a hollow part: only its inner faces are drawn, so through the opening it
  // shows the inner walls and the bottom with nothing over them.
  const liningMaterial = new THREE.MeshStandardMaterial({
    color: deep.clone().multiplyScalar(0.6),
    roughness: 0.9,
    side: THREE.BackSide,
  });
  const lining = (
    size: [number, number, number],
    position: [number, number, number],
  ): THREE.Mesh => {
    const mesh = new THREE.Mesh(new THREE.BoxGeometry(...size), liningMaterial);
    mesh.position.set(...position);
    return mesh;
  };

  const model = new THREE.Group();
  model.add(
    // Body, a little wider than tall, with a darker base it stands on. Its upper part is the
    // open walls below; this is the full part under them.
    box([1.05, 0.8, 0.7], 0.18, fabric(pack), [0, 0.5, 0]),
    box([1.09, 0.2, 0.74], 0.08, fabric(shade), [0, 0.1, 0]),
    // Seam under the flap.
    box([1.07, 0.05, 0.72], 0.02, fabric(shade), [0, 0.91, 0]),
    // Side pockets.
    box([0.16, 0.62, 0.48], 0.07, fabric(shade), [-0.58, 0.56, 0]),
    box([0.16, 0.62, 0.48], 0.07, fabric(shade), [0.58, 0.56, 0]),
    // Front pocket.
    box([0.8, 0.62, 0.2], 0.08, fabric(shade), [0, 0.56, 0.37]),
  );

  // Upper part of the body: rounded walls around an opening, lined inside, so the open
  // backpack is empty. Hidden under the flap while it is shut.
  const walls = shell([1, 0.66, 0.15], [0.82, 0.48, 0.08], 0.46, fabric(pack));
  walls.position.y = 0.81;
  // Where a stored item drops in: the middle of the opening.
  const mouth = new THREE.Object3D();
  mouth.name = MOUTH_NAME;
  mouth.position.set(0, FLAP_HINGE.y, 0);
  model.add(walls, lining([0.75, 0.38, 0.4], [0, 1.11, 0]), mouth);

  // Flap over the top, a little wider than the body and hollow like it: rounded sides under a
  // top, lined inside. It carries the gold clasp that closes it and the carry handle, and all
  // of it hangs from the hinge, so the stage swings it open as one piece and nothing stands
  // over the opening.
  const metal = new THREE.MeshStandardMaterial({ color: gold, roughness: 0.3, metalness: 0.65 });
  const strap = new THREE.MeshStandardMaterial({ color: deep, roughness: 0.75 });
  const flap = new THREE.Group();
  flap.name = FLAP_NAME;
  flap.position.copy(FLAP_HINGE);
  const { x, y, z } = FLAP_HINGE;
  const flapSides = shell([1.06, 0.71, 0.16], [0.92, 0.57, 0.09], 0.34, fabric(light));
  flapSides.position.set(-x, 0.94 - y, 0.01 - z);
  const handle = new THREE.Mesh(new THREE.TorusGeometry(0.22, 0.05, 12, 32, Math.PI), strap);
  handle.position.set(-x, 1.42 - y, -z);
  flap.add(
    flapSides,
    box([1.11, 0.12, 0.76], 0.06, fabric(light), [-x, 1.35 - y, 0.01 - z]),
    lining([0.85, 0.34, 0.5], [-x, 1.1 - y, 0.01 - z]),
    box([0.17, 0.24, 0.08], 0.03, metal, [-x, 0.95 - y, 0.41 - z]),
    handle,
    box([0.13, 0.06, 0.13], 0.02, strap, [-0.22 - x, 1.42 - y, -z]),
    box([0.13, 0.06, 0.13], 0.02, strap, [0.22 - x, 1.42 - y, -z]),
  );
  model.add(flap);

  // Plate on the front pocket, with a text the stage can rewrite in place.
  const emblem = emblemPlate(backpack, pack, theme);
  const plate = new TextPlate(
    new THREE.PlaneGeometry(0.64, 0.44),
    new THREE.MeshStandardMaterial({ map: emblem.texture, roughness: 0.5, transparent: true }),
    emblem.write,
  );
  plate.position.set(0, 0.56, 0.475);
  model.add(plate);

  model.traverse(child => {
    if (child instanceof THREE.Mesh) {
      child.castShadow = true;
      child.receiveShadow = true;
    }
  });
  model.rotation.y = SHOWCASE_TURN;
  return model;
}

/**
 * Rounded walls standing up from y 0, `depth` tall plus a rounded hem at each end, around an
 * opening: a rounded rectangle with a rounded hole, extruded upwards.
 * @param outer width, depth and corner radius of the outside
 * @param hole width, depth and corner radius of the opening
 */
function shell(
  outer: [number, number, number],
  hole: [number, number, number],
  depth: number,
  material: THREE.Material,
): THREE.Mesh {
  const shape = new THREE.Shape();
  roundedRect(shape, ...outer);
  const opening = new THREE.Path();
  roundedRect(opening, ...hole);
  shape.holes.push(opening);
  const geometry = new THREE.ExtrudeGeometry(shape, {
    depth,
    bevelThickness: 0.03,
    bevelSize: 0.025,
    bevelSegments: 3,
    curveSegments: 8,
  });
  const mesh = new THREE.Mesh(geometry, material);
  mesh.rotation.x = -Math.PI / 2;
  return mesh;
}

/**
 * Draws a rounded rectangle centered at the origin on `path`, as the outline of a shape or of
 * a hole in it.
 */
function roundedRect(path: THREE.Path, width: number, height: number, radius: number): void {
  const x = width / 2;
  const y = height / 2;
  path
    .moveTo(-x + radius, -y)
    .lineTo(x - radius, -y)
    .quadraticCurveTo(x, -y, x, -y + radius)
    .lineTo(x, y - radius)
    .quadraticCurveTo(x, y, x - radius, y)
    .lineTo(-x + radius, y)
    .quadraticCurveTo(-x, y, -x, y - radius)
    .lineTo(-x, -y + radius)
    .quadraticCurveTo(-x, -y, -x + radius, -y);
}

/**
 * Plate of the front pocket: a light rounded plate with a darker frame and a short text, drawn
 * on a canvas. It starts with the course emblem text; an emblem that is only an icon leaves it
 * blank, since the kit icons are components, not something a canvas can draw. The colors and
 * the font are resolved once, so a rewrite reads nothing from the page and keeps no theme.
 * @returns the texture and the function that draws another text on it in place
 */
function emblemPlate(
  backpack: CourseBackpack,
  pack: THREE.Color,
  theme: StageTheme,
): { texture: THREE.CanvasTexture; write: PlateWriter } {
  const canvas = document.createElement('canvas');
  canvas.width = PLATE_WIDTH;
  canvas.height = PLATE_HEIGHT;
  const context = canvas.getContext('2d');
  const own = backpack.emblemText ?? null;
  const frameColor = `#${pack.clone().multiplyScalar(0.55).getHexString()}`;
  const faceColor = `#${pack
    .clone()
    .lerp(new THREE.Color(1, 1, 1), 0.6)
    .getHexString()}`;
  const textColor = `#${pack.clone().multiplyScalar(0.6).getHexString()}`;
  // The same font as the 2D backpack, so the text looks alike whether WebGL loaded or not.
  const font = `700 96px ${theme.font('--font-retro')}`;
  const paint = (canvasContext: CanvasRenderingContext2D, text: string | null): void => {
    const frame = 14;
    canvasContext.clearRect(0, 0, PLATE_WIDTH, PLATE_HEIGHT);
    canvasContext.fillStyle = frameColor;
    canvasContext.beginPath();
    canvasContext.roundRect(0, 0, PLATE_WIDTH, PLATE_HEIGHT, 28);
    canvasContext.fill();
    canvasContext.fillStyle = faceColor;
    canvasContext.beginPath();
    canvasContext.roundRect(frame, frame, PLATE_WIDTH - frame * 2, PLATE_HEIGHT - frame * 2, 18);
    canvasContext.fill();
    if (text) {
      canvasContext.fillStyle = textColor;
      canvasContext.font = font;
      canvasContext.textAlign = 'center';
      canvasContext.textBaseline = 'middle';
      canvasContext.fillText(text, PLATE_WIDTH / 2, PLATE_HEIGHT / 2 + 4);
    }
  };
  if (context) paint(context, own);
  const texture = new THREE.CanvasTexture(canvas);
  texture.colorSpace = THREE.SRGBColorSpace;
  texture.anisotropy = 4;
  const write: PlateWriter = text => {
    // Without a 2D context nothing is drawn, so there is nothing new to upload either.
    if (!context) return;
    paint(context, text ?? own);
    texture.needsUpdate = true;
  };
  return { texture, write };
}
