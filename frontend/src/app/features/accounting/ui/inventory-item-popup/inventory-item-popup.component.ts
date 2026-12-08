import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  computed,
  inject,
  input,
  output,
  viewChild,
} from '@angular/core';
import { CdkTrapFocus } from '@angular/cdk/a11y';
import type { HorizontalConnectionPos } from '@angular/cdk/overlay';

import { GenericBadge, GenericButton, GenericIcon } from '@2026-p4-fe/ui';

import { ItemIcon3dComponent } from '../../../marketplace/ui/item-icon-3d/item-icon-3d.component';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { RegionalFormatService } from '../../../../core/format';
import { MascotVisibilityService } from '../../../../core/mascot/mascot-visibility.service';
import { PlatformMascotComponent } from '../../../../core/ui/mascot/platform-mascot.component';
import type { MascotMood } from '../../../../core/mascot/mascot.models';
import { goesIntoExams } from '../../data-access/accounting.models';
import type { AccountingItem, ItemScopeSection } from '../../data-access/accounting.models';
import { formatItemTtl } from '../../data-access/item-ttl';

/** Uses left of a multi-use item, e.g. 3 of 3. */
export interface ItemUses {
  left: number;
  max: number;
}

/**
 * Popup of the item picked in the inventory: what it is and does, and its "Equipar" (for a unit
 * of the list) or "Quitar" (for a unit in a slot). The inventory opens it beside the tile and
 * places it; this one only draws it, with its arrow pointing at the tile, and keeps Tab inside it.
 */
@Component({
  selector: 'app-inventory-item-popup',
  imports: [
    CdkTrapFocus,
    TPipe,
    GenericBadge,
    GenericButton,
    GenericIcon,
    ItemIcon3dComponent,
    PlatformMascotComponent,
  ],
  templateUrl: './inventory-item-popup.component.html',
  styleUrl: './inventory-item-popup.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class InventoryItemPopupComponent {
  readonly item = input.required<AccountingItem>();
  /** Where the unit is: in the list of available items or in a slot of the backpack. */
  readonly from = input.required<'pool' | 'slot'>();
  /** Units of the item in the list. */
  readonly free = input(0);
  /** The item's kind of challenge, shown as its badge. */
  readonly section = input.required<ItemScopeSection>();
  /** Key of the line that says where the scope's items work; none when omitted. */
  readonly scopeDescriptionKey = input<string | null>(null);
  readonly description = input<string | null>(null);
  readonly uses = input<ItemUses | null>(null);
  /** Why a unit of the list has no slot to go to now; `null` when it has one. */
  readonly noSlotReason = input<string | null>(null);
  readonly saving = input(false);
  readonly mood = input<MascotMood>('happy');
  protected readonly mascotKind = inject(MascotVisibilityService).appMascot;
  /** The popup opened above the tile, so its arrow points down. */
  readonly above = input(false);
  /** How the popup lines up with the tile: centred, or with its start or end edge. */
  readonly align = input<HorizontalConnectionPos>('center');

  readonly equip = output<void>();
  readonly remove = output<void>();
  readonly closed = output<void>();

  private readonly i18n = inject(I18nPort);
  private readonly regionalFormat = inject(RegionalFormatService);
  private readonly panel = viewChild.required<ElementRef<HTMLElement>>('panel');

  /** Whether this item also enters exams; a missing field preserves the previous behaviour. */
  protected readonly usableInExams = computed(() => goesIntoExams(this.item()));

  /** TTL status (not activated / activated) for time-based items. */
  readonly ttlText = computed(() => formatItemTtl(this.item(), this.i18n, this.regionalFormat));

  /** Moves the focus into the popup, so its title is read. */
  focus(): void {
    this.panel().nativeElement.focus();
  }
}
