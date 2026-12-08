import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';

import { GenericIcon, GenericItemIcon } from '@2026-p4-fe/ui';

import { RegionalFormatService } from '../../../../core/format';
import type { MovementResource } from '../../data-access/accounting-movements';
import type { ItemArt } from '../../data-access/item-art';

/**
 * A signed amount followed by the symbol of what moved: the coin, the heart, the star of the XP or
 * the sprite of the item. The unit is not written on screen, the symbol says it; it stays for
 * screen readers. Every debit is red and every credit green, whatever moved.
 */
@Component({
  selector: 'app-resource-amount',
  imports: [GenericIcon, GenericItemIcon],
  template: `
    <span class="amount" [class.up]="amount() > 0" [class.down]="amount() < 0">
      {{ text() }}
      <span class="symbol" aria-hidden="true">
        @if (resource() === 'xp') {
          <generic-icon name="star" [size]="size()" />
        } @else {
          <generic-item-icon [kind]="sprite().kind" [tier]="sprite().tier" [size]="size()" />
        }
      </span>
      <span class="tpi-sr-only">{{ unit() }}</span>
    </span>
  `,
  styleUrl: './resource-amount.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ResourceAmountComponent {
  private readonly format = inject(RegionalFormatService);

  /** Signed change: positive credits, negative debits. */
  readonly amount = input.required<number>();
  readonly resource = input.required<MovementResource>();
  /** Sprite of the item, in an item movement; the other resources have their own. */
  readonly art = input<ItemArt | null | undefined>(null);
  /** What the amount counts, read by screen readers only: "monedas", "unidad". */
  readonly unit = input.required<string>();
  /** Side of the symbol, in pixels. */
  readonly size = input(16);

  protected readonly text = computed(() => {
    const value = this.amount();
    if (value === 0) return '0';
    return `${value > 0 ? '+' : '−'}${this.format.number(Math.abs(value))}`;
  });

  protected readonly sprite = computed<ItemArt>(() => {
    const art = this.art();
    if (art) return art;
    return { kind: this.resource() === 'lives' ? 'heart' : 'coin', tier: 1 };
  });
}
