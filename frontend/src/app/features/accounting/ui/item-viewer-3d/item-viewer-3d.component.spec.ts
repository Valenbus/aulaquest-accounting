import { Component } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';

import { ItemViewer3dComponent } from './item-viewer-3d.component';

@Component({
  imports: [ItemViewer3dComponent],
  template: `
    <app-item-viewer-3d label="Mochila de Angular" [modelUrl]="modelUrl">
      <span class="art">mochila</span>
    </app-item-viewer-3d>
  `,
})
class HostComponent {
  modelUrl: string | null = null;
}

describe('ItemViewer3dComponent', () => {
  let fixture: ComponentFixture<HostComponent>;
  let host: HTMLElement;

  beforeEach(async () => {
    await TestBed.configureTestingModule({ imports: [HostComponent] }).compileComponents();
    fixture = TestBed.createComponent(HostComponent);
    host = fixture.nativeElement as HTMLElement;
    fixture.detectChanges();
    await fixture.whenStable();
  });

  it('names the showcase and keeps its canvas out of the accessibility tree', () => {
    const viewer = host.querySelector('figure.viewer');

    expect(viewer?.getAttribute('role')).toBe('img');
    expect(viewer?.getAttribute('aria-label')).toBe('Mochila de Angular');
    expect(host.querySelector('canvas')?.getAttribute('aria-hidden')).toBe('true');
  });

  it('shows the picture of the item over a CSS platform where WebGL is not available', () => {
    expect(host.querySelector('figure.viewer')?.classList).toContain('flat');
    expect(host.querySelector<HTMLElement>('.picture .art')?.textContent).toBe('mochila');
    expect(host.querySelector<HTMLElement>('.picture')?.hidden).toBe(false);
  });

  it('keeps the picture when a model is set but cannot be drawn', async () => {
    fixture.componentInstance.modelUrl = 'assets/models/backpack.glb';
    fixture.detectChanges();
    await fixture.whenStable();

    expect(host.querySelector<HTMLElement>('.picture')?.hidden).toBe(false);
    expect(host.querySelector('figure.viewer')?.classList).not.toContain('with-model');
  });

  it('frees everything without errors when it is destroyed', () => {
    expect(() => fixture.destroy()).not.toThrow();
  });
});
