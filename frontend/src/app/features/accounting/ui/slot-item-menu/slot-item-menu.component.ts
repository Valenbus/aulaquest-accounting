import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  inject,
  input,
  output,
} from '@angular/core';

import { GenericButtonStyle, GenericItemIcon } from '@2026-p4-fe/ui';

import type { AccountingItem } from '../../data-access/accounting.models';
import { formatItemTtl } from '../../data-access/item-ttl';
import { RegionalFormatService } from '../../../../core/format';
import { I18nPort, TPipe } from '../../../../core/i18n';

/** One item the menu offers for the chosen slot, with the units of it that are free. */
export interface SlotChoice {
  item: AccountingItem;
  free: number;
}

/**
 * Menu of the items that fit the slot the student chose ("Elegí un ítem para Teóricos"): each one
 * with its sprite, its name and the uses it has left. The inventory places it under the slot and
 * decides what fits; this one draws the list and reports the item pressed. Arrow keys move
 * between the items, Home and End go to the first and the last, and Escape asks to close it.
 */
@Component({
  selector: 'app-slot-item-menu',
  imports: [GenericButtonStyle, GenericItemIcon, TPipe],
  templateUrl: './slot-item-menu.component.html',
  styleUrl: './slot-item-menu.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '(keydown)': 'onKeydown($event)' },
})
export class SlotItemMenuComponent {
  private readonly i18n = inject(I18nPort);
  private readonly regionalFormat = inject(RegionalFormatService);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** Name of the row of the slot, e.g. "Teóricos". */
  readonly scope = input.required<string>();
  readonly choices = input.required<readonly SlotChoice[]>();
  /** The page is saving the backpack: the items wait, as pressing one would do nothing. */
  readonly saving = input(false);

  /** The item the student pressed. */
  readonly chosen = output<string>();
  /** Escape or Tab was pressed: the inventory lets the slot go and puts the focus back on it. */
  readonly closed = output<void>();

  /** The second line of each item: its uses left, or how many units are free when it has none. */
  protected readonly rows = computed(() => {
    this.i18n.lang();
    return this.choices().map(({ item, free }) => {
      const ttl = formatItemTtl(item, this.i18n, this.regionalFormat);
      return {
        item,
        uses:
          ttl ??
          (item.maxCharges !== undefined && item.remainingUses !== undefined
            ? this.i18n.t('accounting.slot.usesShort', {
                left: item.remainingUses,
                max: item.maxCharges,
              })
            : this.i18n.t('accounting.inventory.freeUnits', { count: free })),
      };
    });
  });

  /** Puts the focus on the first item, which the inventory does when the menu opens. */
  focus(): void {
    this.items()[0]?.focus();
  }

  protected onKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') {
      event.stopPropagation();
      this.closed.emit();
      return;
    }
    // Tab leaves the menu: it closes with the focus on its slot, and the key goes on from there.
    if (event.key === 'Tab') {
      this.closed.emit();
      return;
    }
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(event.key)) return;
    const items = this.items();
    if (items.length === 0) return;
    event.preventDefault();
    if (event.key === 'Home' || event.key === 'End') {
      items[event.key === 'Home' ? 0 : items.length - 1].focus();
      return;
    }
    const at = items.indexOf(document.activeElement as HTMLElement);
    const step = event.key === 'ArrowDown' ? 1 : -1;
    items[(at + step + items.length) % items.length].focus();
  }

  private items(): HTMLElement[] {
    return Array.from(this.host.nativeElement.querySelectorAll<HTMLElement>('[role="menuitem"]'));
  }
}
