import { DOCUMENT } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  afterRenderEffect,
  inject,
  input,
} from '@angular/core';

import * as THREE from 'three';

/** One observed change of the available balance, never the first account read. */
export interface CoinBalanceChange {
  readonly id: number;
  readonly direction: 'in' | 'out';
  readonly amount: number;
}

/** Decorative coins flying into or out of the available balance icon. */
@Component({
  selector: 'app-coin-balance-fx',
  template: '<canvas aria-hidden="true"></canvas>',
  styleUrl: './coin-balance-fx.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CoinBalanceFxComponent {
  readonly change = input<CoinBalanceChange | null>(null);

  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly document = inject(DOCUMENT);
  private readonly destroyRef = inject(DestroyRef);
  private readonly view = this.document.defaultView;
  private readonly scene = new THREE.Scene();
  private readonly camera = new THREE.OrthographicCamera();
  private readonly coinGeometry = new THREE.CylinderGeometry(8, 8, 2, 24);
  private readonly rimGeometry = new THREE.TorusGeometry(5.8, 0.7, 4, 24);
  private renderer: THREE.WebGLRenderer | null = null;
  private faceMaterial: THREE.MeshBasicMaterial | null = null;
  private edgeMaterial: THREE.MeshBasicMaterial | null = null;
  private coins: THREE.Group[] = [];
  private frame = 0;
  private lastChangeId = 0;

  constructor() {
    afterRenderEffect(() => {
      const change = this.change();
      if (!change || change.id === this.lastChangeId) return;
      this.lastChangeId = change.id;
      this.play(change);
    });
    this.destroyRef.onDestroy(() => this.dispose());
  }

  private play(change: CoinBalanceChange): void {
    if (!this.view || typeof WebGLRenderingContext === 'undefined') return;
    if (this.view.matchMedia?.('(prefers-reduced-motion: reduce)').matches) return;

    const width = this.host.nativeElement.clientWidth;
    const height = this.host.nativeElement.clientHeight;
    if (width === 0 || height === 0) return;
    if (!this.ensureRenderer(width, height)) return;

    const hostBounds = this.host.nativeElement.getBoundingClientRect();
    const iconBounds = this.host.nativeElement.parentElement
      ?.querySelector('.res-ico')
      ?.getBoundingClientRect();
    const walletX = iconBounds ? iconBounds.left + iconBounds.width / 2 - hostBounds.left : 38;
    const walletY = iconBounds
      ? iconBounds.top + iconBounds.height / 2 - hostBounds.top
      : height / 2;

    this.view.cancelAnimationFrame(this.frame);
    this.scene.clear();
    const count = Math.min(12, Math.max(5, Math.ceil(Math.log10(change.amount + 1) * 4)));
    this.coins = Array.from({ length: count }, () => {
      const coin = new THREE.Group();
      const body = new THREE.Mesh(this.coinGeometry, [
        this.edgeMaterial!,
        this.faceMaterial!,
        this.faceMaterial!,
      ]);
      body.rotation.x = Math.PI / 2;
      coin.add(body);
      const rim = new THREE.Mesh(this.rimGeometry, this.edgeMaterial!);
      rim.position.z = 1.1;
      coin.add(rim);
      this.scene.add(coin);
      return coin;
    });

    const started = this.view.performance.now();
    const duration = 1150;
    const draw = (now: number): void => {
      const elapsed = now - started;
      this.coins.forEach((coin, index) => {
        const progress = Math.min(1, Math.max(0, (elapsed - index * 58) / (duration - 300)));
        const spread = ((index * 67) % 100) / 100;
        const originX = change.direction === 'in' ? width * (0.25 + spread * 0.7) : walletX;
        const destinationX = change.direction === 'in' ? walletX : width * (0.3 + spread * 0.7);
        const originY = change.direction === 'in' ? -12 : walletY;
        const destinationY = change.direction === 'in' ? walletY : -18;
        const travel = change.direction === 'in' ? progress * progress : 1 - (1 - progress) ** 2;
        coin.position.set(
          originX + (destinationX - originX) * travel,
          originY + (destinationY - originY) * travel,
          0,
        );
        coin.rotation.y = progress * Math.PI * 3;
        coin.visible = progress > 0 && progress < 1;
      });
      this.renderer?.render(this.scene, this.camera);
      if (elapsed < duration) {
        this.frame = this.view!.requestAnimationFrame(draw);
      } else {
        this.scene.clear();
        this.renderer?.clear();
        this.frame = 0;
      }
    };
    this.frame = this.view.requestAnimationFrame(draw);
  }

  private ensureRenderer(width: number, height: number): boolean {
    if (!this.renderer) {
      try {
        const canvas = this.host.nativeElement.querySelector('canvas');
        if (!canvas) return false;
        this.renderer = new THREE.WebGLRenderer({ canvas, alpha: true, antialias: true });
        const color = new THREE.Color(this.view!.getComputedStyle(this.host.nativeElement).color);
        this.faceMaterial = new THREE.MeshBasicMaterial({ color });
        this.edgeMaterial = new THREE.MeshBasicMaterial({
          color: color.clone().multiplyScalar(0.62),
        });
      } catch {
        // The balance itself remains visible when WebGL is unavailable.
        return false;
      }
    }
    this.renderer.setPixelRatio(Math.min(this.view!.devicePixelRatio || 1, 2));
    this.renderer.setSize(width, height, false);
    this.camera.left = 0;
    this.camera.right = width;
    this.camera.top = 0;
    this.camera.bottom = height;
    this.camera.position.z = 100;
    this.camera.updateProjectionMatrix();
    return true;
  }

  private dispose(): void {
    if (this.frame) this.view?.cancelAnimationFrame(this.frame);
    this.scene.clear();
    this.coinGeometry.dispose();
    this.rimGeometry.dispose();
    this.faceMaterial?.dispose();
    this.edgeMaterial?.dispose();
    this.renderer?.dispose();
  }
}
