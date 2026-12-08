import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterNextRender,
  effect,
  inject,
  input,
  output,
  signal,
  untracked,
  viewChild,
} from '@angular/core';
import * as THREE from 'three';

import type { ItemArt } from '../../data-access/item-art';
import { ItemStage } from './item-stage';
import type { StageColors, StageTheme, StashDirection } from './item-stage';

/** Builds the model of an item in code, with the theme colors and fonts. */
export type ItemModelBuilder = (theme: StageTheme) => THREE.Object3D;

/** One item going into the model or out of it; a new object each time, so each one plays. */
export interface StashMove {
  readonly direction: StashDirection;
  readonly art?: ItemArt | null;
}

/** Theme tokens the platform rings take their colors from, from the outer ring in. */
const RING_TOKENS = [
  '--accent-primary',
  '--accent-primary-fill',
  '--accent-secondary-fill',
  '--accent-danger-fill',
];

/**
 * Item showcase in the style of a game: the item floats over a platform with glowing rings,
 * drawn with Three.js. With a `modelUrl` it shows that glTF model and with a `model` builder
 * the object it builds, turned with the mouse within limits; without either, or while a model
 * loads or when it fails, it shows the projected picture of the item over the same platform. Where WebGL is not available (old browsers, tests) the
 * platform is drawn with CSS instead. Every Three.js object is freed when the viewer is destroyed.
 *
 * @example
 * ```html
 * <app-item-viewer-3d [label]="name" [modelUrl]="item.modelUrl ?? null">
 *   <app-accounting-backpack [backpack]="backpack" />
 * </app-item-viewer-3d>
 * ```
 */
@Component({
  selector: 'app-item-viewer-3d',
  templateUrl: './item-viewer-3d.component.html',
  styleUrl: './item-viewer-3d.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ItemViewer3dComponent {
  /** Accessible name of the showcase, e.g. the name of the item. */
  readonly label = input.required<string>();
  /** glTF or GLB model of the item; it wins over `model`. */
  readonly modelUrl = input<string | null>(null);
  /** Builds the item in code when it has no model file. */
  readonly model = input<ItemModelBuilder | null>(null);
  /**
   * Last item that went into the model or came out of it; each new one plays the model taking
   * it in or giving it back (a backpack opens its flap). Only motion: what moved is announced
   * by the page.
   */
  readonly stashMove = input<StashMove | null>(null);
  /** Opens the model's flap once and keeps it open. */
  readonly open = input(false);
  /** Turns the model into view as it opens. */
  readonly intro = input(false);
  /** Fires when the flap has reached its open pose. */
  readonly opened = output<void>();
  /** Fires when the Three.js stage cannot start. */
  readonly failed = output<void>();
  /**
   * Text for the plate of the model, e.g. how many items a backpack holds. It is drawn on the
   * model shown, in place, so an animation running goes on; `null` keeps the model's own text.
   */
  readonly plateText = input<string | null>(null);
  /** Turns the model around while true (e.g. while the pointer is over it); off with reduced motion. */
  readonly spin = input(false);

  /** Whether the model is on the platform; the picture hides then. */
  protected readonly modelShown = signal(false);
  /** No WebGL: the platform is drawn with CSS. */
  protected readonly flat = signal(false);

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly destroyRef = inject(DestroyRef);
  private readonly canvas = viewChild.required<ElementRef<HTMLCanvasElement>>('canvas');

  /** Created once, after the first render, so there is a single scene per viewer. */
  private stage: ItemStage | null = null;
  private modelRevision = 0;
  private openingRevision: number | null = null;
  private openedOnce = false;

  constructor() {
    afterNextRender(() => this.start());

    effect(() => {
      const url = this.modelUrl();
      const model = this.model();
      untracked(() => this.show(url, model));
    });

    // One effect for both, in this order: an item stored and the count it changes come in the
    // same change, and the stage holds the new count until the item is in.
    let lastMove: StashMove | null = null;
    effect(() => {
      const move = this.stashMove();
      const text = this.plateText();
      untracked(() => {
        if (move && move !== lastMove) this.stage?.stash(move.direction, move.art);
        lastMove = move;
        this.stage?.setPlateText(text);
      });
    });

    effect(() => {
      if (this.open() && this.modelShown()) untracked(() => this.applyOpen());
    });

    effect(() => {
      const spin = this.spin();
      untracked(() => this.stage?.setSpin(spin));
    });
  }

  private start(): void {
    if (this.stage) return;
    const host = this.host.nativeElement;
    const canvas = this.canvas().nativeElement;
    const motion = !window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    try {
      this.stage = new ItemStage(canvas, this.readColors(host), motion);
    } catch {
      // No WebGL here (an old browser, a test): the picture stays on a CSS platform.
      this.flat.set(true);
      this.failed.emit();
      return;
    }
    const stage = this.stage;
    this.destroyRef.onDestroy(() => {
      stage.dispose();
      this.stage = null;
    });

    // The canvas, not the host, sets the size: a parent may stretch the host past the square.
    if (typeof ResizeObserver !== 'undefined') {
      const resize = new ResizeObserver(([entry]) =>
        stage.resize(entry.contentRect.width, entry.contentRect.height),
      );
      resize.observe(canvas);
      this.destroyRef.onDestroy(() => resize.disconnect());
    }
    stage.resize(canvas.clientWidth, canvas.clientHeight);

    if (typeof IntersectionObserver !== 'undefined') {
      const visibility = new IntersectionObserver(([entry]) =>
        stage.setOnScreen(entry.isIntersecting),
      );
      visibility.observe(host);
      this.destroyRef.onDestroy(() => visibility.disconnect());
    }

    stage.setPlateText(this.plateText());
    stage.setSpin(this.spin());
    this.show(this.modelUrl(), this.model());
  }

  /**
   * Puts the item on the platform: its model file, else the object its builder makes. The
   * picture stays until one of them is there.
   */
  private show(url: string | null, model: ItemModelBuilder | null): void {
    const stage = this.stage;
    if (!stage) return;
    const revision = ++this.modelRevision;
    this.modelShown.set(false);
    if (!url) {
      if (model) stage.setObject(model(this.theme()));
      else stage.setObject(null);
      this.modelShown.set(model !== null);
      if (model) this.applyOpen();
      return;
    }
    void stage.setModel(url).then(shown => {
      if (this.stage !== stage || revision !== this.modelRevision) return;
      if (!shown && model) stage.setObject(model(this.theme()));
      this.modelShown.set(shown || model !== null);
      if (shown || model) this.applyOpen();
    });
  }

  private applyOpen(): void {
    const stage = this.stage;
    if (!stage || !this.open() || !this.modelShown()) return;
    if (this.openedOnce) {
      stage.setFlapOpen();
      return;
    }
    const revision = this.modelRevision;
    if (this.openingRevision === revision) return;
    this.openingRevision = revision;
    void stage.openFlap(this.intro()).then(() => {
      if (this.openingRevision === revision) this.openingRevision = null;
      if (this.stage !== stage || !this.open()) return;
      if (revision !== this.modelRevision) {
        this.applyOpen();
        return;
      }
      this.openedOnce = true;
      this.opened.emit();
    });
  }

  /**
   * Theme colors for the stage. A token can hold any CSS color, so each one is resolved by the
   * browser on a probe element and read back as `rgb()`, which Three.js understands.
   */
  private readColors(host: HTMLElement): StageColors {
    const theme = this.theme(host);
    return {
      rings: RING_TOKENS.map(token => theme.color(token)),
      base: theme.color('--bg-surface-alt'),
      glow: theme.color('--accent-secondary-fill'),
    };
  }

  /** Resolves tokens on a probe element inside the viewer, so they follow the active theme. */
  private theme(host = this.host.nativeElement): StageTheme {
    const read = (property: 'color' | 'fontFamily', value: string): string => {
      const probe = document.createElement('span');
      probe.hidden = true;
      probe.style[property] = value;
      host.appendChild(probe);
      const resolved = getComputedStyle(probe)[property];
      probe.remove();
      return resolved;
    };
    return {
      color: token => new THREE.Color(read('color', `var(${token})`)),
      font: token => read('fontFamily', `var(${token})`) || 'sans-serif',
    };
  }
}
