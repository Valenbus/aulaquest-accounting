import { NgTemplateOutlet } from '@angular/common';
import { RouterLink } from '@angular/router';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  Injector,
  afterNextRender,
  afterRenderEffect,
  computed,
  effect,
  inject,
  input,
  linkedSignal,
  model,
  output,
  signal,
  untracked,
  viewChild,
  viewChildren,
} from '@angular/core';
import { CdkDrag, CdkDragDrop, CdkDropList, CdkDropListGroup } from '@angular/cdk/drag-drop';
import { CdkConnectedOverlay } from '@angular/cdk/overlay';
import type {
  ConnectedOverlayPositionChange,
  ConnectedPosition,
  HorizontalConnectionPos,
} from '@angular/cdk/overlay';

import {
  GenericButton,
  GenericButtonStyle,
  GenericConfirmModal,
  GenericDrawer,
  GenericEmptyState,
  GenericIcon,
  GenericPagination,
  GenericText,
} from '@2026-p4-fe/ui';
import type { GenericSelectOption, ItemSlotState } from '@2026-p4-fe/ui';

import { isNotActivatedTtl } from '../../data-access/item-ttl';
import { sectionOfRow, sectionOfScope } from '../../data-access/accounting.models';
import type {
  AccountingItem,
  CourseAccounting,
  ItemScope,
  ItemScopeSection,
} from '../../data-access/accounting.models';
import type { BackendEquipSelectionItem } from '../../data-access/accounting-http/backend-accounting.dto';
import {
  BAG_ROWS,
  SLOTS_PER_ROW,
  backpackItems,
  buildLayout,
  canEquipIn,
  freeSlotFrom,
  layoutIds,
  isOverflowing,
  layoutSelection,
  placeUnit,
  removeUnit,
  rowsOf,
  slotOf,
  unitIds,
} from '../../data-access/equip-layout';
import type { BagLayout, BagRow, BagSlot, ItemFit } from '../../data-access/equip-layout';
import {
  ALWAYS_LISTED_KINDS,
  FILTER_KINDS,
  FILTER_SCOPES,
  INVENTORY_SORTS,
  NO_INVENTORY_FILTERS,
  facetCounts,
  filterInventory,
  hasInventoryFilters,
  kindOf,
  sortInventory,
} from '../../data-access/inventory-filters';
import type { InventoryFilters, InventorySort } from '../../data-access/inventory-filters';
import { tileScope } from '../../data-access/item-art';
import type { WalletMovement } from '../../data-access/accounting-movements';
import { AccountingItemSlotComponent } from '../accounting-item-slot/accounting-item-slot.component';
import { InventoryFiltersComponent } from '../inventory-filters/inventory-filters.component';
import type { FilterMenu } from '../inventory-filters/inventory-filters.component';
import { InventoryItemPopupComponent } from '../inventory-item-popup/inventory-item-popup.component';
import { InventorySuitcaseComponent } from '../inventory-suitcase/inventory-suitcase.component';
import type {
  SuitcaseDragData,
  SuitcaseRow,
} from '../inventory-suitcase/inventory-suitcase.component';
import { ItemLedgerComponent } from '../item-ledger/item-ledger.component';
import type { StashMove } from '../item-viewer-3d/item-viewer-3d.component';
import type { ItemModelBuilder } from '../item-viewer-3d/item-viewer-3d.component';
import { buildBackpackModel } from '../accounting-backpack/backpack-model';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { OverlayFocusDirective } from '../../../../core/a11y/overlay-focus.directive';
import { PAGE_SIZE_OPTIONS } from '../../../../core/pagination';
import { HelpHintComponent } from '../../../../core/ui/help-hint/help-hint.component';
import type { MascotMood } from '../../../../core/mascot/mascot.models';
import { ACCOUNTING_HELP_TOPICS } from '../../help-topics';
import { AnnouncePaginationDirective } from '../../../../core/a11y/pagination-announcer.directive';
import { PickTileDirective } from './pick-tile.directive';
import { SlotItemMenuComponent } from '../slot-item-menu/slot-item-menu.component';
import type { SlotChoice } from '../slot-item-menu/slot-item-menu.component';

/**
 * Available items shown at once when the list cannot measure the room it has (a test, a phone with
 * the panels stacked); otherwise a page is as many tiles as fit the card. The pager shows the rest.
 */
export const POOL_PAGE_SIZE = 20;

/** Panels stacked one under the other: the list has no height of its own to fill. */
const STACKED_LAYOUT = '(width < 900px)';

/** Rows of tiles a page keeps at least, however short the card is. */
const MIN_POOL_ROWS = 2;

/** The kit tile is a 52px square; the list draws it `--tile-zoom` times larger (styles.css). */
const KIT_TILE_SIZE = 52;

/** Height of a tile of the list when none is drawn to measure and the zoom is not known. */
const TILE_HEIGHT = 65;

/** Types with a text of what they do, for items Accounting sends without a description. */
const DESCRIBED_KINDS: readonly string[] = ['SHIELD', 'BOOST_XP', 'BOOST_COINS'];

/** One item of the stock: its units and how many of them are not in the backpack. */
interface StockEntry {
  item: AccountingItem;
  units: string[];
  free: string[];
}

/** What the student picked to read about it and equip or remove it. */
type Picked = { from: 'pool'; itemId: string } | { from: 'slot'; instanceId: string };

/**
 * Inventory screen of one course. On the left, the backpack: a row per kind of challenge with
 * three slots each, one unit of an item per slot; general items fit in any row. In the middle,
 * every available item in one list, narrowed by name, scope, type and room in the backpack, in
 * the order the student picks and paged below. Tapping an item opens a popup under its tile with
 * its "Equipar" or "Quitar" action; a free slot pressed while an item is picked also receives it.
 * A free slot pressed with nothing picked becomes the chosen slot: a double click on an available
 * item (or "Equipar") puts it there, and the next free slot of the row stays chosen for the next
 * one. Items also move by dragging them between the list and the slots. Every change is the whole
 * selection the page sends to Accounting.
 */
@Component({
  selector: 'app-economy-inventory',
  imports: [
    NgTemplateOutlet,
    GenericText,
    AnnouncePaginationDirective,
    TPipe,
    CdkConnectedOverlay,
    PickTileDirective,
    CdkDrag,
    CdkDropList,
    CdkDropListGroup,
    GenericButton,
    GenericButtonStyle,
    GenericConfirmModal,
    GenericEmptyState,
    GenericIcon,
    GenericDrawer,
    GenericPagination,
    RouterLink,
    AccountingItemSlotComponent,
    InventoryFiltersComponent,
    InventoryItemPopupComponent,
    InventorySuitcaseComponent,
    ItemLedgerComponent,
    OverlayFocusDirective,
    SlotItemMenuComponent,
    HelpHintComponent,
  ],
  templateUrl: './economy-inventory.component.html',
  styleUrl: './economy-inventory.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class EconomyInventoryComponent {
  readonly course = input.required<CourseAccounting>();
  /** Menu projection: suitcase above a compact catalog of the available units. */
  readonly menuLayout = input(false);
  /** True while the page is saving the last selection. */
  readonly saving = input(false);
  /** Key of the message about the last save, when it did not go through. */
  readonly saveError = input<string | null>(null);
  /**
   * Row of the challenge the student came from to equip items (`?row=`): with no slot chosen, an
   * item goes first to a row that serves that challenge (Todos los desafíos, then that row), so a
   * general item equipped before a theoretical challenge does not land in Prácticos, where that
   * challenge does not take it (issue #2436).
   */
  readonly preferredRow = input<BagRow | null>(null);

  /** Item movements of the ledger beside the list; the map menu does not show it. */
  readonly ledgerEntries = input<readonly WalletMovement[]>([]);
  readonly ledgerLoading = input(false);
  readonly ledgerError = input(false);
  /** The drawer with the item movements is open; the page header opens it. */
  readonly ledgerOpen = model(false);
  /** Internal path of the challenge the student came from, kept by "Ver más" of the ledger. */
  readonly returnTo = input<string | null>(null);

  /** Emitted with every instance that must stay EQUIPPED, and its row, after a change of the backpack. */
  readonly selectionChange = output<BackendEquipSelectionItem[]>();
  /** Asks to read the item ledger again after a failure. */
  readonly ledgerRetry = output<void>();

  /** Definition of the item statuses, in the help button beside the title. */
  protected readonly help = ACCOUNTING_HELP_TOPICS;

  private readonly i18n = inject(I18nPort);
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);

  constructor() {
    afterNextRender(() => this.fitPageToList());
    // A picked item whose tile is not drawn (another page, also when a resized window changes the
    // page size) is let go: it would hide its popup and still go to the next free slot pressed.
    // Checked after rendering, once the tiles of the new page are there.
    afterRenderEffect(() => {
      if (this.picked() && !this.popupAnchor()) untracked(() => this.picked.set(null));
    });
    effect(() => {
      if (this.saveError()) untracked(() => this.stashMove.set(null));
    });
    // The menu of items hangs from the chosen slot, which the suitcase draws: found after rendering.
    afterRenderEffect(() => {
      const chosen = this.targetInfo();
      this.layout();
      const element = chosen
        ? this.host.nativeElement.querySelector<HTMLElement>('.suitcase .drop.chosen')
        : null;
      untracked(() => this.slotAnchor.set(element));
    });
  }

  /** A computed so the resets below only follow the id, not every refresh of the course. */
  private readonly courseId = computed(() => this.course().courseId);

  /** What takes a slot; it stays the same while no group of items changes. */
  private readonly placedItems = computed(() => backpackItems(this.course()), {
    equal: (a, b) => a.length === b.length && a.every((item, index) => item === b[index]),
  });

  /**
   * The backpack: what Accounting reports as EQUIPPED or in use, each unit in the row Accounting
   * keeps for it, changed by the student until it saves.
   */
  protected readonly layout = linkedSignal<readonly AccountingItem[], BagLayout>({
    source: this.placedItems,
    // Each unit keeps the slot it had; instance ids of another course never match, so it starts clean.
    computation: (placed, previous) => buildLayout(placed, previous?.value),
  });

  /** Units in use in a challenge: they hold their slot and the student cannot move them. */
  private readonly reservedUnits = computed(
    () => new Set(this.course().reservedItems.flatMap(unitIds)),
  );

  /** What the student picked; it resets when the student moves to another course. */
  protected readonly picked = linkedSignal<string, Picked | null>({
    source: this.courseId,
    computation: () => null,
  });

  /** Free slot the student chose to receive the next item; it resets on another course. */
  protected readonly target = linkedSignal<string, BagSlot | null>({
    source: this.courseId,
    computation: () => null,
  });

  /** Every tile drawn in the list, each marked with the item it picks. */
  private readonly poolTiles = viewChildren(PickTileDirective);

  /** The backpack, which draws the tiles of the slots. */
  private readonly suitcase = viewChild(InventorySuitcaseComponent);

  /** Each drawn tile by the item it picks; it follows the keys, so a reused tile is found again. */
  private readonly tileByKey = computed(() => {
    const tiles = [...this.poolTiles(), ...(this.suitcase()?.tiles() ?? [])];
    return new Map(tiles.map(tile => [tile.key(), tile.element] as const));
  });

  /**
   * Tile of the picked item drawn now; the popup hangs from it and focus returns to it. It follows
   * the unit into its slot when equipped, and it is gone when the tile leaves the page.
   */
  protected readonly popupAnchor = computed(() => {
    const picked = this.picked();
    if (!picked) return null;
    const key = picked.from === 'pool' ? `pool:${picked.itemId}` : `slot:${picked.instanceId}`;
    return this.tileByKey().get(key) ?? null;
  });

  /** Popup of the picked item, to move the focus into it. */
  private readonly popupPanel = viewChild(InventoryItemPopupComponent);

  /** Origin the closed popup keeps, since the overlay always needs one. */
  protected readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** Under the tile, centred (a tile of the list: lined up with its start edge); near an edge it
   * lines up with the tile instead, and with no room below it opens above. The first one that fits
   * wins. */
  protected readonly popupPositions = computed((): ConnectedPosition[] =>
    (['bottom', 'top'] as const).flatMap(side =>
      // A tile of the list opens it to its right first, so it does not cover the backpack beside.
      (this.picked()?.from === 'pool'
        ? (['start', 'center', 'end'] as const)
        : (['center', 'start', 'end'] as const)
      ).map((x): ConnectedPosition => ({
        originX: x,
        originY: side,
        overlayX: x,
        overlayY: side === 'bottom' ? 'top' : 'bottom',
        offsetY: side === 'bottom' ? 12 : -12,
      })),
    ),
  );

  /** Where the popup opened, so its arrow points at the tile. */
  protected readonly popupPlacement = signal<{ above: boolean; align: HorizontalConnectionPos }>({
    above: false,
    align: 'center',
  });

  /** Pending TTL item to equip after the student confirms the start of its countdown. */
  protected readonly pendingTtlEquip = signal<{
    itemId: string;
    slot: BagSlot;
    item: AccountingItem;
  } | null>(null);
  protected readonly confirmTtlOpen = signal(false);
  protected readonly confirmTtlTitle = computed(() => {
    const pending = this.pendingTtlEquip();
    return pending
      ? this.i18n.t('accounting.inventory.ttlConfirm.title', { name: pending.item.name })
      : '';
  });
  protected readonly confirmTtlMessage = computed(() => {
    const pending = this.pendingTtlEquip();
    return pending
      ? this.i18n.t('accounting.inventory.ttlConfirm.message', {
          n: pending.item.durationMinutes ?? 0,
        })
      : '';
  });

  protected confirmTtlEquip(): void {
    const pending = this.pendingTtlEquip();
    this.confirmTtlOpen.set(false);
    this.pendingTtlEquip.set(null);
    if (pending) {
      this.equipInto(pending.itemId, pending.slot, true);
    }
  }

  protected cancelTtlEquip(): void {
    this.confirmTtlOpen.set(false);
    this.pendingTtlEquip.set(null);
  }

  /** Last unit equipped or removed, by any means; the 3D backpack takes it in or gives it back. */
  protected readonly stashMove = signal<StashMove | null>(null);

  /** Why the last double click equipped nothing, read out until the next change. */
  protected readonly notice = signal<string | null>(null);

  /** Scope of the item being dragged, so the slots can say whether it fits. */
  protected readonly dragging = signal<ItemFit | null>(null);

  /** What the student narrowed the available items to; cleared on another course. */
  protected readonly filters = linkedSignal<string, InventoryFilters>({
    source: this.courseId,
    computation: () => NO_INVENTORY_FILTERS,
  });
  protected readonly sort = signal<InventorySort>('name');

  /** Page asked for; the first one again whenever the course, the filters or the order change. */
  private readonly requestedPage = linkedSignal({
    source: () => [this.courseId(), this.filters(), this.sort()] as const,
    computation: () => 0,
  });

  /** List of available items, focused after a page change so the reader starts on it. */
  private readonly results = viewChild<ElementRef<HTMLElement>>('results');

  /** Tiles per page: as many as fit the list, measured as it resizes. */
  protected readonly pageSize = signal(POOL_PAGE_SIZE);
  protected readonly pageSizeOptions = PAGE_SIZE_OPTIONS.list;

  /** Size the reader picked in the pager; it replaces the measured one until the list is left. */
  private readonly pickedPageSize = signal<number | null>(null);

  /** Tiles shown per page: the picked size, or the measured one. */
  protected readonly activePageSize = computed(() => this.pickedPageSize() ?? this.pageSize());

  /** The pager stays while there are more tiles than the smallest page it can offer. */
  protected readonly showPager = computed(
    () => this.shown().length > Math.min(this.activePageSize(), this.pageSizeOptions[0]),
  );

  /**
   * The backpack of the course, kept while its look stays the same: every save refreshes the
   * course, and a new backpack would rebuild the 3D model and cut its animation short.
   */
  private readonly backpack = computed(() => this.course().backpack, {
    equal: (a, b) =>
      a.tone === b.tone &&
      a.emblemIcon === b.emblemIcon &&
      a.emblemText === b.emblemText &&
      a.modelUrl === b.modelUrl,
  });

  /** The backpack of the course in 3D, built in code: no backpack model file exists yet. */
  protected readonly backpackModel = computed((): ItemModelBuilder => {
    const backpack = this.backpack();
    return theme => buildBackpackModel(backpack, theme);
  });

  /** The full list of item movements of this course, which the footer of the panel opens. */
  protected readonly ledgerParams = computed(() => {
    const returnTo = this.returnTo();
    return {
      course: this.course().courseId,
      resource: 'items',
      ...(returnTo ? { returnTo } : {}),
    };
  });

  protected readonly backpackLabel = computed(() => {
    this.i18n.lang();
    return this.i18n.t('accounting.inventory.backpackOf', { course: this.course().courseName });
  });

  /** Every item the student can move, by id: the available and the equipped units together. */
  private readonly stock = computed(() => {
    const placed = new Set(layoutIds(this.layout()));
    const { unlockedItems, equippedItems } = this.course();
    const entries = new Map<string, StockEntry>();
    for (const item of [...unlockedItems, ...equippedItems]) {
      const entry = entries.get(item.id);
      const units = unitIds(item);
      if (entry) {
        entry.units.push(...units);
        // Each group knows only the purchase dates of its own units: keep them all, so every unit
        // of an item with free and equipped ones keeps its own.
        if (item.instanceCreated) {
          entry.item = {
            ...entry.item,
            instanceCreated: { ...entry.item.instanceCreated, ...item.instanceCreated },
          };
        }
      } else {
        entries.set(item.id, { item, units: [...units], free: [] });
      }
    }
    for (const entry of entries.values()) {
      entry.free = entry.units.filter(id => !placed.has(id));
    }
    return entries;
  });

  /** Item of each unit, to draw the slots. */
  private readonly unitItems = computed(() => {
    const byUnit = new Map<string, AccountingItem>();
    for (const entry of this.stock().values()) {
      for (const id of entry.units) byUnit.set(id, entry.item);
    }
    for (const item of this.course().reservedItems) {
      for (const id of unitIds(item)) byUnit.set(id, item);
    }
    return byUnit;
  });

  protected readonly placedCount = computed(() => layoutIds(this.layout()).length);
  protected readonly capacity = BAG_ROWS.length * SLOTS_PER_ROW;

  protected readonly equippedLabel = computed(() => {
    this.i18n.lang();
    const count = this.placedCount();
    return count === 1
      ? this.i18n.t('accounting.inventory.slotsUsedOne')
      : this.i18n.t('accounting.inventory.slotsUsed', { count });
  });

  /** Rows of the backpack with what each slot holds and how it looks. */
  protected readonly suitcaseRows = computed((): SuitcaseRow[] => {
    const layout = this.layout();
    const items = this.unitItems();
    return BAG_ROWS.map(row => ({
      row,
      section: sectionOfRow(row),
      filled: layout[row].some(id => id !== null),
      cells: layout[row].map((id, index) => {
        const item = id === null ? null : (items.get(id) ?? null);
        return {
          id,
          item,
          label: this.slotLabel(row, item, index),
          locked: id !== null && this.reservedUnits().has(id),
          state: this.slotState(row, index),
          chosen: this.isTarget(row, index),
          picked: id !== null && this.isPicked({ from: 'slot', instanceId: id }),
        };
      }),
    }));
  });

  /** What the suitcase says under its slots: why nothing was equipped, or the chosen slot. */
  protected readonly suitcaseStatus = computed(() => {
    const notice = this.notice();
    if (notice) return notice;
    if (this.nothingToEquip()) return this.i18n.t('accounting.inventory.nothingToEquip');
    const target = this.targetInfo();
    // On the full screen the chosen slot opens a menu of items, so the text stays the usual one.
    if (target && this.menuLayout()) {
      return this.i18n.t('accounting.inventory.targetHint', { scope: target.scope });
    }
    return isOverflowing(this.layout()) ? this.i18n.t('accounting.inventory.overflow') : null;
  });

  /** Items with units outside the backpack, the ones the list can show. */
  private readonly available = computed(() =>
    [...this.stock().values()].filter(entry => entry.free.length > 0),
  );

  /** No item to equip nor equipped: the slots are only a glance and the list leads to the store. */
  protected readonly nothingToEquip = computed(
    () => this.available().length === 0 && this.placedCount() === 0,
  );

  /** Available items left by the filters, in the order the student picked. */
  protected readonly shown = computed(() =>
    sortInventory(
      filterInventory(this.available(), this.filters()),
      this.sort(),
      this.i18n.locale(),
    ),
  );

  /**
   * Whether a row already holds an item with the given effect (tpi-accounting#390).
   * A challenge takes at most one item of each effect per row.
   */
  protected rowHasEffect(
    row: BagRow,
    effect: string | undefined,
    ignoreInstanceId?: string,
  ): boolean {
    if (!effect) return false;
    const items = this.unitItems();
    return this.layout()[row].some(
      id => id !== null && id !== ignoreInstanceId && items.get(id)?.effect === effect,
    );
  }

  /**
   * True when a slot is chosen and the item cannot go in its row (either wrong scope or duplicate effect),
   * so the list fades it and the ones that can stand out.
   */
  protected isOffTarget(item: ItemFit): boolean {
    const target = this.targetInfo();
    return (
      target !== null &&
      (!canEquipIn(item, target.row) || this.rowHasEffect(target.row, item.effect))
    );
  }

  /** The chosen slot as drawn, which the menu of items hangs from; `null` with no slot chosen. */
  protected readonly slotAnchor = signal<HTMLElement | null>(null);

  /** The menu of the slot: on the full screen, while a slot is chosen and no item is picked. */
  protected readonly slotMenuOpen = computed(
    () =>
      !this.menuLayout() &&
      this.targetInfo() !== null &&
      this.picked() === null &&
      this.slotAnchor() !== null,
  );

  /** The items that fit the chosen slot, by name: the ones with a unit outside the backpack. */
  protected readonly slotChoices = computed((): SlotChoice[] => {
    const target = this.targetInfo();
    if (!target) return [];
    const fitting = this.available().filter(
      entry =>
        canEquipIn(entry.item, target.row) && !this.rowHasEffect(target.row, entry.item.effect),
    );
    return sortInventory(fitting, 'name', this.i18n.locale()).map(entry => ({
      item: entry.item,
      free: entry.free.length,
    }));
  });

  /** Under the slot, lined up with it; near an edge it goes above or lines up with its end. */
  protected readonly slotMenuPositions: ConnectedPosition[] = (
    [
      ['bottom', 'start'],
      ['bottom', 'end'],
      ['top', 'start'],
      ['top', 'end'],
    ] as const
  ).map(([side, edge]): ConnectedPosition => ({
    originX: edge,
    originY: side,
    overlayX: edge,
    overlayY: side === 'bottom' ? 'top' : 'bottom',
    offsetY: side === 'bottom' ? 8 : -8,
  }));

  /** The menu of the slot, to move the focus into it. */
  private readonly slotMenu = viewChild(SlotItemMenuComponent);

  /**
   * Moves the focus into the menu, unless the person is on the list (an item popup that just
   * closed leaves it on its tile): it only takes the focus from the backpack, where the slot was
   * pressed, or from nowhere.
   */
  protected focusSlotMenu(): void {
    afterNextRender(
      () => {
        const active = document.activeElement;
        if (active && active !== document.body && !active.closest('.suitcase')) return;
        this.slotMenu()?.focus();
      },
      { injector: this.injector },
    );
  }

  /**
   * Escape or Tab with the focus on the chosen slot, or on no element (an empty menu has nothing
   * to focus, and Safari does not focus a button when it is clicked) lets the slot go. With the
   * focus inside the menu it answers itself, and anywhere else (the list, the search) the key is
   * left alone.
   */
  protected onSlotMenuKeydown(event: KeyboardEvent): void {
    if (event.key !== 'Escape' && event.key !== 'Tab') return;
    const from = event.target;
    if (!(from instanceof Element)) return;
    if (from !== document.body && !this.slotAnchor()?.contains(from)) return;
    this.releaseSlot();
  }

  /**
   * An item of the menu goes into the chosen slot, and the slot is let go. The menu item that had
   * the focus goes away, so the focus moves to the slot once it draws the item it was given.
   */
  protected pickForSlot(itemId: string): void {
    const target = this.targetInfo();
    if (!target || this.saving()) return;
    const anchor = this.slotAnchor();
    // A unit that was taken in the meantime (a challenge spent it) leaves nothing to place: say so.
    if (!this.equipInto(itemId, target) && !this.confirmTtlOpen())
      this.notice.set(this.i18n.t('accounting.inventory.noFreeSlot'));
    this.target.set(null);
    afterNextRender(() => anchor?.querySelector<HTMLElement>('button')?.focus(), {
      injector: this.injector,
    });
  }

  /** Escape or Tab: the slot is let go and the focus goes back to it, so Tab goes on from there. */
  protected releaseSlot(): void {
    const anchor = this.slotAnchor();
    this.target.set(null);
    anchor?.querySelector<HTMLElement>('button')?.focus();
  }

  /**
   * A click elsewhere lets the slot go: the search, the filters, the order, the pager or the rest
   * of the page. The slots and the tiles of the list handle their own click.
   */
  protected closeSlotMenuOutside(event: MouseEvent): void {
    const target = event.target;
    if (target instanceof Element && target.closest('.suitcase .drop, .pool')) return;
    this.target.set(null);
  }

  /** The popup shows while the picked item is still there and its tile is drawn. */
  protected readonly popupOpen = computed(
    () => this.popupAnchor() !== null && this.selected() !== null,
  );

  /** Closes the popup and lets go of the picked item. */
  protected closePopup(): void {
    // The popup of a catalog item hid the slot menu while it was open; letting the slot go keeps
    // the menu from coming back, and taking the focus, when the popup closes.
    if (this.picked()?.from === 'pool') this.target.set(null);
    this.picked.set(null);
  }

  /** Closed from inside the popup ("×" or Escape): focus goes back to the tile it hung from. */
  protected closePopupToTile(): void {
    const anchor = this.popupAnchor();
    this.closePopup();
    anchor?.querySelector<HTMLElement>('button, [tabindex]')?.focus();
  }

  /** Focus enters the popup when it opens, or when the button that had it was replaced. */
  protected focusPopup(): void {
    afterNextRender(() => this.popupPanel()?.focus(), { injector: this.injector });
  }

  /** A click elsewhere on the page closes it; clicks on this screen are tiles and slots, which
   * pick another item or take the picked one, so they handle the popup themselves. */
  protected closePopupOutside(event: MouseEvent): void {
    const target = event.target;
    if (target instanceof Node && this.host.nativeElement.contains(target)) return;
    this.closePopup();
  }

  protected onPopupPosition({ connectionPair }: ConnectedOverlayPositionChange): void {
    this.popupPlacement.set({
      above: connectionPair.overlayY === 'bottom',
      align: connectionPair.overlayX,
    });
  }

  protected onPopupKeydown(event: KeyboardEvent): void {
    if (event.key === 'Escape') this.closePopupToTile();
  }

  /** True when an item glows in its scope colour: always, unless the chosen slot rules it out. */
  protected glows(item: ItemFit): boolean {
    return !this.isOffTarget(item);
  }

  /** Kit scope of an item, which names the colour of its glow. */
  protected glowScope(scope: ItemScope): string {
    return tileScope(scope);
  }

  /** The page shown: the one asked for, pulled back when the list shrinks below it. */
  protected readonly page = computed(() => {
    const lastPage = Math.max(0, Math.ceil(this.shown().length / this.activePageSize()) - 1);
    return Math.min(this.requestedPage(), lastPage);
  });

  protected readonly pageEntries = computed(() => {
    const size = this.activePageSize();
    const start = this.page() * size;
    return this.shown().slice(start, start + size);
  });

  protected readonly hasFilters = computed(() => hasInventoryFilters(this.filters()));

  /**
   * The scope and type filters, each a group of chips. Every option says how many items it would
   * list with the search and the other group applied, and can be picked even with none, so a
   * picked option never locks the rest out.
   */
  protected readonly filterMenus = computed((): FilterMenu[] => {
    this.i18n.lang();
    const filters = this.filters();
    const available = this.available();
    const scopeCounts = facetCounts(available, filters, 'scopes');
    const kindCounts = facetCounts(available, filters, 'kinds');
    const owned = new Set(available.map(entry => kindOf(entry.item)));
    const scopes = FILTER_SCOPES.map(scope => ({
      value: scope,
      label: this.i18n.t(sectionOfScope(scope).labelKey),
      count: scopeCounts.get(scope) ?? 0,
    }));
    const kinds = FILTER_KINDS.filter(
      kind => ALWAYS_LISTED_KINDS.includes(kind) || owned.has(kind) || filters.kinds.includes(kind),
    ).map(kind => ({
      value: kind,
      label: this.i18n.t(`accounting.inventory.kinds.${kind}`),
      count: kindCounts.get(kind) ?? 0,
    }));
    return [
      { id: 'scopes', label: this.i18n.t('accounting.inventory.filters.scopes'), options: scopes },
      { id: 'kinds', label: this.i18n.t('accounting.inventory.filters.kinds'), options: kinds },
    ];
  });

  /** One order at a time, so the bar lists them in a select. */
  protected readonly sortOptions = computed((): GenericSelectOption[] => {
    this.i18n.lang();
    return INVENTORY_SORTS.map(id => ({
      value: id,
      label: this.i18n.t(`accounting.inventory.filters.sort.${id}`),
    }));
  });

  /** The picked item with what can be done with it, while it is still there. */
  protected readonly selected = computed(() => {
    const picked = this.picked();
    if (!picked) return null;
    if (picked.from === 'slot') {
      const item = this.unitItems().get(picked.instanceId);
      return item && slotOf(this.layout(), picked.instanceId)
        ? { item, from: 'slot' as const, free: 0, slot: null }
        : null;
    }
    const entry = this.stock().get(picked.itemId);
    if (!entry || entry.free.length === 0) return null;
    return {
      item: entry.item,
      from: 'pool' as const,
      free: entry.free.length,
      slot: this.slotFor(entry.item),
    };
  });

  /** The mascot in the item popup is happy with the pick and startled by a failed save. */
  protected readonly mascotMood = computed((): MascotMood => {
    if (this.saveError()) return 'oops';
    return this.selected() ? 'happy' : 'idle';
  });

  /** The chosen slot, while it is still free, with the name of its row. */
  protected readonly targetInfo = computed(() => {
    const target = this.target();
    if (!target || this.layout()[target.row][target.index] !== null) return null;
    this.i18n.lang();
    return {
      ...target,
      scope: this.i18n.t(sectionOfRow(target.row).labelKey),
    };
  });

  /** The item that would go into a slot now: the dragged one or the picked one. */
  private readonly incoming = computed<ItemFit | null>(() => {
    const dragging = this.dragging();
    if (dragging) return dragging;
    const selected = this.selected();
    return selected?.from === 'pool' ? selected.item : null;
  });

  /**
   * Whether the item being moved fits a slot, so the slot lights up or dims; with nothing moving,
   * the chosen slot is the one lit.
   */
  protected slotState(row: BagRow, index: number): ItemSlotState {
    const incoming = this.incoming();
    if (!incoming) return this.isTarget(row, index) ? 'ready' : 'empty';
    return canEquipIn(incoming, row) && !this.rowHasEffect(row, incoming.effect) ? 'ready' : 'off';
  }

  protected isTarget(row: BagRow, index: number): boolean {
    const target = this.targetInfo();
    return target?.row === row && target.index === index;
  }

  /**
   * A free slot pressed with no item of the list picked becomes the chosen slot, or stops being
   * it when pressed again. With an item picked, the slot receives it instead (`placePicked`).
   */
  protected chooseSlot(row: BagRow, index: number): void {
    if (this.picked()?.from === 'pool' || this.layout()[row][index] !== null) return;
    this.notice.set(null);
    this.target.set(this.isTarget(row, index) ? null : { row, index });
    // Another slot while the menu is open moves it there without opening it again: it gets the focus.
    if (this.target() !== null) this.focusSlotMenu();
  }

  /**
   * Double click on an available item: one unit goes to the chosen slot (or, with none chosen, to
   * the first free slot it fits). An item that does not fit the chosen row stays in the list and
   * the reason is read out.
   */
  protected quickEquip(item: AccountingItem): void {
    if (this.saving()) return;
    const slot = this.slotFor(item);
    if (slot) {
      this.equipInto(item.id, slot);
    } else {
      this.notice.set(this.noSlotReason(item));
    }
  }

  /** Why an item has no slot to go to now: the chosen row is another one, none is free, or duplicate effect. */
  protected noSlotReason(item: AccountingItem): string {
    this.i18n.lang();
    const target = this.targetInfo();
    if (target) {
      if (!canEquipIn(item, target.row)) {
        return this.i18n.t('accounting.inventory.doesNotFitTarget', {
          item: item.name,
          scope: target.scope,
        });
      }
      if (this.rowHasEffect(target.row, item.effect)) {
        return this.i18n.t('accounting.inventory.rejected.ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW');
      }
    }
    if (item.effect && rowsOf(item).every(row => this.rowHasEffect(row, item.effect))) {
      return this.i18n.t('accounting.inventory.rejected.ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW');
    }
    return this.i18n.t('accounting.inventory.noFreeSlot');
  }

  protected isPicked(target: Picked): boolean {
    const picked = this.picked();
    if (picked?.from === 'pool' && target.from === 'pool') return picked.itemId === target.itemId;
    if (picked?.from === 'slot' && target.from === 'slot') {
      return picked.instanceId === target.instanceId;
    }
    return false;
  }

  /** Tapping an item picks it and opens its popup; tapping it again lets it go. */
  protected pickFromPool(item: AccountingItem): void {
    this.notice.set(null);
    const again = this.isPicked({ from: 'pool', itemId: item.id });
    if (again) this.closePopup();
    else this.picked.set({ from: 'pool', itemId: item.id });
  }

  protected pickFromSlot(instanceId: string): void {
    if (this.reservedUnits().has(instanceId)) {
      this.explainInUse();
      return;
    }
    this.notice.set(null);
    const again = this.isPicked({ from: 'slot', instanceId });
    this.picked.set(again ? null : { from: 'slot', instanceId });
  }

  /**
   * "Equipar": one free unit of the picked item goes to the first free slot it fits. The popup
   * follows the unit when it was the last one, and "Quitar" takes the place of the button.
   */
  protected equipPicked(): void {
    const selected = this.selected();
    if (selected?.from !== 'pool' || !selected.slot) return;
    this.equipInto(selected.item.id, selected.slot);
    if (!this.confirmTtlOpen()) {
      this.focusPopup();
    }
  }

  /**
   * A free slot pressed while an item of the stock is picked receives one unit of it. Not while
   * the page saves: a second save in flight could answer out of order and show an old selection.
   */
  protected placePicked(row: BagRow, index: number): void {
    if (this.saving()) return;
    const picked = this.picked();
    if (picked?.from === 'pool') this.equipInto(picked.itemId, { row, index });
  }

  /** Double click on an equipped unit: it leaves its slot and goes back to the list. */
  protected quickRemove(instanceId: string): void {
    if (this.reservedUnits().has(instanceId)) {
      this.explainInUse();
    } else if (!this.saving()) {
      this.remove(instanceId);
    }
  }

  /** A unit in use cannot be moved: the status line says why instead of doing nothing. */
  private explainInUse(): void {
    this.notice.set(this.i18n.t('accounting.inventory.inUseNotice'));
  }

  /** "Quitar" of the picked unit: the popup closes and focus goes to the list the unit is back in. */
  protected removePicked(): void {
    const picked = this.picked();
    if (picked?.from !== 'slot') return;
    this.remove(picked.instanceId);
    this.results()?.nativeElement.focus();
  }

  /**
   * "Quitar": the unit leaves its slot and goes back to the stock. A unit in use never leaves,
   * whoever calls: the callers check it too, but a new path must not be able to take it out.
   */
  protected remove(instanceId: string): void {
    if (this.reservedUnits().has(instanceId) || !slotOf(this.layout(), instanceId)) return;
    if (this.isPicked({ from: 'slot', instanceId })) this.picked.set(null);
    const item = this.unitItems().get(instanceId);
    this.stashMove.set({ direction: 'out', art: item?.art });
    this.commit(removeUnit(this.layout(), instanceId));
  }

  protected dragStarted(item: ItemFit): void {
    this.dragging.set({
      scope: item.scope,
      usableInExams: item.usableInExams,
      effect: item.effect,
    });
  }

  protected dragEnded(): void {
    this.dragging.set(null);
  }

  /** Only free slots of a row the dragged item fits and that does not already have its effect take it. */
  protected readonly canEnterSlot = (
    drag: CdkDrag<SuitcaseDragData>,
    drop: CdkDropList<BagSlot>,
  ): boolean => {
    const { row, index } = drop.data;
    const current = this.layout()[row][index];
    const data = drag.data;
    if (!canEquipIn(data, row)) return false;
    if (current !== null && (data.from !== 'slot' || current !== data.instanceId)) return false;
    const ignoreId = data.from === 'slot' ? data.instanceId : undefined;
    return !this.rowHasEffect(row, data.effect, ignoreId);
  };

  /** The stock only takes units that come from a slot. */
  protected readonly canEnterPool = (drag: CdkDrag<SuitcaseDragData>): boolean =>
    drag.data.from === 'slot';

  protected dropOnSlot(event: CdkDragDrop<BagSlot, unknown, SuitcaseDragData>): void {
    const data = event.item.data;
    const slot = event.container.data;
    if (data.from === 'pool') {
      this.equipInto(data.itemId, slot);
      return;
    }
    const item = this.unitItems().get(data.instanceId);
    if (item && this.rowHasEffect(slot.row, item.effect, data.instanceId)) {
      this.notice.set(
        this.i18n.t('accounting.inventory.rejected.ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW'),
      );
      return;
    }
    const next = placeUnit(this.layout(), data.instanceId, data, slot);
    if (next) this.commit(next);
  }

  protected dropOnPool(event: CdkDragDrop<unknown, unknown, SuitcaseDragData>): void {
    const data = event.item.data;
    if (data.from === 'slot') this.remove(data.instanceId);
  }

  /** Another filter, order or page redraws the list, so the picked item and its popup go. */
  protected setFilters(change: Partial<InventoryFilters>): void {
    this.closePopup();
    this.filters.update(filters => ({ ...filters, ...change }));
  }

  protected clearFilters(): void {
    this.closePopup();
    this.filters.set(NO_INVENTORY_FILTERS);
  }

  protected setSort(id: string | undefined): void {
    const sort = INVENTORY_SORTS.find(known => known === id);
    if (!sort) return;
    this.closePopup();
    this.sort.set(sort);
  }

  /** Another size: the first page again, as the page count changes. */
  protected setPageSize(size: number): void {
    this.pickedPageSize.set(size);
    this.requestedPage.set(0);
  }

  /** Another page: the list takes the focus, so a keyboard or screen reader starts on it. */
  protected changePage(page: number): void {
    this.closePopup();
    this.requestedPage.set(page);
    this.results()?.nativeElement.focus();
  }

  /** Uses left of a multi-use item, e.g. 3 of 3; `null` for an item used once. */
  protected usesOf(item: AccountingItem): { left: number; max: number } | null {
    return (item.maxCharges ?? 1) > 1 && item.remainingUses !== undefined
      ? { left: item.remainingUses, max: item.maxCharges ?? 1 }
      : null;
  }

  /** What the item does: its own text, else the one of its type; `null` when there is none. */
  protected descriptionOf(item: AccountingItem): string | null {
    if (item.description) return item.description;
    this.i18n.lang();
    const kind = kindOf(item);
    return DESCRIBED_KINDS.includes(kind)
      ? this.i18n.t(`accounting.inventory.kindDescriptions.${kind}`)
      : null;
  }

  /** How the scope of an item is named and drawn. */
  protected sectionOf(item: AccountingItem): ItemScopeSection {
    return sectionOfScope(item.scope);
  }

  /** Name of a slot. A unit in use says so in its own tile, so the slot never repeats it. */
  protected slotLabel(row: BagRow, item: AccountingItem | null, index = -1): string {
    this.i18n.lang();
    const scope = this.i18n.t(sectionOfRow(row).labelKey);
    if (item) return this.i18n.t('accounting.inventory.slotWith', { item: item.name, scope });
    return this.i18n.t(
      this.isTarget(row, index)
        ? 'accounting.inventory.chosenSlot'
        : 'accounting.inventory.emptySlot',
      { scope },
    );
  }

  /**
   * Keeps a page as large as the list: the columns its grid draws times the rows of tiles that fit
   * its height. Stacked on a small screen, or in the menu strip, the list grows with its page, so
   * the page stays fixed.
   */
  private fitPageToList(): void {
    const list = this.results()?.nativeElement;
    if (!list || typeof ResizeObserver === 'undefined') return;
    const fit = (): void => {
      const style = getComputedStyle(list);
      const columns = style.gridTemplateColumns.split(' ').filter(Boolean).length || 1;
      // The menu strip has no height of its own: it grows with its page, so a page is a few rows.
      if (this.menuLayout()) {
        this.pageSize.set(columns * MIN_POOL_ROWS);
        return;
      }
      if (window.matchMedia(STACKED_LAYOUT).matches) {
        this.pageSize.set(POOL_PAGE_SIZE);
        return;
      }
      const gap = parseFloat(style.rowGap) || 0;
      const room =
        list.clientHeight - parseFloat(style.paddingTop) - parseFloat(style.paddingBottom);
      const drawn = list.querySelector('.drag')?.getBoundingClientRect().height ?? 0;
      const zoom = parseFloat(style.getPropertyValue('--tile-zoom'));
      const tile = drawn > 0 ? drawn : zoom > 0 ? KIT_TILE_SIZE * zoom : TILE_HEIGHT;
      const rows = Math.max(MIN_POOL_ROWS, Math.floor((room + gap) / (tile + gap)));
      this.pageSize.set(columns * rows);
    };
    fit();
    const observer = new ResizeObserver(fit);
    observer.observe(list);
    this.destroyRef.onDestroy(() => observer.disconnect());
  }

  /** Where an item goes now: the chosen slot (or the next free one of its row) when there is one,
   * else the first free slot it fits, in the preferred row first; `null` when it does not fit or duplicates an effect. */
  private slotFor(item: ItemFit): BagSlot | null {
    const target = this.targetInfo();
    if (target) {
      if (!canEquipIn(item, target.row)) return null;
      if (this.rowHasEffect(target.row, item.effect)) return null;
      return freeSlotFrom(this.layout(), target);
    }
    const rows = rowsOf(item);
    const preferred = this.preferredRow();
    const serves = (row: BagRow): boolean => row === preferred || row === 'ALL_CHALLENGES';
    const ordered = preferred
      ? [...rows.filter(serves), ...rows.filter(row => !serves(row))]
      : rows;
    for (const row of ordered) {
      if (this.rowHasEffect(row, item.effect)) continue;
      const index = this.layout()[row].indexOf(null);
      if (index >= 0) return { row, index };
    }
    return null;
  }

  /** Puts a free unit of the item in the slot; `false` when there is none to place. */
  private equipInto(itemId: string, slot: BagSlot, confirmed = false): boolean {
    const entry = this.stock().get(itemId);
    const unit = entry?.free[0];
    if (!entry || !unit) return false;
    if (this.rowHasEffect(slot.row, entry.item.effect, unit)) {
      this.notice.set(
        this.i18n.t('accounting.inventory.rejected.ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW'),
      );
      return false;
    }
    if (!confirmed && isNotActivatedTtl(entry.item)) {
      this.pendingTtlEquip.set({ itemId, slot, item: entry.item });
      this.confirmTtlOpen.set(true);
      return false;
    }
    const next = placeUnit(this.layout(), unit, entry.item, slot);
    if (!next) return false;
    if (entry.free.length === 1 && this.isPicked({ from: 'pool', itemId })) {
      this.picked.set({ from: 'slot', instanceId: unit });
    }
    // The chosen slot is taken: the next free one of its row stays chosen for the next item.
    const target = this.target();
    if (target?.row === slot.row && target.index === slot.index) {
      this.target.set(freeSlotFrom(next, slot));
    }
    this.stashMove.set({ direction: 'in', art: entry.item.art });
    this.commit(next);
    return true;
  }

  /** Every change of the backpack goes through here, so an old notice never stays behind. */
  private commit(next: BagLayout): void {
    this.notice.set(null);
    this.layout.set(next);
    this.selectionChange.emit(layoutSelection(next));
  }
}
