import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  linkedSignal,
  model,
  output,
} from '@angular/core';

import {
  GenericButton,
  GenericBadge,
  GenericButtonStyle,
  GenericCallout,
  GenericEmptyState,
  GenericIcon,
  GenericInput,
  GenericItemIcon,
  GenericPagination,
  GenericSearchField,
  GenericSegmented,
  GenericSelect,
  GenericSkeleton,
  GenericSpinner,
  GenericStat,
} from '@2026-p4-fe/ui';
import type { GenericSegmentedOption, GenericSelectOption } from '@2026-p4-fe/ui';

import {
  CUSTOM_PERIOD,
  MOVEMENT_DIRECTIONS,
  MOVEMENT_PERIODS,
  coinsBalanceOf,
  filterMovements,
  groupMovementsByDay,
  isMovementPeriod,
  isMovementResourceFilter,
  isUnchanged,
  movementParts,
} from '../../data-access/accounting-movements';
import type { BackendStudentEconomySummary } from '../../data-access/accounting-http/backend-accounting.dto';
import type { ItemLedgerEntry } from '../../data-access/item-ledger';
import type {
  CustomRangeProblem,
  MovementDayGroup,
  MovementDirection,
  MovementPeriod,
  MovementResource,
  MovementResourceFilter,
  WalletMovement,
} from '../../data-access/accounting-movements';
import type { ItemArt } from '../../data-access/item-art';
import type { MovementItem } from '../../data-access/movement-item';
import { isBonusPart } from '../../data-access/movement-transactions';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { PAGE_SIZE, PAGE_SIZE_OPTIONS } from '../../../../core/pagination';
import { RegionalFormatService } from '../../../../core/format';
import { HelpHintComponent } from '../../../../core/ui/help-hint/help-hint.component';
import { ACCOUNTING_HELP_TOPICS } from '../../help-topics';
import { ResourceAmountComponent } from '../resource-amount/resource-amount.component';
import { AnnouncePaginationDirective } from '../../../../core/a11y/pagination-announcer.directive';

/** Resources the list can be narrowed to; labels are `accounting.movements.resources.*`. */
const RESOURCES = ['all', 'coins', 'lives', 'xp', 'items'] as const;

/** The totals of the period the list shows, as Accounting sums them. */
export type WalletTotals = Pick<
  BackendStudentEconomySummary,
  'coinsEarned' | 'coinsSpent' | 'livesLost'
>;

/** A day of the list with the net change of each resource in it. */
interface DayView extends MovementDayGroup {
  net: string;
}

/**
 * Wallet movements of one course: filters (name, resource, period or a from/to range), the totals
 * of the whole period and the movements grouped by day, one numbered page at a time: the page of
 * the server (`serverPage`), or a slice of a list read whole, which it filters itself. Each
 * movement opens a detail with its full date and time, its amount, whether it was reverted and,
 * for a purchase, the item bought (its title already names its kind and origin); no id is ever shown. The resource, period and range
 * are models so the page can drive them (shortcuts of the stats strip, what it asks the server).
 */
@Component({
  selector: 'app-wallet-movements',
  imports: [
    AnnouncePaginationDirective,
    TPipe,
    GenericBadge,
    GenericButton,
    GenericButtonStyle,
    GenericCallout,
    GenericEmptyState,
    GenericIcon,
    GenericInput,
    GenericItemIcon,
    GenericPagination,
    GenericSearchField,
    GenericSegmented,
    GenericSelect,
    GenericSkeleton,
    GenericSpinner,
    GenericStat,
    HelpHintComponent,
    ResourceAmountComponent,
  ],
  templateUrl: './wallet-movements.component.html',
  styleUrl: './wallet-movements.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class WalletMovementsComponent {
  /** Rows of the page open, or of the whole period without a `serverPage`; newest first. */
  readonly movements = input.required<readonly WalletMovement[]>();
  /** Which list this is (its course and scope): another one starts on its first page. */
  readonly listId = input('');
  readonly loading = input(false);
  readonly error = input(false);
  /** Another page or filter is on its way: the rows shown stay, out of reach. */
  readonly refreshing = input(false);
  /** The page open and the transactions the server counts; null when the list was read whole. */
  readonly serverPage = input<{ index: number; total: number } | null>(null);
  /** False for a list that is not of every movement, whose totals nobody sums. */
  readonly showTotals = input(true);
  /** Totals of the period; null while they are not known, which reads as a dash and never as 0. */
  readonly totals = input<WalletTotals | null>(null);
  readonly totalsError = input(false);
  /** XP of the period: Roadmap's, so it is not among the totals of Accounting. */
  readonly xpNet = input(0);
  /** Transactions read when the list read whole left some out, so it says it is partial. */
  readonly truncatedAt = input<number | null>(null);
  /** XP movements read when the period has more. */
  readonly xpTruncatedAt = input<number | null>(null);
  /** The page could not place the XP that moved nothing in Accounting: some may be missing. */
  readonly xpPlacementError = input(false);
  /** Coins the course holds today (auction bids, purchases in progress); null hides the figure. */
  readonly reservedCoins = input<number | null>(null);

  readonly resource = model<MovementResourceFilter>('all');
  /** Net coins in, net coins out or every movement; the server applies it. */
  readonly direction = model<MovementDirection>('all');
  /** Why the custom range is not asked for yet, worked out by the page that asks for it. */
  readonly rangeProblem = input<CustomRangeProblem | undefined>(undefined);

  /** Months back, one of `MOVEMENT_PERIODS`, or `custom` for the from/to range. */
  readonly period = model<MovementPeriod>('3');
  /** First day of the custom range (`yyyy-mm-dd`), included. */
  readonly rangeFrom = model('');
  /** Last day of the custom range (`yyyy-mm-dd`), included. */
  readonly rangeTo = model('');

  /** Item the open purchase bought; null while it loads or when it could not be read. */
  readonly openItem = input<MovementItem | null>(null);
  readonly openItemLoading = input(false);
  /** The order of the open purchase could not be read, so its row says so. */
  readonly openItemFailed = input(false);

  /** Emitted when "Reintentar" of the error state is pressed. */
  readonly retry = output<void>();
  /** Emitted when "Reintentar" of the totals notice is pressed. */
  readonly totalsRetry = output<void>();
  /** Emitted when "Reintentar" of the notice of the XP that may be missing is pressed. */
  readonly xpPlacementRetry = output<void>();
  /** Emitted with the zero-based page the student went to. */
  readonly pageRequested = output<number>();
  /** Emitted with the movement whose detail the student opens, or null when they close it. */
  readonly opened = output<WalletMovement | null>();

  /** Definition of the movements, in the help button beside the title. */
  protected readonly help = ACCOUNTING_HELP_TOPICS;

  private readonly i18n = inject(I18nPort);
  private readonly formatService = inject(RegionalFormatService);

  /** Search by title, which only a list read whole can apply. */
  readonly query = model('');
  readonly pageSize = model<number>(PAGE_SIZE.dense);
  protected readonly pageSizeOptions = PAGE_SIZE_OPTIONS.dense;
  protected readonly resourceOptions = computed<GenericSelectOption[]>(() =>
    RESOURCES.map(value => ({
      value,
      label: this.text(`accounting.movements.resources.${value}`),
    })),
  );
  protected readonly directionOptions = computed<GenericSegmentedOption[]>(() =>
    MOVEMENT_DIRECTIONS.map(value => ({
      value,
      label: this.text(`accounting.movements.direction.${value}`),
    })),
  );
  protected readonly periodOptions = computed<GenericSelectOption[]>(() => [
    ...MOVEMENT_PERIODS.map(({ value, labelKey }) => ({ value, label: this.text(labelKey) })),
    { value: CUSTOM_PERIOD, label: this.text('accounting.movements.periods.custom') },
  ]);
  protected readonly isCustom = computed(() => this.period() === CUSTOM_PERIOD);
  /** True while the resource, the direction or the name narrows the list, so it can offer to clear them. */
  protected readonly isFiltered = computed(
    () => this.resource() !== 'all' || this.direction() !== 'all' || this.query().trim() !== '',
  );
  /** The server filtered its page; a list read whole is searched and narrowed here. */
  protected readonly filtered = computed(() =>
    this.serverPage()
      ? this.movements()
      : filterMovements(this.movements(), this.resource(), this.query()),
  );
  /** What the pager counts: transactions of the server, or rows of the list read whole. */
  protected readonly total = computed(() => this.serverPage()?.total ?? this.filtered().length);
  protected readonly countLabel = computed(() => {
    const server = this.serverPage();
    // A single page also lists the XP that moved nothing in Accounting, so its rows are the count.
    const count = server && server.total > this.pageSize() ? server.total : this.filtered().length;
    this.i18n.lang();
    return count === 1
      ? this.i18n.t('accounting.movements.countOne')
      : this.i18n.t('accounting.movements.countOther', { count: this.format(count) });
  });
  /**
   * The list and the filters the student set on it. Only a change here takes the student back to
   * the first page and closes the open detail: movements that land later (the XP of Roadmap, a
   * reload) leave them where they were.
   */
  private readonly filterKey = computed(() =>
    [
      this.listId(),
      this.resource(),
      this.direction(),
      this.query(),
      this.period(),
      this.rangeFrom(),
      this.rangeTo(),
    ].join('\n'),
  );
  /** Zero-based page the student went to; back to the first one when a filter changes. */
  protected readonly pickedPage = linkedSignal<string, number>({
    source: this.filterKey,
    computation: () => 0,
  });
  /** The page shown: the one the student went to, or the last one if the list got shorter. */
  protected readonly page = computed(() => {
    const last = Math.max(0, Math.ceil(this.total() / this.pageSize()) - 1);
    const server = this.serverPage();
    if (server) return Math.min(server.index, last);
    const openedId = this.openId();
    const openedIndex = openedId
      ? this.filtered().findIndex(movement => movement.id === openedId)
      : -1;
    if (openedIndex >= 0) return Math.floor(openedIndex / this.pageSize());
    return Math.min(this.pickedPage(), last);
  });
  /** Movement the student opened; closed when a filter changes. */
  private readonly pickedOpenId = linkedSignal<string, string | null>({
    source: this.filterKey,
    computation: () => null,
  });
  /** Movement whose detail is open, while it is still in the list. */
  protected readonly openId = computed(() => {
    const id = this.pickedOpenId();
    return id !== null && this.filtered().some(movement => movement.id === id) ? id : null;
  });
  private readonly pageMovements = computed(() => {
    if (this.serverPage()) return this.filtered();
    const start = this.page() * this.pageSize();
    return this.filtered().slice(start, start + this.pageSize());
  });
  /** A reversal of an older period can leave a side below zero: it then reads with its sign. */
  protected readonly credited = computed(() => {
    const earned = this.totals()?.coinsEarned;
    if (earned === undefined) return '—';
    return `${earned < 0 ? '−' : '+'}${this.format(Math.abs(earned))}`;
  });
  protected readonly spent = computed(() => {
    const spent = this.totals()?.coinsSpent;
    if (spent === undefined) return '—';
    return `${spent < 0 ? '+' : '−'}${this.format(Math.abs(spent))}`;
  });
  protected readonly spentTone = computed(() =>
    (this.totals()?.coinsSpent ?? 0) > 0 ? 'danger' : 'neutral',
  );
  /** Lives lost in the period; undoing the loss of an older one is no loss of this one. */
  protected readonly livesLost = computed(() => {
    const lost = this.totals()?.livesLost;
    return lost === undefined ? null : Math.max(lost, 0);
  });
  protected readonly livesUnit = computed(() =>
    this.text(
      `accounting.movements.units.${this.livesLost() === 1 ? 'lifeLostOne' : 'lifeLostOther'}`,
    ),
  );
  protected readonly groups = computed<DayView[]>(() =>
    groupMovementsByDay(
      this.pageMovements(),
      {
        today: this.text('accounting.movements.today'),
        yesterday: this.text('accounting.movements.yesterday'),
      },
      this.formatService,
    ).map(group => ({ ...group, net: this.dayNet(group.movements) })),
  );

  protected setPageSize(size: number): void {
    this.pageSize.set(size);
    this.pickedPage.set(0);
  }

  protected goToPage(page: number): void {
    this.pickedPage.set(page);
    this.pageRequested.emit(page);
    this.pickedOpenId.set(null);
    this.opened.emit(null);
  }

  protected onResourceChange(value: string): void {
    if (isMovementResourceFilter(value)) {
      this.resource.set(value);
    }
  }

  protected onDirectionChange(value: string): void {
    const direction = MOVEMENT_DIRECTIONS.find(known => known === value);
    if (direction) {
      this.direction.set(direction);
    }
  }

  protected onPeriodChange(value: string): void {
    if (isMovementPeriod(value)) {
      this.period.set(value);
    }
  }

  protected clearFilters(): void {
    this.resource.set('all');
    this.direction.set('all');
    this.query.set('');
  }

  protected toggle(movement: WalletMovement): void {
    const open = this.openId() === movement.id ? null : movement;
    this.pickedOpenId.set(open?.id ?? null);
    this.opened.emit(open);
  }

  protected format(value: number): string {
    return this.formatService.number(value);
  }

  protected signed(value: number): string {
    if (value === 0) {
      return '0';
    }
    return `${value > 0 ? '+' : '−'}${this.formatService.number(Math.abs(value))}`;
  }

  protected time(movement: WalletMovement): string {
    return this.formatService.time(movement.occurredAt);
  }

  protected when(movement: WalletMovement): string {
    return this.formatService.dateTime(movement.occurredAt);
  }

  protected unit(movement: WalletMovement): string {
    if (movement.item) {
      const count = Math.abs(movement.amount) === 1 ? 'One' : 'Other';
      return this.text(`accounting.itemLedger.units.${movement.item.unit}${count}`);
    }
    // A daily goal or streak bonus says it beside its amount: "+114 monedas de bono".
    if (isBonusPart(movement.kind)) {
      if (movement.resource === 'xp') {
        return this.text('accounting.movements.units.xpBonus');
      }
      const one = Math.abs(movement.amount) === 1;
      return this.text(`accounting.movements.units.${one ? 'coinBonusOne' : 'coinBonusOther'}`);
    }
    return this.unitOf(movement.resource, movement.amount);
  }

  /** True when the part is a daily goal or streak bonus: it carries a visible "Bono" tag. */
  protected isBonus(part: WalletMovement): boolean {
    return isBonusPart(part.kind);
  }

  /** True when some part of the row is a daily goal or streak bonus, which the detail explains. */
  protected hasBonus(movement: WalletMovement): boolean {
    return movementParts(movement).some(part => isBonusPart(part.kind));
  }

  /** What a row moved, one entry per resource: the coins of a purchase and the item it gave. */
  protected parts(movement: WalletMovement): readonly WalletMovement[] {
    return movementParts(movement);
  }

  /** A row that moved nothing (a grade correction worth 0) says so under its 0. */
  protected unchanged(movement: WalletMovement): boolean {
    return isUnchanged(movement);
  }

  /**
   * "Saldo total 180" after a row, reserved coins included; null when it moved no coins. A text,
   * so a balance of 0 still shows: the template only checks for null.
   */
  protected balanceLabel(movement: WalletMovement): string | null {
    const balance = coinsBalanceOf(movement);
    if (balance === null) {
      return null;
    }
    this.i18n.lang();
    return this.i18n.t('accounting.movements.balanceAfter', { balance: this.format(balance) });
  }

  /**
   * The same balance for the detail, where "Saldo total" is its own term; null when it moved no
   * coins. A text, so a balance of 0 still shows.
   */
  protected balanceValue(movement: WalletMovement): string | null {
    const balance = coinsBalanceOf(movement);
    return balance === null ? null : this.format(balance);
  }

  /** The items a joined transaction gave, which its detail names without asking Mercado. */
  protected itemLegs(movement: WalletMovement): (WalletMovement & { item: ItemLedgerEntry })[] {
    return (movement.legs ?? []).filter(
      (leg): leg is WalletMovement & { item: ItemLedgerEntry } => !!leg.item,
    );
  }

  /** Sprite of a movement: its item, or the one of its resource. */
  protected art(movement: WalletMovement): ItemArt {
    if (movement.item) return movement.item.art;
    return { kind: movement.resource === 'lives' ? 'heart' : 'coin', tier: 1 };
  }

  private unitOf(resource: MovementResource, amount: number): string {
    const one = Math.abs(amount) === 1;
    if (resource === 'lives') {
      return this.text(`accounting.movements.units.${one ? 'lifeOne' : 'lifeOther'}`);
    }
    // XP is XP, one or many.
    if (resource === 'xp') {
      return this.text('accounting.movements.units.xp');
    }
    return this.text(`accounting.movements.units.${one ? 'coinOne' : 'coinOther'}`);
  }

  /**
   * Net change of each resource in a day, e.g. `+40 monedas · −1 vida · +50 XP`. Items stay out:
   * units and uses do not add up.
   */
  private dayNet(movements: readonly WalletMovement[]): string {
    const resources: MovementResource[] = ['coins', 'lives', 'xp'];
    const parts = movements.flatMap(movementParts);
    return resources
      .map(resource => ({
        resource,
        total: parts
          .filter(movement => movement.resource === resource)
          .reduce((sum, movement) => sum + movement.amount, 0),
      }))
      .filter(({ total }) => total !== 0)
      .map(({ resource, total }) => `${this.signed(total)} ${this.unitOf(resource, total)}`)
      .join(' · ');
  }

  /** Translation that follows the active language. */
  private text(key: string): string {
    this.i18n.lang();
    return this.i18n.t(key);
  }
}
