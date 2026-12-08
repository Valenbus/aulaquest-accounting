import { Directive, ElementRef, inject, input } from '@angular/core';

/**
 * Marks a tile of the inventory with the item it picks (`pool:<itemId>` or `slot:<instanceId>`),
 * so the screen finds the tile of the picked item from signals and not by reading the DOM: a tile
 * reused for another item updates its key, and whatever hangs from it follows.
 *
 * Use it as `<div [appPickTile]="'pool:' + item.id">`.
 */
@Directive({ selector: '[appPickTile]' })
export class PickTileDirective {
  /** Item the tile picks. */
  readonly key = input.required<string>({ alias: 'appPickTile' });

  readonly element = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;
}
