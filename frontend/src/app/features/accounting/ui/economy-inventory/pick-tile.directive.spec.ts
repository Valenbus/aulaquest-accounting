import { ChangeDetectionStrategy, Component, signal } from '@angular/core';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { By } from '@angular/platform-browser';
import { beforeEach, describe, expect, it } from 'vitest';

import { PickTileDirective } from './pick-tile.directive';

@Component({
  selector: 'app-pick-tile-host',
  imports: [PickTileDirective],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div [appPickTile]="key()"></div>
  `,
})
class HostComponent {
  readonly key = signal('pool:1');
}

describe('PickTileDirective', () => {
  let fixture: ComponentFixture<HostComponent>;

  const directive = (): PickTileDirective =>
    fixture.debugElement.query(By.directive(PickTileDirective)).injector.get(PickTileDirective);

  beforeEach(() => {
    fixture = TestBed.createComponent(HostComponent);
    fixture.detectChanges();
  });

  it('exposes its host element and the key of the item it picks', () => {
    expect(directive().key()).toBe('pool:1');
    const host = fixture.nativeElement as HTMLElement;
    expect(directive().element).toBe(host.firstElementChild);
  });

  it('follows the key when the tile is reused for another item', () => {
    fixture.componentInstance.key.set('slot:7');
    fixture.detectChanges();

    expect(directive().key()).toBe('slot:7');
  });
});
