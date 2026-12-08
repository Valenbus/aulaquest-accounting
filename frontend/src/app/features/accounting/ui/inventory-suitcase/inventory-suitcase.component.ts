import {
  ChangeDetectionStrategy,
  Component,
  computed,
  input,
  output,
  viewChildren,
} from '@angular/core';
import { CdkDrag, CdkDropList } from '@angular/cdk/drag-drop';
import type { CdkDragDrop } from '@angular/cdk/drag-drop';

import { GenericBadge, GenericItemSlot } from '@2026-p4-fe/ui';
import type { ItemSlotState } from '@2026-p4-fe/ui';

import type {
  AccountingItem,
  BagRowSection,
  CourseBackpack,
  ItemScope,
} from '../../data-access/accounting.models';
import type { BagRow, BagSlot, ItemFit } from '../../data-access/equip-layout';
import { tileScope } from '../../data-access/item-art';
import { AccountingBackpackComponent } from '../accounting-backpack/accounting-backpack.component';
import { AccountingItemSlotComponent } from '../accounting-item-slot/accounting-item-slot.component';
import { ItemViewer3dComponent } from '../item-viewer-3d/item-viewer-3d.component';
import type { ItemModelBuilder, StashMove } from '../item-viewer-3d/item-viewer-3d.component';
import { TPipe } from '../../../../core/i18n';
import { HelpHintComponent } from '../../../../core/ui/help-hint/help-hint.component';
import { ACCOUNTING_HELP_TOPICS } from '../../help-topics';
import { PickTileDirective } from '../economy-inventory/pick-tile.directive';

/** A slot of the backpack as the suitcase draws it. */
export interface SuitcaseCell {
  /** Instance in the slot; `null` for a free slot. */
  id: string | null;
  item: AccountingItem | null;
  /** What a screen reader says about the slot. */
  label: string;
  /** How a free slot looks: lit when the item being moved fits it, dimmed when it does not. */
  state: ItemSlotState;
  /** The free slot the student chose to receive the next item. */
  chosen: boolean;
  /** The unit in the slot is the picked one. */
  picked: boolean;
  /** The unit is in use in a challenge: it holds the slot and cannot be moved. */
  locked: boolean;
}

/** A row of the backpack: one kind of challenge and its slots. */
export interface SuitcaseRow {
  row: BagRow;
  section: BagRowSection;
  filled: boolean;
  cells: SuitcaseCell[];
}

/**
 * What can be dragged into a slot: a free unit of the list or the unit of another slot, with what
 * decides the rows it fits (its scope and whether it goes into exams).
 */
export type SuitcaseDragData =
  ({ from: 'pool'; itemId: string } & ItemFit) | ({ from: 'slot'; instanceId: string } & ItemFit);

/**
 * The suitcase of the inventory: the backpack in 3D with the slots in use, and a compartment per
 * kind of challenge with its slots. Its slots are drop lists of the inventory's drag group; it
 * reports what the student does with them and the inventory decides.
 */
@Component({
  selector: 'app-inventory-suitcase',
  imports: [
    TPipe,
    CdkDrag,
    CdkDropList,
    GenericBadge,
    GenericItemSlot,
    AccountingBackpackComponent,
    AccountingItemSlotComponent,
    ItemViewer3dComponent,
    HelpHintComponent,
    PickTileDirective,
  ],
  templateUrl: './inventory-suitcase.component.html',
  styleUrl: './inventory-suitcase.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  // The section is named after the backpack, so it needs no visible title.
  host: { role: 'region', '[attr.aria-label]': 'label()' },
})
export class InventorySuitcaseComponent {
  /** Name of the backpack, e.g. "Mochila de Angular Avanzado". */
  readonly label = input.required<string>();
  /** Menu layout: backpack beside its compartments when the container has enough room. */
  readonly horizontal = input(false);
  readonly backpack = input.required<CourseBackpack>();
  readonly model = input<ItemModelBuilder | null>(null);
  readonly stashMove = input<StashMove | null>(null);
  /** Slots in use out of the total, e.g. "3 de 9 espacios usados". */
  readonly usedLabel = input.required<string>();
  readonly used = input(0);
  readonly capacity = input(0);
  readonly rows = input.required<SuitcaseRow[]>();
  readonly saving = input(false);
  /** Nothing to equip: the free slots are drawn as a non-interactive glance, without their "+". */
  readonly idle = input(false);
  /** What the screen says under the slots: why nothing was equipped, or the chosen slot. */
  readonly status = input<string | null>(null);
  /** Which drags a slot takes. */
  readonly canEnter =
    input.required<(drag: CdkDrag<SuitcaseDragData>, drop: CdkDropList<BagSlot>) => boolean>();

  readonly dropped = output<CdkDragDrop<BagSlot, unknown, SuitcaseDragData>>();
  /** A unit of a slot tapped, by its instance id. */
  readonly picked = output<string>();
  /** Double click on an equipped unit. */
  readonly removed = output<string>();
  /** A free slot pressed while an item of the list is picked. */
  readonly placed = output<BagSlot>();
  /** A free slot pressed with nothing of the list picked. */
  readonly chosen = output<BagSlot>();
  readonly dragStarted = output<ItemFit>();
  readonly dragEnded = output<void>();

  /** Tiles of the units in the slots, each marked `slot:<instance id>`, for the popup to hang from. */
  readonly tiles = viewChildren(PickTileDirective);

  protected readonly help = ACCOUNTING_HELP_TOPICS;

  /** One mark per slot of the backpack, lit for the ones in use. */
  protected readonly marks = computed(() => Array.from({ length: this.capacity() }, (_, n) => n));

  /**
   * How many items are equipped, on the pocket of the backpack instead of the course initials:
   * the 3D one, and the picture shown while it loads or where there is no WebGL.
   */
  protected readonly plateText = computed(() => String(this.used()));

  /** Kit scope of an item, which names the colour of its glow and the marker of its row. */
  protected glowScope(scope: ItemScope): string {
    return tileScope(scope);
  }
}
