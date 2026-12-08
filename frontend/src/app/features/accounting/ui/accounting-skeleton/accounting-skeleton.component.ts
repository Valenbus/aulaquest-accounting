import { ChangeDetectionStrategy, Component, input } from '@angular/core';

import { GenericCard, GenericSkeleton } from '@2026-p4-fe/ui';

/** Section of the economy page the placeholder stands in for. */
export type AccountingSkeletonView = 'wallet' | 'movements' | 'inventory';

/** Tiles of the available items drawn while the backpack loads. */
const CATALOG_TILES = Array.from({ length: 12 }, (_, index) => index);
/** Slots of the backpack drawn while it loads: three rows of five. */
const BAG_SLOTS = Array.from({ length: 15 }, (_, index) => index);
/** Rows of the full list of movements drawn while it loads. */
const MOVEMENT_ROWS = Array.from({ length: 6 }, (_, index) => index);

/**
 * First load of the economy page: the cards the section is about to show, drawn empty, so the
 * layout is in place before the data arrives and nothing jumps when it does. Only the shapes;
 * screen readers hear the label once, from a status region with only that text.
 */
@Component({
  selector: 'app-accounting-skeleton',
  imports: [GenericCard, GenericSkeleton],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="skeleton">
      <!-- A live region with only the text: no aria-busy, which keeps some readers from reading it,
           and no aria-label, which would read the same text twice. -->
      <p class="tpi-sr-only" role="status">{{ label() }}</p>
      @switch (view()) {
        @case ('inventory') {
          <div class="inventory" aria-hidden="true">
            <generic-card padding="md" class="frame">
              <generic-skeleton variant="title" class="heading" />
              <div class="tiles">
                @for (tile of catalogTiles; track tile) {
                  <generic-skeleton class="block tile" />
                }
              </div>
            </generic-card>
            <generic-card padding="md" class="frame">
              <generic-skeleton variant="title" class="heading" />
              <generic-skeleton class="block bar" />
              <div class="slots">
                @for (slot of bagSlots; track slot) {
                  <generic-skeleton class="block tile" />
                }
              </div>
            </generic-card>
          </div>
        }
        @case ('movements') {
          <generic-card padding="md" class="frame" aria-hidden="true">
            <generic-skeleton class="block bar" />
            @for (row of movementRows; track row) {
              <div class="row">
                <generic-skeleton variant="avatar" />
                <generic-skeleton variant="text" [lines]="2" class="grow" />
                <generic-skeleton class="block amount" />
              </div>
            }
          </generic-card>
        }
        @default {
          <div class="wallet" aria-hidden="true">
            <generic-card padding="md" class="frame hero">
              <div class="hero-main">
                <generic-skeleton variant="title" />
                <generic-skeleton class="block figure" />
              </div>
              <generic-skeleton variant="text" [lines]="3" />
            </generic-card>
            <div class="stats">
              @for (stat of [0, 1, 2]; track stat) {
                <generic-card padding="md" class="frame">
                  <div class="row">
                    <generic-skeleton variant="avatar" />
                    <generic-skeleton variant="title" class="grow" />
                  </div>
                  <generic-skeleton class="block bar" />
                </generic-card>
              }
            </div>
            <div class="cards">
              @for (card of [0, 1]; track card) {
                <generic-card padding="md" class="frame">
                  <generic-skeleton variant="title" class="heading" />
                  <generic-skeleton variant="text" [lines]="4" />
                </generic-card>
              }
              <generic-card padding="md" class="frame wide">
                <generic-skeleton variant="title" class="heading" />
                <generic-skeleton variant="text" [lines]="4" />
              </generic-card>
            </div>
          </div>
        }
      }
    </div>
  `,
  styleUrl: './accounting-skeleton.component.css',
})
export class AccountingSkeletonComponent {
  /** Section of the page being loaded; each draws the cards it will show. */
  readonly view = input<AccountingSkeletonView>('wallet');
  /** What is loading, read once by screen readers. */
  readonly label = input.required<string>();

  protected readonly catalogTiles = CATALOG_TILES;
  protected readonly bagSlots = BAG_SLOTS;
  protected readonly movementRows = MOVEMENT_ROWS;
}
