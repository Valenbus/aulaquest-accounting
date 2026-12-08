import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';

import {
  GenericButton,
  GenericEmptyState,
  GenericIcon,
  GenericItemIcon,
  GenericSkeleton,
} from '@2026-p4-fe/ui';

import {
  isUnchanged,
  movementParts,
  type MovementResource,
  type WalletMovement,
} from '../../data-access/accounting-movements';
import type { ItemArt } from '../../data-access/item-art';
import { RegionalFormatService } from '../../../../core/format';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { ResourceAmountComponent } from '../resource-amount/resource-amount.component';

/** Movements the panel lists: the latest ones; its footer opens the full list. */
export const ITEM_LEDGER_ROWS = 5;

/**
 * Ledger of item movements, listed in the side panel of the backpack: purchases, charges spent or
 * given back and revocations, newest first. The panel draws its title and footer; this is the body.
 */
@Component({
  selector: 'app-item-ledger',
  imports: [
    GenericButton,
    GenericEmptyState,
    GenericIcon,
    GenericItemIcon,
    GenericSkeleton,
    ResourceAmountComponent,
    TPipe,
  ],
  templateUrl: './item-ledger.component.html',
  styleUrl: './item-ledger.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class ItemLedgerComponent {
  private readonly i18n = inject(I18nPort);
  private readonly regionalFormat = inject(RegionalFormatService);

  readonly entries = input.required<readonly WalletMovement[]>();
  readonly loading = input(false);
  readonly error = input(false);

  /** Asks to read the ledger again after a failure. */
  readonly retry = output<void>();

  /** The latest {@link ITEM_LEDGER_ROWS} movements. */
  protected readonly latest = computed(() => this.entries().slice(0, ITEM_LEDGER_ROWS));

  protected meta(movement: WalletMovement): string {
    return this.regionalFormat.dateTime(movement.occurredAt);
  }

  /** Sprite of a movement: its item, or the one of its resource. */
  protected art(movement: WalletMovement): ItemArt {
    if (movement.item) return movement.item.art;
    const itemLeg = movement.legs?.find(leg => !!leg.item);
    if (itemLeg?.item) return itemLeg.item.art;
    return { kind: movement.resource === 'lives' ? 'heart' : 'coin', tier: 1 };
  }

  /** What a row moved, one entry per resource: the coins of a purchase and the item it gave. */
  protected parts(movement: WalletMovement): readonly WalletMovement[] {
    return movementParts(movement);
  }

  /** A row that moved nothing says so under its 0. */
  protected unchanged(movement: WalletMovement): boolean {
    return isUnchanged(movement);
  }

  protected unit(part: WalletMovement): string {
    if (part.item) {
      const count = Math.abs(part.amount) === 1 ? 'One' : 'Other';
      return this.text(`accounting.itemLedger.units.${part.item.unit}${count}`);
    }
    return this.unitOf(part.resource, part.amount);
  }

  private unitOf(resource: MovementResource, amount: number): string {
    const one = Math.abs(amount) === 1;
    if (resource === 'lives') {
      return this.text(`accounting.movements.units.${one ? 'lifeOne' : 'lifeOther'}`);
    }
    if (resource === 'xp') {
      return this.text('accounting.movements.units.xp');
    }
    return this.text(`accounting.movements.units.${one ? 'coinOne' : 'coinOther'}`);
  }

  private text(key: string): string {
    this.i18n.lang();
    return this.i18n.t(key);
  }
}
