import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';

import { GenericBadge, GenericButton, GenericCard, GenericIcon } from '@2026-p4-fe/ui';

import { ItemIcon3dComponent } from '../../../marketplace/ui/item-icon-3d/item-icon-3d.component';
import { countUnits } from '../../data-access/accounting-stock';
import {
  BAG_ROWS,
  backpackItems,
  buildLayout,
  layoutIds,
  unitIds,
} from '../../data-access/equip-layout';
import { tileScope } from '../../data-access/item-art';
import { sectionOfRow } from '../../data-access/accounting.models';
import type {
  AccountingItem,
  CourseAccounting,
  ItemScope,
} from '../../data-access/accounting.models';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { HelpHintComponent } from '../../../../core/ui/help-hint/help-hint.component';
import { ACCOUNTING_HELP_TOPICS } from '../../help-topics';

/**
 * Glance at what the student has equipped in one course, for the wallet view: the backpack
 * with its practical, theoretical and exercises-only rows (free slots included, as the inventory
 * draws them) and how many a challenge in progress reserved. The available items and the detail
 * of each one live in the inventory tab.
 */
@Component({
  selector: 'app-wallet-inventory-panel',
  imports: [
    TPipe,
    GenericBadge,
    GenericButton,
    GenericCard,
    GenericIcon,
    ItemIcon3dComponent,
    HelpHintComponent,
  ],
  template: `
    <!-- The kit card, so the panel has the same frame as the cards beside it in every appearance. -->
    <generic-card [stack]="true">
      <section class="panel" aria-labelledby="wallet-inventory-title">
        <header>
          <div class="title-row">
            <h2 id="wallet-inventory-title" class="title">
              <generic-icon name="bag" [size]="18" />
              {{ 'accounting.panel.title' | t }}
            </h2>
            <app-help-hint [topic]="help.items" />
          </div>
        </header>

        <div class="block">
          <p class="subhead">
            <span>{{ 'accounting.panel.equipped' | t }}</span>
            <span class="muted">
              {{
                (placedCount() === 1 ? 'accounting.panel.itemsOne' : 'accounting.panel.items')
                  | t: { count: placedCount() }
              }}
            </span>
          </p>
          <div class="compartments">
            @for (row of bagRows(); track row.row) {
              <div class="compartment">
                <!-- Named like the rows of the backpack: the kit marker of the scope the row holds
                     and its name, with what it takes under them. -->
                <div class="comp-label">
                  <div class="comp-title">
                    <span
                      class="scope-mark"
                      [class]="'tpi-scope-' + scopeOf(row.section.scope)"
                      aria-hidden="true"
                    ></span>
                    <h3 class="comp-name">{{ row.section.labelKey | t }}</h3>
                  </div>
                  <small>{{ row.section.hintKey | t }}</small>
                </div>
                <!-- ui-kit#250: generic-item-slot is always a button (a "+" when free, a remove
                     button when filled) and generic-item-tile a pressable tile; this glance only
                     shows, so its slots use the kit classes as plain images. -->
                <div class="bag-slots">
                  @for (cell of row.cells; track $index) {
                    @if (cell.item; as item) {
                      <div
                        class="tpi-slot tpi-filled glow"
                        [class.in-use]="cell.inUse"
                        role="img"
                        [attr.data-glow]="cell.glow"
                        [attr.aria-label]="cell.label"
                      >
                        <!-- The marker of the item's scope, in the corner as on its tile in the backpack. -->
                        <span
                          class="scope-mark tile-mark"
                          [class]="'tpi-scope-' + cell.glow"
                          aria-hidden="true"
                        ></span>
                        <app-item-icon-3d
                          [kind]="item.art.kind"
                          [tier]="item.art.tier"
                          [variant]="item.art.variant ?? 'default'"
                          [size]="36"
                        />
                        @if (cell.inUse) {
                          <!-- The same mark as the inventory; the slot name already says it. -->
                          <generic-badge
                            class="in-use-mark"
                            tone="gold"
                            appearance="solid"
                            size="sm"
                            aria-hidden="true"
                          >
                            {{ 'accounting.inventory.inUseBadge' | t }}
                          </generic-badge>
                        }
                      </div>
                    } @else {
                      <div class="tpi-slot" role="img" [attr.aria-label]="row.freeLabel"></div>
                    }
                  }
                </div>
              </div>
            }
          </div>
          @if (reservedCount() > 0) {
            <p class="muted reserved">
              {{ 'accounting.panel.reserved' | t: { count: reservedCount() } }}
            </p>
          }
        </div>

        <footer class="actions">
          <generic-button variant="ghost" size="sm" (click)="market.emit()">
            <generic-icon name="bag" [size]="14" />
            {{ 'accounting.panel.market' | t }}
          </generic-button>
          <generic-button variant="primary" size="sm" (click)="manage.emit()">
            {{ 'accounting.panel.viewInventory' | t }}
          </generic-button>
        </footer>
      </section>
    </generic-card>
  `,
  styleUrl: './wallet-inventory-panel.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WalletInventoryPanelComponent {
  readonly course = input.required<CourseAccounting>();

  private readonly i18n = inject(I18nPort);

  /** Emitted by "Ver inventario": the page opens the full inventory tab. */
  readonly manage = output<void>();
  /** Emitted by "Tienda": the page opens the market of this course. */
  readonly market = output<void>();

  /** Definition of the item statuses, in the help button beside the title. */
  protected readonly help = ACCOUNTING_HELP_TOPICS;

  /**
   * Rows of the backpack with their slots, laid out like the inventory does (the row
   * Accounting keeps for each unit), so a free slot shows as free and every equipped unit as its item, glowing in
   * the colour of its scope, as the inventory marks them.
   */
  private readonly layout = computed(() => buildLayout(backpackItems(this.course())));

  protected readonly bagRows = computed(() => {
    const placed = backpackItems(this.course());
    const layout = this.layout();
    const inUse = new Set(this.course().reservedItems.flatMap(unitIds));
    const byUnit = new Map<string, AccountingItem>();
    for (const item of placed) {
      for (const id of unitIds(item)) byUnit.set(id, item);
    }
    this.i18n.lang();
    return BAG_ROWS.map(row => {
      const section = sectionOfRow(row);
      return {
        row,
        section,
        freeLabel: this.i18n.t('accounting.inventory.emptySlot', {
          scope: this.i18n.t(section.labelKey),
        }),
        cells: layout[row].map(id => {
          const item = id === null ? null : (byUnit.get(id) ?? null);
          const used = id !== null && inUse.has(id);
          let label = item?.name ?? '';
          if (item && used) label = `${item.name} · ${this.i18n.t('accounting.slot.inUse')}`;
          return { item, label, inUse: used, glow: item ? tileScope(item.scope) : null };
        }),
      };
    });
  });
  /** Units drawn in the backpack, equipped or in use, so the count matches what the student sees. */
  protected readonly placedCount = computed(() => layoutIds(this.layout()).length);
  protected readonly reservedCount = computed(() => countUnits(this.course().reservedItems));

  /** Kit scope of a row, which names the shape and colour of its marker. */
  protected scopeOf(scope: ItemScope): string {
    return tileScope(scope);
  }
}
