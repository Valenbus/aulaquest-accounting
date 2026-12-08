import {
  ChangeDetectionStrategy,
  ElementRef,
  Component,
  computed,
  inject,
  input,
  linkedSignal,
  signal,
} from '@angular/core';

import {
  GenericBadge,
  GenericButton,
  GenericButtonStyle,
  GenericConfirmModal,
  GenericIcon,
  GenericIconButton,
  GenericItemIcon,
  GenericSkeleton,
  GenericTooltip,
} from '@2026-p4-fe/ui';

import { I18nPort, TPipe } from '../../../../core/i18n';
import { AccountingApiService } from '../../data-access/accounting-http/accounting-api.service';
import { itemArt } from '../../data-access/item-art';
import {
  type AttemptEntry,
  type AttemptItem,
  type AttemptItemOutcome,
  hideAttemptItems,
  isAttemptItemsHidden,
  readAttemptItems,
  stateOf,
} from '../../data-access/attempt-items';

/** An item of the attempt with where it stands; no outcome while the inventory is being read. */
interface AttemptItemRow extends AttemptItem {
  outcome: AttemptItemOutcome | null;
}

/** Sprites shown on the closed bar; the count tells the rest. */
const BAR_SPRITES = 4;

let nextId = 0;

/**
 * Which equipped items an attempt entered with, while it runs. The items are the ones the Motor
 * answered it reserved when the roadmap opened the attempt, kept for the tab. Each one shows where it stands, read from the inventory; reserved, the normal
 * state, gets no badge. Once the attempt has its result the line goes away: the summary of the
 * result tells what became of the items.
 *
 * It is a single line: the hide button and a "?" that says what happens to the items, then a
 * button with the sprites and the count that opens the detail, floating under it so the line never
 * grows (in the sticky header of the classic view as over the arcade scene). The student can hide
 * it for the attempt after a confirmation. The entry kept by the roadmap draws it at once, with
 * placeholders until the inventory answers; without items or without the course it renders
 * nothing.
 *
 * Built from `GenericButton` (with `ariaExpanded`/`ariaControls`) because `GenericDisclosure` has
 * no single-line density yet: ui-kit#298.
 */
@Component({
  selector: 'app-attempt-items',
  imports: [
    GenericBadge,
    GenericButton,
    GenericButtonStyle,
    GenericConfirmModal,
    GenericIcon,
    GenericIconButton,
    GenericItemIcon,
    GenericSkeleton,
    GenericTooltip,
    TPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: {
    '(keydown.escape)': 'closeFromKeyboard()',
  },
  template: `
    @if (rows(); as rows) {
      <div class="attempt-items" data-testid="attempt-items">
        <div class="bar">
          <button
            genericIconButton
            class="hide-button"
            size="sm"
            type="button"
            [attr.aria-label]="'attemptItems.hide' | t"
            (click)="confirmingHide.set(true)"
          >
            <generic-icon name="close" [size]="16" />
          </button>
          <!-- The same small "?" as the Clásico / Arcade control of the attempt. -->
          <generic-tooltip [text]="helpText()" position="bottom">
            <button
              genericButton
              variant="quiet"
              size="sm"
              iconOnly
              type="button"
              class="help-dot"
              [attr.aria-label]="'attemptItems.help' | t"
            >
              ?
            </button>
          </generic-tooltip>
          <generic-button
            class="toggle"
            variant="ghost"
            size="sm"
            [ariaExpanded]="expanded()"
            [ariaControls]="panelId"
            (click)="expanded.set(!expanded())"
          >
            <span class="toggle-content">
              <span class="sprites" aria-hidden="true">
                @for (row of rows.slice(0, barSprites); track row.id) {
                  @if (row.art; as art) {
                    <generic-item-icon
                      [kind]="art.kind"
                      [tier]="art.tier"
                      [variant]="art.variant ?? 'default'"
                      [size]="18"
                    />
                  }
                }
              </span>
              <span>{{ 'attemptItems.enteredTitle' | t }}</span>
              <span class="count">{{ rows.length }}</span>
              <generic-icon class="chevron" name="chevron" [size]="14" />
            </span>
          </generic-button>
        </div>
        <div class="panel" [id]="panelId" [hidden]="!expanded()">
          <ul class="items">
            @for (row of rows; track row.id) {
              <li class="item">
                @if (row.art; as art) {
                  <generic-item-icon
                    [kind]="art.kind"
                    [tier]="art.tier"
                    [variant]="art.variant ?? 'default'"
                    [size]="24"
                  />
                }
                @if (row.name) {
                  <span>{{ row.name }}</span>
                } @else if (items.isLoading()) {
                  <generic-skeleton class="name-placeholder" variant="text" [lines]="1" />
                } @else {
                  <!-- A resumed attempt's item the inventory could not name: never a blank row. -->
                  <span>{{ 'attemptItems.reservedItem' | t }}</span>
                }
                @if (row.outcome; as outcome) {
                  <!-- Reserved is what any item in the attempt is: only the exception gets a badge. -->
                  @if (outcome === 'notTaken') {
                    <generic-badge size="sm" tone="neutral">
                      {{ 'attemptItems.outcome.notTaken' | t }}
                    </generic-badge>
                  } @else if (outcome === 'spent') {
                    <generic-badge size="sm" tone="neutral">
                      {{ 'attemptItems.outcome.spent' | t }}
                    </generic-badge>
                  }
                } @else if (items.isLoading()) {
                  <!-- A failed read leaves the state unknown: no badge, as for a reserved item. -->
                  <generic-skeleton class="badge-placeholder" variant="text" [lines]="1" />
                }
              </li>
            }
          </ul>
          @if (items.error()) {
            <!-- Without the inventory a spent item reads like a reserved one: say so. -->
            <p class="state-unknown" role="status">
              {{ 'attemptItems.stateUnknown' | t }}
              <generic-button variant="ghost" size="sm" (click)="items.reload()">
                {{ 'attemptItems.retry' | t }}
              </generic-button>
            </p>
          }
        </div>
      </div>
      <generic-confirm-modal
        [(open)]="confirmingHide"
        [title]="'attemptItems.hideConfirm.title' | t"
        [message]="'attemptItems.hideConfirm.message' | t"
        [confirmLabel]="'attemptItems.hideConfirm.confirm' | t"
        [cancelLabel]="'attemptItems.hideConfirm.cancel' | t"
        (confirmed)="hide()"
      />
    }
  `,
  styleUrl: './attempt-items.component.css',
})
export class AttemptItemsComponent {
  /** Cohort id of the course; without it nothing is shown. */
  readonly courseId = input<string | null>(null);
  /** Challenge of the attempt. */
  readonly challengeId = input<string | null>(null);
  readonly attemptId = input.required<string>();
  /** True once the attempt has its result: the summary of the result takes over, the line goes. */
  readonly settled = input(false);

  private readonly accounting = inject(AccountingApiService);
  private readonly i18n = inject(I18nPort);

  protected readonly items = this.accounting.myItemsResource(() =>
    this.hidden() || this.settled() ? undefined : (this.course() ?? undefined),
  );
  protected readonly panelId = `attempt-items-${nextId++}`;
  protected readonly barSprites = BAR_SPRITES;
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);

  /** Items the attempt entered with, as this tab saw them. */
  private readonly entered = linkedSignal<string, AttemptEntry | null>({
    source: this.attemptId,
    computation: attemptId => readAttemptItems(attemptId),
  });
  /** Course and challenge of the attempt: from the page, or as the roadmap kept them on entry. */
  private readonly course = computed(() => this.courseId() ?? this.entered()?.courseId ?? null);
  private readonly challenge = computed(
    () => this.challengeId() ?? this.entered()?.challengeId ?? null,
  );
  /** The student closed the box for this attempt. */
  private readonly hidden = linkedSignal<string, boolean>({
    source: this.attemptId,
    computation: attemptId => isAttemptItemsHidden(attemptId),
  });
  /** The detail floats over the page, so it opens only when asked. */
  protected readonly expanded = signal(false);
  protected readonly confirmingHide = signal(false);

  /**
   * The rows to show, or null while there is nothing to tell: the attempt used no items, or it
   * already has its result. The entry kept on the roadmap is drawn at once; the state of each item
   * comes with the inventory.
   */
  protected readonly rows = computed<AttemptItemRow[] | null>(() => {
    if (this.hidden() || this.settled() || !this.course() || !this.challenge()) return null;
    const entered = this.entered()?.items;
    if (!entered?.length) return null;
    const loaded = this.items.hasValue();
    const inventory = loaded ? (this.items.value()?.items ?? []) : [];
    return entered.map(item => {
      // A resumed attempt keeps the instances the Motor reserved, without their name or sprite.
      const unit = inventory.find(owned => owned.itemInstanceId === item.id);
      return {
        ...item,
        name: item.name !== '' ? item.name : (unit?.itemName ?? ''),
        art:
          item.art ??
          (unit
            ? itemArt(unit.itemType, unit.maxCharges, {
                shape: unit.iconShape,
                variant: unit.iconVariant,
              })
            : undefined),
        outcome: loaded ? stateOf(item, inventory) : null,
      };
    });
  });

  protected readonly notTaken = computed(
    () => this.rows()?.some(row => row.outcome === 'notTaken') ?? false,
  );

  /** What the "?" says: how the items are spent, and why some were not taken. */
  protected readonly helpText = computed(() => {
    const keys = this.notTaken()
      ? ['attemptItems.spentNote', 'attemptItems.notTakenNote']
      : ['attemptItems.spentNote'];
    return keys.map(key => this.i18n.t(key)).join(' ');
  });

  /** `Esc` closes the floating detail and gives the focus back to its button. */
  protected closeFromKeyboard(): void {
    if (!this.expanded()) return;
    this.expanded.set(false);
    this.host.nativeElement.querySelector<HTMLButtonElement>('.toggle button')?.focus();
  }

  /** Hides the box for the rest of the attempt, once the student confirmed it. */
  protected hide(): void {
    this.confirmingHide.set(false);
    this.hidden.set(true);
    hideAttemptItems(this.attemptId());
  }
}
