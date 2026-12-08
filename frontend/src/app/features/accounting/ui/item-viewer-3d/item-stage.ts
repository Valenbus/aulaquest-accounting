import * as THREE from 'three';
import type { GLTF } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js';
import { OrbitControls } from 'three/examples/jsm/controls/OrbitControls.js';

import { releaseRenderer } from '../../../../core/three/release-renderer';
import type { ItemArt } from '../../data-access/item-art';
import { buildItemDropMesh } from './item-drop-voxels';

/** Colors of the stage, resolved from the theme tokens by the component that owns it. */
export interface StageColors {
  /** Glowing rings of the platform, from the outer one in. */
  rings: THREE.Color[];
  /** Body of the platform. */
  base: THREE.Color;
  /** Light the platform throws up at the item. */
  glow: THREE.Color;
}

/** Reads the theme, so a model built in code takes its colors and fonts from the tokens. */
export interface StageTheme {
  /** The color a token holds, e.g. `--accent-danger-fill`. */
  color(token: string): THREE.Color;
  /** The font family a token holds, e.g. `--font-display`. */
  font(token: string): string;
}

/** Height of the top of the platform; a model stands on it. */
const PLATFORM_TOP = 0.16;

/** Height a model is scaled to, so any model fills the stage the same way. */
const MODEL_HEIGHT = 2;

/** Gap between the platform and the floating model at the lowest point of its float. */
const FLOAT_GAP = 0.12;

/** How far and how fast the model floats up and down: subtle, about 4 seconds a cycle. */
const FLOAT_AMPLITUDE = 0.05;
const FLOAT_SPEED = 1.5;
/** Turn of a spinning model: one full turn every 4 seconds. */
const SPIN_RADIANS_PER_MS = (2 * Math.PI) / 4000;

/**
 * Name of the part of a model that swings open when something is stored in it, e.g. the flap
 * of the backpack. Its origin is the hinge; it opens by turning back around its X axis.
 */
export const FLAP_NAME = 'stash-flap';

/** Name of the point of a model where a stored item drops in, e.g. the top of the backpack. */
export const MOUTH_NAME = 'stash-mouth';

/**
 * Draws a text on a plate in place, with no new model, so an animation running goes on. `null`
 * draws the plate's own text again, the one its model started with.
 */
export type PlateWriter = (text: string | null) => void;

/**
 * Part of a model that shows a short text, e.g. the plate on the backpack pocket. The stage
 * finds it by its class and writes on it with {@link TextPlate.writeText}.
 */
export class TextPlate extends THREE.Mesh<THREE.BufferGeometry, THREE.Material> {
  /** Draws a text on this plate; a copy shares it, as it shares the material it draws on. */
  writeText: PlateWriter;

  constructor(
    geometry?: THREE.BufferGeometry,
    material?: THREE.Material,
    writeText: PlateWriter = () => undefined,
  ) {
    super(geometry, material);
    this.writeText = writeText;
  }

  /** `clone()` builds with no writer and then copies: the writer is copied too. */
  override copy(source: this, recursive?: boolean): this {
    super.copy(source, recursive);
    this.writeText = source.writeText;
    return this;
  }
}

/**
 * The first text plate of a model, or `null` when it has none.
 * @param object the model to look in
 */
export function findTextPlate(object: THREE.Object3D): TextPlate | null {
  let plate: TextPlate | null = null;
  object.traverse(child => {
    if (!plate && child instanceof TextPlate) plate = child;
  });
  return plate;
}

/** Whether an item goes into the model or comes out of it. */
export type StashDirection = 'in' | 'out';

/** Where every moving part of the stash animation is at one moment. */
interface StashPose {
  /** How open the flap is, from 0 (shut) to 1. */
  open: number;
  /** Height of the gem over the mouth; below 0 it is inside. */
  gemHeight: number;
  /** Size of the gem, from 0 (hidden) to 1. */
  gemScale: number;
  /** How much the model is squashed; it springs back through negative values. */
  squash: number;
}

/**
 * How long each stash animation takes (giving back is slower, so the push reads), how far the
 * flap opens, how high over the mouth the item shows up and how much the model squashes, the
 * same as an item lands or before it is pushed out.
 */
const STASH_DURATION: Record<StashDirection, number> = { in: 2200, out: 2000 };
/** Past upright, so the open flap falls back behind the model and the opening shows. */
const FLAP_OPEN_ANGLE = 2.2;
const FLAP_OPEN_DURATION = 540;
const INTRO_TURN_DURATION = 650;
const INTRO_FLAP_DELAY = 150;
const DROP_HEIGHT = 0.6;
const STASH_SQUASH = 0.15;
/** Scale of a voxel item drop relative to its 1-unit bounds so it fits neatly into the mouth. */
const ITEM_DROP_SCALE = 0.3;

/**
 * The camera looks down at the platform, as a game item showcase does, high enough to see into
 * an open backpack.
 */
const CAMERA_POSITION = new THREE.Vector3(0, 3.4, 6.2);
const CAMERA_TARGET = new THREE.Vector3(0, 1, 0);

/**
 * Three.js stage of one item: a platform with glowing rings, lights and, when the item has a
 * model, the model floating over it, turned with the mouse within limits. Owns every Three.js
 * object it creates and frees them all in `dispose()`. The animation frame only runs while a
 * model is shown, motion is allowed and the stage is on screen; otherwise it draws on demand.
 */
export class ItemStage {
  private readonly renderer: THREE.WebGLRenderer;
  private readonly scene = new THREE.Scene();
  private readonly camera = new THREE.PerspectiveCamera(38, 1, 0.1, 50);
  private readonly loader = new GLTFLoader();
  /** Holds the model; it is what floats, so the model keeps its own fitted position. */
  private readonly pivot = new THREE.Group();
  private readonly motion: boolean;
  private controls: OrbitControls | null = null;
  private model: THREE.Object3D | null = null;
  /** Part of the model that opens to take an item in, when it has one. */
  private flap: THREE.Object3D | null = null;
  /** Where the stored item drops in, when the model has such a point. */
  private mouth: THREE.Object3D | null = null;
  /** Plate of the model shown, when it has one. */
  private plate: TextPlate | null = null;
  /** A text came while an item was moving: it is written when the item is in, or out. */
  private platePending = false;
  /** Text for the plate, kept for the next model; `null` keeps the model's own. */
  private plateText: string | null = null;
  /** Glowing gem that stands for the stored item while it drops in; the stage owns it. */
  private readonly defaultDrop: THREE.Mesh;
  /** Active custom item drop mesh (voxelized sprite), if any. */
  private customDrop: THREE.Group | null = null;
  /** Active drop object being animated (custom drop or default gem). */
  private currentDrop: THREE.Object3D;
  /** When the running stash animation started, or `null` when none runs. */
  private stashStart: number | null = null;
  private stashDirection: StashDirection = 'in';
  private openStart: number | null = null;
  private openFrom = 0;
  private openTurnStart: number | null = null;
  private openTurnFrom = 0;
  private finishOpen: (() => void) | null = null;
  private continuous = true;
  /** Whether the model turns around on its own (see `setSpin`). */
  private spinning = false;
  /** The spin stopped and the model turns back to the front, the short way. */
  private spinReturning = false;
  /** Time of the last frame that turned the model, so the turn follows the clock. */
  private lastSpinTime: number | null = null;
  private frame = 0;
  private onScreen = true;
  /** Bumped on every load, so a slow load that was replaced never shows. */
  private loadId = 0;

  /**
   * @param canvas canvas the stage draws on; the caller keeps it in the page
   * @param colors platform and light colors, from the theme
   * @param motion whether the model may float (off with `prefers-reduced-motion`)
   * @throws when WebGL is not available; the caller shows its fallback then
   */
  constructor(canvas: HTMLCanvasElement, colors: StageColors, motion: boolean) {
    this.motion = motion;
    this.renderer = new THREE.WebGLRenderer({ canvas, antialias: true, alpha: true });
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
    this.renderer.shadowMap.enabled = true;
    this.renderer.shadowMap.type = THREE.PCFSoftShadowMap;

    this.camera.position.copy(CAMERA_POSITION);
    this.camera.lookAt(CAMERA_TARGET);
    this.addLights(colors);
    this.scene.add(buildPlatform(colors));
    this.defaultDrop = buildDrop(colors);
    this.currentDrop = this.defaultDrop;
    this.scene.add(this.pivot);
  }

  /** Matches the drawing buffer to the size the canvas takes in the page. */
  resize(width: number, height: number): void {
    if (width === 0 || height === 0) return;
    this.renderer.setSize(width, height, false);
    this.camera.aspect = width / height;
    this.camera.updateProjectionMatrix();
    this.draw();
  }

  /**
   * Turns the model around while `on`; never with reduced motion. Turned off, the model goes
   * back to the front it had before.
   */
  setSpin(on: boolean): void {
    const wasSpinning = this.spinning;
    this.spinning = on && this.motion;
    this.spinReturning = !this.spinning && (wasSpinning || this.spinReturning);
    this.lastSpinTime = null;
    this.play();
  }

  /** Pauses the animation while the stage is scrolled out of view. */
  setOnScreen(onScreen: boolean): void {
    this.onScreen = onScreen;
    this.lastSpinTime = null;
    if (onScreen) {
      this.play();
      this.draw();
    } else if (this.openStart !== null) {
      this.setFlapOpen();
    } else this.pause();
  }

  /**
   * Shows the model at `url` over the platform, or none with `null`.
   * @returns whether a model is shown now; `false` when there is none or it failed to load
   */
  async setModel(url: string | null): Promise<boolean> {
    const id = ++this.loadId;
    this.clearModel();
    if (!url) return false;
    let gltf: GLTF;
    try {
      gltf = await this.loader.loadAsync(url);
    } catch {
      return false;
    }
    if (id !== this.loadId) {
      disposeObject(gltf.scene);
      return false;
    }
    this.place(gltf.scene);
    return true;
  }

  /**
   * Shows an object built in code over the platform, or none with `null`. The stage owns it
   * from then on and frees it when it is replaced or the stage is disposed.
   */
  setObject(object: THREE.Object3D | null): void {
    this.loadId++;
    this.clearModel();
    if (object) this.place(object);
  }

  /**
   * Writes a text on the plate of the model ({@link TextPlate}), now and on every model shown
   * later. A model with no plate ignores it.
   * @param text the text, or `null` to bring back the text the model started with
   */
  setPlateText(text: string | null): void {
    if (text === this.plateText) return;
    this.plateText = text;
    if (!this.plate) return;
    // The count changes when the item is in the backpack, or out of it, not while it moves.
    if (this.stashStart !== null) {
      this.platePending = true;
      return;
    }
    this.plate.writeText(text);
    this.draw();
  }

  /**
   * Plays the model taking an item in (`'in'`): its flap opens, the item (or glowing gem fallback)
   * drops in through the mouth and the model squashes as it lands; or giving one back (`'out'`):
   * the model squeezes, the item shoots up out of the mouth and vanishes. Does nothing without
   * motion, off screen or without a model.
   */
  stash(direction: StashDirection, art?: ItemArt | null): void {
    if (!this.motion || !this.onScreen || !this.model) return;
    this.stashDirection = direction;
    this.stashStart = performance.now();
    this.clearCustomDrop();
    if (art) {
      this.customDrop = buildItemDropMesh(art);
    }
    this.currentDrop = this.customDrop ?? this.defaultDrop;
    this.mouth?.add(this.currentDrop);
  }

  /** Opens the backpack flap and leaves it open; other models complete immediately. */
  openFlap(intro = false): Promise<void> {
    this.cancelOpen();
    this.stashStart = null;
    this.clearCustomDrop();
    if (!this.flap || !this.motion || !this.onScreen) {
      this.setFlapOpen();
      return Promise.resolve();
    }
    if (intro) {
      this.pivot.rotation.y = THREE.MathUtils.degToRad(-150);
      this.openTurnFrom = this.pivot.rotation.y;
      this.openTurnStart = performance.now();
    }
    this.openFrom = this.flap.rotation.x;
    this.openStart = performance.now() + (intro ? INTRO_FLAP_DELAY : 0);
    this.play();
    return new Promise(resolve => {
      this.finishOpen = resolve;
    });
  }

  /** Restores an already opened model without replaying its animation. */
  setFlapOpen(): void {
    this.cancelOpen();
    this.flap?.rotation.set(-FLAP_OPEN_ANGLE, 0, 0);
    this.continuous = false;
    if (this.controls) this.controls.enableDamping = false;
    this.pause();
    this.draw();
  }

  /** Frees the renderer, the controls and every geometry, material and texture of the scene. */
  dispose(): void {
    this.loadId++;
    this.cancelOpen();
    this.pause();
    this.controls?.dispose();
    this.controls = null;
    this.clearCustomDrop();
    disposeObject(this.defaultDrop);
    disposeObject(this.scene);
    releaseRenderer(this.renderer);
  }

  private addLights(colors: StageColors): void {
    this.scene.add(new THREE.HemisphereLight(0xffffff, colors.base, 0.7));

    const key = new THREE.DirectionalLight(0xffffff, 1.9);
    key.position.set(2.5, 5, 3.5);
    key.castShadow = true;
    key.shadow.mapSize.set(512, 512);
    key.shadow.radius = 4;
    key.shadow.camera.near = 1;
    key.shadow.camera.far = 15;
    this.scene.add(key);

    // Rim lights in the colors of the rings, so the edges of the item pick up the platform glow.
    const [outer, , , inner] = colors.rings;
    const left = new THREE.PointLight(outer, 3, 8);
    left.position.set(-2.4, 1.8, -0.4);
    const right = new THREE.PointLight(inner ?? outer, 3, 8);
    right.position.set(2.4, 1.4, -0.8);
    const under = new THREE.PointLight(colors.glow, 0.8, 3);
    under.position.set(0, PLATFORM_TOP + 0.15, 1.6);
    this.scene.add(left, right, under);
  }

  /**
   * Turning with the mouse, within limits so the item never leaves view. No panning and no
   * zoom: the wheel scrolls the page, and the item always fits the stage the same way.
   */
  private addControls(): void {
    if (this.controls) return;
    const controls = new OrbitControls(this.camera, this.renderer.domElement);
    controls.target.copy(CAMERA_TARGET);
    controls.enablePan = false;
    controls.enableZoom = false;
    controls.enableDamping = this.motion;
    controls.minPolarAngle = Math.PI / 4;
    controls.maxPolarAngle = Math.PI / 2.1;
    controls.addEventListener('change', this.draw);
    controls.update();
    this.controls = controls;
  }

  private place(object: THREE.Object3D): void {
    this.model = object;
    this.flap = object.getObjectByName(FLAP_NAME) ?? null;
    this.mouth = object.getObjectByName(MOUTH_NAME) ?? null;
    this.plate = findTextPlate(object);
    // A new model starts with its own text: only a text set before is written on it.
    if (this.plateText !== null) this.plate?.writeText(this.plateText);
    fitModel(object);
    object.traverse(child => {
      if (child instanceof THREE.Mesh) {
        child.castShadow = true;
        child.receiveShadow = true;
      }
    });
    this.pivot.add(object);
    this.addControls();
    this.play();
    this.draw();
  }

  private clearModel(): void {
    if (!this.model) return;
    this.cancelOpen();
    this.clearCustomDrop();
    this.pivot.remove(this.model);
    disposeObject(this.model);
    this.model = null;
    this.flap = null;
    this.mouth = null;
    this.plate = null;
    this.platePending = false;
    this.stashStart = null;
    this.pivot.scale.set(1, 1, 1);
    this.controls?.removeEventListener('change', this.draw);
    this.controls?.dispose();
    this.controls = null;
    this.camera.position.copy(CAMERA_POSITION);
    this.camera.lookAt(CAMERA_TARGET);
    this.pause();
    this.draw();
  }

  private play(): void {
    if (this.frame !== 0 || !this.onScreen || !this.model) return;
    if (
      !(this.motion && this.continuous) &&
      !this.spinning &&
      !this.spinReturning &&
      this.openStart === null &&
      this.openTurnStart === null
    )
      return;
    this.frame = requestAnimationFrame(this.tick);
  }

  private pause(): void {
    if (this.frame !== 0) cancelAnimationFrame(this.frame);
    this.frame = 0;
  }

  private readonly tick = (time: number): void => {
    if (this.motion && this.continuous) {
      this.pivot.position.y = FLOAT_AMPLITUDE * Math.sin((time / 1000) * FLOAT_SPEED);
    }
    if (this.spinning || this.spinReturning) {
      const elapsed = this.lastSpinTime === null ? 0 : time - this.lastSpinTime;
      this.lastSpinTime = time;
      if (this.spinning) {
        this.pivot.rotation.y += elapsed * SPIN_RADIANS_PER_MS;
      } else {
        // Back to the front the short way, twice as fast as the spin.
        const angle = Math.atan2(Math.sin(this.pivot.rotation.y), Math.cos(this.pivot.rotation.y));
        const step = elapsed * SPIN_RADIANS_PER_MS * 2;
        this.pivot.rotation.y = Math.abs(angle) <= step ? 0 : angle - Math.sign(angle) * step;
        if (this.pivot.rotation.y === 0) this.spinReturning = false;
      }
    }
    this.animateStash(time);
    const opening = this.openStart !== null;
    if (opening && this.flap) {
      const progress = clamp01((time - this.openStart!) / FLAP_OPEN_DURATION);
      this.flap.rotation.x = this.openFrom + (-FLAP_OPEN_ANGLE - this.openFrom) * easeOut(progress);
      if (progress === 1) {
        this.openStart = null;
        this.continuous = false;
        if (this.controls) this.controls.enableDamping = false;
      }
    }
    const turning = this.openTurnStart !== null;
    if (turning) {
      const progress = clamp01((time - this.openTurnStart!) / INTRO_TURN_DURATION);
      this.pivot.rotation.y = this.openTurnFrom * (1 - easeOut(progress));
      if (progress === 1) this.openTurnStart = null;
    }
    this.controls?.update();
    this.renderer.render(this.scene, this.camera);
    this.frame = 0;
    this.play();
    if (opening && this.openStart === null && this.openTurnStart === null) {
      const finish = this.finishOpen;
      this.finishOpen = null;
      finish?.();
    }
  };

  private cancelOpen(): void {
    this.openStart = null;
    this.openTurnStart = null;
    const finish = this.finishOpen;
    this.finishOpen = null;
    finish?.();
  }

  /** One frame of the running stash animation, in the direction it was started with. */
  private animateStash(time: number): void {
    if (this.stashStart === null) return;
    const t = (time - this.stashStart) / STASH_DURATION[this.stashDirection];
    if (t >= 1) {
      this.stashStart = null;
      this.flap?.rotation.set(0, 0, 0);
      this.pivot.scale.set(1, 1, 1);
      this.clearCustomDrop();
      if (this.platePending) this.plate?.writeText(this.plateText);
      this.platePending = false;
      return;
    }
    const pose = this.stashDirection === 'in' ? stashInPose(t) : stashOutPose(t);
    this.flap?.rotation.set(-FLAP_OPEN_ANGLE * pose.open, 0, 0);
    this.currentDrop.visible = pose.gemScale > 0;
    this.currentDrop.position.y = pose.gemHeight;
    const scale =
      this.currentDrop === this.defaultDrop ? pose.gemScale : pose.gemScale * ITEM_DROP_SCALE;
    this.currentDrop.scale.setScalar(Math.max(scale, 0.0001));
    this.currentDrop.rotation.y = t * 14;
    this.pivot.scale.set(1 + pose.squash / 2, 1 - pose.squash, 1 + pose.squash / 2);
  }

  private clearCustomDrop(): void {
    this.defaultDrop.removeFromParent();
    if (this.customDrop) {
      this.customDrop.removeFromParent();
      disposeObject(this.customDrop);
      this.customDrop = null;
    }
    this.currentDrop = this.defaultDrop;
  }

  /** One frame on demand: after a resize, a turn of the controls or with the loop paused. */
  private readonly draw = (): void => {
    if (this.frame === 0) this.renderer.render(this.scene, this.camera);
  };
}

/**
 * Platform the item stands on: a dark disc with a lit top and glowing rings, built from
 * Three.js geometries.
 * @param colors theme colors of the rings, the disc and the glow
 * @returns the platform, centered at the origin
 */
function buildPlatform(colors: StageColors): THREE.Group {
  const platform = new THREE.Group();

  const base = new THREE.Mesh(
    new THREE.CylinderGeometry(1.5, 1.65, PLATFORM_TOP, 64),
    new THREE.MeshStandardMaterial({ color: colors.base, metalness: 0.4, roughness: 0.55 }),
  );
  base.position.y = PLATFORM_TOP / 2;
  base.receiveShadow = true;
  platform.add(base);

  const top = new THREE.Mesh(
    new THREE.CircleGeometry(1.42, 64),
    new THREE.MeshStandardMaterial({
      color: colors.base,
      emissive: colors.glow,
      emissiveIntensity: 0.35,
      metalness: 0.2,
      roughness: 0.7,
    }),
  );
  top.rotation.x = -Math.PI / 2;
  top.position.y = PLATFORM_TOP + 0.002;
  top.receiveShadow = true;
  platform.add(top);

  const radii = [1.58, 1.3, 1.02, 0.74];
  colors.rings.forEach((color, index) => {
    const radius = radii[index] ?? radii[radii.length - 1];
    const y = index === 0 ? PLATFORM_TOP * 0.55 : PLATFORM_TOP + 0.01;
    platform.add(ring(radius, 0.018, color, 1, y));
    // A wider, faint ring over it reads as the glow of the line.
    platform.add(ring(radius, 0.06, color, 0.28, y));
  });

  return platform;
}

/** Depth under the mouth where the gem counts as inside the model. */
const GEM_INSIDE = -0.25;

/**
 * Storing, at `t` from 0 to 1: the flap opens; the gem pops up over the mouth, hangs there
 * turning and drops in, shrinking as it goes through; the model is slammed down as the gem
 * hits the bottom and wobbles back while the flap shuts.
 */
function stashInPose(t: number): StashPose {
  const open = t < 0.18 ? easeOut(t / 0.18) : t < 0.62 ? 1 : 1 - easeIn((t - 0.62) / 0.1);
  const pop = easeOut(clamp01((t - 0.08) / 0.12));
  const shrink = t > 0.5 ? 1 - (t - 0.5) / 0.1 : 1;
  const fall = t > 0.32 ? easeIn((t - 0.32) / 0.28) : 0;
  const hover = 0.04 * Math.sin(t * 40) * (1 - fall);
  return {
    open: Math.max(open, 0),
    gemHeight: DROP_HEIGHT * (1 - fall) + GEM_INSIDE * fall + hover,
    gemScale: t > 0.08 && t < 0.6 ? pop * Math.max(shrink, 0) : 0,
    squash: landing(t),
  };
}

/**
 * Giving back, at `t` from 0 to 1: the flap opens; the model slowly squeezes down, then lets
 * go at once, stretching up as it pushes the gem out, and wobbles back; the gem shoots up out
 * of the mouth growing, hangs there turning and vanishes upwards; the flap shuts.
 */
function stashOutPose(t: number): StashPose {
  const open = t < 0.12 ? easeOut(t / 0.12) : t < 0.8 ? 1 : 1 - easeIn((t - 0.8) / 0.1);
  const rise = easeOut(clamp01((t - 0.34) / 0.18));
  const grow = easeOut(clamp01((t - 0.34) / 0.1));
  const vanish = clamp01((t - 0.68) / 0.12);
  const hover = 0.04 * Math.sin(t * 40) * rise;
  return {
    open: Math.max(open, 0),
    gemHeight: GEM_INSIDE + (DROP_HEIGHT - GEM_INSIDE) * rise + 0.15 * easeIn(vanish) + hover,
    gemScale: t > 0.34 && t < 0.8 ? grow * (1 - vanish) : 0,
    squash: push(t),
  };
}

/**
 * The squeeze before pushing an item out: down slowly from 0.1 to 0.34, then released into a
 * stretch that wobbles back to rest by 0.64.
 */
function push(t: number): number {
  if (t < 0.1 || t > 0.64) return 0;
  if (t < 0.34) return STASH_SQUASH * easeIn((t - 0.1) / 0.24);
  return release((t - 0.34) / 0.3);
}

/**
 * The impact of a stored item: slammed down fast from 0.6, as the gem hits the bottom, then
 * released into a stretch that wobbles back to rest by 0.95.
 */
function landing(t: number): number {
  if (t < 0.6 || t > 0.95) return 0;
  if (t < 0.65) return STASH_SQUASH * easeOut((t - 0.6) / 0.05);
  return release((t - 0.65) / 0.3);
}

/** From fully squashed at 0, a stretch that wobbles back to rest at 1. */
function release(t: number): number {
  return STASH_SQUASH * Math.cos(t * Math.PI * 2.5) * (1 - t);
}

function clamp01(t: number): number {
  return Math.min(Math.max(t, 0), 1);
}

/**
 * Gem that stands for any stored item while it drops into a model: a small octahedron that
 * glows in the color of the platform light.
 */
function buildDrop(colors: StageColors): THREE.Mesh {
  const gem = new THREE.Mesh(
    new THREE.OctahedronGeometry(0.2),
    new THREE.MeshStandardMaterial({
      color: colors.glow,
      emissive: colors.glow,
      emissiveIntensity: 0.9,
      metalness: 0.3,
      roughness: 0.25,
      flatShading: true,
    }),
  );
  gem.castShadow = true;
  return gem;
}

function ring(
  radius: number,
  tube: number,
  color: THREE.Color,
  opacity: number,
  y: number,
): THREE.Mesh {
  const mesh = new THREE.Mesh(
    new THREE.TorusGeometry(radius, tube, 12, 128),
    new THREE.MeshBasicMaterial({
      color,
      transparent: opacity < 1,
      opacity,
      blending: opacity < 1 ? THREE.AdditiveBlending : THREE.NormalBlending,
      depthWrite: opacity >= 1,
    }),
  );
  mesh.rotation.x = -Math.PI / 2;
  mesh.position.y = y;
  return mesh;
}

function easeOut(t: number): number {
  return 1 - (1 - t) ** 3;
}

function easeIn(t: number): number {
  return Math.min(t, 1) ** 2;
}

/**
 * Scales a model to the stage height, centers it and stands it on the platform, whatever size
 * and origin it was authored with.
 */
function fitModel(model: THREE.Object3D): void {
  model.updateMatrixWorld(true);
  const box = new THREE.Box3().setFromObject(model);
  const size = box.getSize(new THREE.Vector3());
  const tallest = Math.max(size.x, size.y, size.z);
  if (tallest === 0) return;
  model.scale.multiplyScalar(MODEL_HEIGHT / tallest);
  box.setFromObject(model);
  const center = box.getCenter(new THREE.Vector3());
  model.position.x -= center.x;
  model.position.z -= center.z;
  model.position.y += PLATFORM_TOP + FLOAT_GAP - box.min.y;
}

/** Frees the geometries, materials and textures of every mesh under `root`. */
function disposeObject(root: THREE.Object3D): void {
  root.traverse(child => {
    if (!(child instanceof THREE.Mesh)) return;
    const mesh = child as THREE.Mesh<THREE.BufferGeometry, THREE.Material | THREE.Material[]>;
    mesh.geometry.dispose();
    const materials = Array.isArray(mesh.material) ? mesh.material : [mesh.material];
    for (const material of materials) {
      for (const value of Object.values(material)) {
        if (value instanceof THREE.Texture) value.dispose();
      }
      material.dispose();
    }
  });
}
