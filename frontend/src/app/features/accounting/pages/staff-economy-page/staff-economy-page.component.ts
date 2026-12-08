import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  Injector,
  computed,
  effect,
  inject,
  input,
  linkedSignal,
  signal,
  untracked,
  viewChild,
  type WritableSignal,
} from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { finalize } from 'rxjs';

import {
  GenericBadge,
  GenericButton,
  GenericDrawer,
  GenericEmptyState,
  GenericIcon,
  GenericInput,
  GenericPagination,
  GenericSearchField,
  GenericSelect,
  GenericSkeleton,
  GenericSpinner,
  GenericCallout,
  GenericPopover,
  type GenericSelectOption,
} from '@2026-p4-fe/ui';

import { OverlayFocusDirective } from '../../../../core/a11y/overlay-focus.directive';
import { AnnouncePaginationDirective } from '../../../../core/a11y/pagination-announcer.directive';
import { formatInstant } from '../../../../core/format';
import { reloadAfterWrite, valueOr } from '../../../../core/http';
import { heldValue, quietReads, type QuietResource } from './quiet-reads';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { PAGE_SIZE, PAGE_SIZE_OPTIONS, persistedPageSize } from '../../../../core/pagination';
import { ExportService, type CsvColumn } from '../../../../core/services/export.service';
import { ResourceInvalidationService } from '../../../../core/realtime/resource-invalidation.service';
import { PermissionsService } from '../../../../core/services/permissions.service';
import { ToastService } from '../../../../core/services/toast.service';
import { ErrorStateComponent } from '../../../../core/ui/error-state/error-state.component';
import { CohortContextFacade } from '../../../courses/data-access/cohort-context.facade';
import { ListFilterBarComponent } from '../../../../shared/ui/list-filter-bar/list-filter-bar.component';
import { MultiSelectDropdownComponent } from '../../../../shared/ui/multi-select-dropdown/multi-select-dropdown.component';
import type { MultiSelectOption } from '../../../../shared/ui/multi-select-dropdown/multi-select-dropdown.models';
import { CohortGradesService } from '../../../courses/data-access/cohort-grades.service';
import {
  CatalogManageService,
  mapOffer,
} from '../../../marketplace/data-access/catalog-manage.service';
import { isMarketForbidden } from '../../../marketplace/data-access/market-api-error';
import { publicationState } from '../../../marketplace/data-access/offer-publication';
import { ManageForbiddenStateComponent } from '../../../marketplace/ui/manage-forbidden-state';
import { generalErrorMessageKey, toAccountingLoadError } from '../../data-access/accounting-error';
import type { CoinAdjustmentDraft, CoinAdjustmentMode } from '../../data-access/coin-adjustment';
import { CoinGrantFlow } from '../../data-access/coin-grant-flow';
import {
  ARGENTINA_TIME_ZONE,
  ECONOMY_PERIODS,
  MAX_STUDENT_IDS,
  applyFilter,
  chestOrdersOf,
  chipOf,
  coinsBalanceAfter,
  MOVEMENT_FILTER_NAMES,
  argentinaDay,
  economyWindow,
  joinStaffTransactions,
  matchingStudentIds,
  matchingStudents,
  withAccountLegajos,
  periodDays,
  periodSalesWindow,
  toStaffMovements,
  withoutIds,
  type BackendSale,
  type EconomyPeriod,
  type FilteredMovement,
  type MovementFilter,
  type SalesWindow,
  type StaffMovement,
} from '../../data-access/staff-economy';
import {
  OPEN_AMOUNT_RANGE,
  amountRangeOf,
  amountRangeProblem,
  applyTypes,
  coinsAmountOf,
  needsSalesToFilter,
  parseAmountBound,
  MOVEMENT_DIRECTIONS,
  type MovementDirection,
} from '../../data-access/staff-filters';
import { isOrderRef } from '../../data-access/movement-transactions';
import {
  StaffEconomyService,
  type StaffMovementsQuery,
  type StaffMovementsRead,
} from '../../data-access/staff-economy.service';
import { CoinAdjustmentPanelComponent } from '../../ui/coin-adjustment-panel/coin-adjustment-panel.component';
import { CoinGrantConfirmComponent } from '../../ui/coin-grant-confirm/coin-grant-confirm.component';
import {
  StaffEconomySummaryComponent,
  type CatalogFigures,
} from '../../ui/staff-economy-summary/staff-economy-summary.component';
import { StaffEconomyTotalsComponent } from '../../ui/staff-economy-totals/staff-economy-totals.component';
import {
  StaffMovementsTableComponent,
  type StaffMovementRow,
} from '../../ui/staff-movements-table/staff-movements-table.component';

/** One line of the exported file: what a row of the table shows, as plain values. */
interface StaffExportRow extends Record<string, unknown> {
  date: string;
  student: string;
  legajo: string;
  type: string;
  movement: string;
  /** Signed coins of the transaction; empty when it moved no coins. */
  amount: number | '';
  balance: number | '';
}

/** Columns of the file, in order; headers are `accounting.staffEconomy.export.col.*`. */
const EXPORT_COLUMNS: readonly (keyof StaffExportRow & string)[] = [
  'date',
  'student',
  'legajo',
  'type',
  'movement',
  'amount',
  'balance',
];

/** Sortable in a spreadsheet, on the clock of the screen. */
const EXPORT_DATE_TIME = 'yyyy-MM-dd HH:mm';

/** The last page of a server read that came back past its end; null for any other read. */
const lastPageOf = (read: StaffMovementsRead | undefined): number | null =>
  read?.paged && read.totalPages > 0 && read.page >= read.totalPages ? read.totalPages - 1 : null;

/** What a list shows at once: its rows and the transactions it counts. */
interface ListView {
  rows: StaffMovementRow[];
  total: number;
  /** Built from a read that settled: false until the first one, which shows the skeleton. */
  ready: boolean;
}

const NO_VIEW: ListView = { rows: [], total: 0, ready: false };

/** What a list would show now, whether a read of it is on its way, and whose list it is. */
interface ViewSource {
  next: ListView;
  loading: boolean;
  /** Another key (another student) starts over instead of keeping the list of the previous one. */
  key?: unknown;
}

/**
 * What a list shows, from one settled read: while the next one is on its way (another page,
 * another filter, a reload) it keeps the rows and total it shows, instead of mixing new ones with
 * old ones (E-04). The pager follows the page asked for at once; only the rows wait.
 */
function heldView(source: () => ViewSource): WritableSignal<ListView> {
  return linkedSignal<ViewSource, ListView>({
    source,
    computation: ({ next, loading, key }, previous) => {
      if (!loading) return next;
      return previous && previous.source.key === key ? previous.value : NO_VIEW;
    },
  });
}
/** Wait after the last keystroke: the search asks the server, and typing a year emits partial dates. */
const DEBOUNCE_MS = 300;

/**
 * Last day of the whole course: today in Argentina, the clock of the screen. The "to" field shows
 * it instead of starting empty, and the window still takes every movement up to now.
 */
const courseLastDay = (): string => argentinaDay(new Date());

/**
 * Economy of a course for its teaching staff, read only: every movement of coins, lives and items
 * beside the figures of the period. The period of the header and the dates of the bar are one
 * window, which the table and the cards share. `courseId` is bound from the route.
 */
// ui-review: a table to compare and audit, not a collection to browse, so it has no cards view (standards, decision 8); and a page sets no width of its own (standards, section 1).
@Component({
  selector: 'app-staff-economy-page',
  imports: [
    AnnouncePaginationDirective,
    CoinAdjustmentPanelComponent,
    CoinGrantConfirmComponent,
    ErrorStateComponent,
    GenericBadge,
    GenericButton,
    GenericCallout,
    GenericDrawer,
    GenericEmptyState,
    GenericIcon,
    GenericInput,
    GenericPagination,
    GenericPopover,
    ListFilterBarComponent,
    GenericSearchField,
    GenericSelect,
    MultiSelectDropdownComponent,
    GenericSkeleton,
    GenericSpinner,
    ManageForbiddenStateComponent,
    OverlayFocusDirective,
    StaffEconomySummaryComponent,
    StaffEconomyTotalsComponent,
    StaffMovementsTableComponent,
    TPipe,
  ],
  providers: [CoinGrantFlow],
  templateUrl: './staff-economy-page.component.html',
  styleUrl: './staff-economy-page.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StaffEconomyPageComponent {
  private readonly i18n = inject(I18nPort);
  private readonly permissions = inject(PermissionsService);
  private readonly economy = inject(StaffEconomyService);
  private readonly grades = inject(CohortGradesService);
  private readonly catalogService = inject(CatalogManageService);
  private readonly cohortContext = inject(CohortContextFacade);
  private readonly exporter = inject(ExportService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly injector = inject(Injector);

  /** Route param `:courseId` bound via `withComponentInputBinding`. */
  readonly courseId = input.required<string>();

  protected readonly pageSize = persistedPageSize(PAGE_SIZE.list);
  protected readonly pageSizeOptions = PAGE_SIZE_OPTIONS.list;
  /** Fed to the notice of a cut search, so its text says the same number the code uses. */
  protected readonly maxStudentIds = MAX_STUDENT_IDS;

  private readonly canView = computed(() => this.permissions.can('viewCohortEconomy'));
  private readonly course = computed(() => (this.canView() ? this.courseId() : undefined));

  // --- Filters ---

  protected readonly period = signal<EconomyPeriod>('course');
  protected readonly fromDay = signal('');
  protected readonly toDay = signal(courseLastDay());
  protected readonly search = signal('');
  /** Types picked; none is every type. */
  protected readonly types = signal<readonly MovementFilter[]>([]);
  /** The types picked need Mercado's sales to tell purchases from chests. */
  private readonly needsSales = computed(() => needsSalesToFilter(this.types()));
  /** Credits, debits, or all: the server compares the net coins of each transaction. */
  protected readonly direction = signal<MovementDirection>('all');
  /** Amount bounds as typed; the server gets them once typing has paused. */
  protected readonly minAmount = signal('');
  protected readonly maxAmount = signal('');

  /** Search and dates once typing has paused. */
  private readonly applied = signal(
    { search: '', from: this.fromDay(), to: this.toDay() },
    // Unchanged filters must not cancel and repeat what is being read.
    { equal: (a, b) => a.search === b.search && a.from === b.from && a.to === b.to },
  );

  /** Null when "from" is after "to": nothing is asked until it is fixed. */
  private readonly window = computed(() => economyWindow(this.applied().from, this.applied().to));

  protected readonly rangeError = computed(() =>
    this.window() ? '' : this.i18n.t('accounting.movements.range.invalid'),
  );

  /** What is wrong with the amount bounds; while there is something, they filter nothing. */
  protected readonly amountProblem = computed(() =>
    amountRangeProblem(this.minAmount(), this.maxAmount()),
  );
  /**
   * The range once typing has paused. Apart from `applied`, whose change reads the summary again:
   * the totals of the period ignore the amount.
   */
  private readonly amountRange = signal(OPEN_AMOUNT_RANGE, {
    equal: (a, b) => a.min === b.min && a.max === b.max,
  });

  /** The error goes on the field that has it: the bound that is not a number, or "to" when out of order. */
  protected readonly minAmountError = computed(() =>
    this.amountProblem() === 'invalid' && parseAmountBound(this.minAmount()) === undefined
      ? this.i18n.t('accounting.staffEconomy.filters.amountInvalid')
      : '',
  );
  protected readonly maxAmountError = computed(() => {
    const problem = this.amountProblem();
    if (problem === 'order') return this.i18n.t('accounting.staffEconomy.filters.amountOrder');
    return problem === 'invalid' && parseAmountBound(this.maxAmount()) === undefined
      ? this.i18n.t('accounting.staffEconomy.filters.amountInvalid')
      : '';
  });

  /** The days of the whole course (no "from", "to" on today) are the start, not a filter. */
  private readonly customDays = computed(
    () => this.fromDay() !== '' || this.toDay() !== courseLastDay(),
  );

  protected readonly isFiltered = computed(
    () => this.search().trim() !== '' || this.activeCount() > 0,
  );

  /** Every period, the custom window included: typing a date picks it. */
  protected readonly periodOptions = computed<GenericSelectOption[]>(() => {
    this.i18n.lang();
    return ECONOMY_PERIODS.map(value => ({
      value,
      label: this.i18n.t(`accounting.staffEconomy.period.${value}`),
    }));
  });

  protected readonly typeOptions = computed<MultiSelectOption[]>(() => {
    this.i18n.lang();
    // "Todos" is no option: nothing checked is every type.
    return MOVEMENT_FILTER_NAMES.filter(value => value !== 'all').map(value => ({
      value,
      label: this.i18n.t(`accounting.staffEconomy.filter.${value}`),
    }));
  });

  protected readonly directionOptions = computed<{ value: MovementDirection; label: string }[]>(
    () => {
      this.i18n.lang();
      return MOVEMENT_DIRECTIONS.map(value => ({
        value,
        label: this.i18n.t(`accounting.staffEconomy.filters.direction.${value}`),
      }));
    },
  );

  // The multi-select takes a mutable list.
  protected readonly selectedTypes = computed(() => [...this.types()]);

  /** Filters in use, for the count on "Filtros": the search has its own clear button. */
  protected readonly activeCount = computed(() => {
    const { min, max } = amountRangeOf(this.minAmount(), this.maxAmount());
    const period = this.period();
    return (
      (period === 'course' || (period === 'custom' && !this.customDays()) ? 0 : 1) +
      (this.types().length ? 1 : 0) +
      (this.direction() === 'all' ? 0 : 1) +
      (min !== null || max !== null ? 1 : 0)
    );
  });

  /** Accessible label for the popover trigger button, announcing active filter count. */
  protected readonly filtersTriggerLabel = computed(() => {
    const base = this.i18n.t('accounting.staffEconomy.filters.button');
    const count = this.activeCount();
    if (count === 0) return base;
    const countText =
      count === 1
        ? this.i18n.t('accounting.staffEconomy.filters.activeCountOne')
        : this.i18n.t('accounting.staffEconomy.filters.activeCountOther', { count });
    return `${base}, ${countText}`;
  });

  // --- Roster ---

  protected readonly roster = this.economy.rosterResource(this.course);
  private readonly rosterStudents = computed(() => valueOr(this.roster, undefined) ?? []);
  /** The legajo of each account, read once per roster: it does not move with the filters. */
  private readonly legajos = this.economy.legajosResource(() => {
    const courseId = this.course();
    const studentIds = this.rosterStudents().map(student => student.userId);
    return courseId && studentIds.length ? { courseId, studentIds } : undefined;
  });
  protected readonly students = computed(() =>
    withAccountLegajos(this.rosterStudents(), valueOr(this.legajos, undefined) ?? new Map()),
  );
  private readonly studentById = computed(
    () => new Map(this.students().map(student => [student.userId, student])),
  );

  /** Ids the search matched; unset without a search. */
  private readonly studentIds = computed(() =>
    matchingStudentIds(this.students(), this.applied().search),
  );

  /** A search has nobody to look for once the roster answered: no need to ask. */
  protected readonly nobodyMatched = computed(
    () => this.roster.hasValue() && this.studentIds()?.length === 0,
  );

  /** A search without a roster cannot run: the notice of the roster says so. */
  protected readonly searchUnavailable = computed(
    () => !!this.roster.error() && !!this.applied().search.trim(),
  );

  /**
   * More students match than the endpoint takes, so the list leaves some of them out. Only with a
   * search: an empty term matches the whole roster, but then the list is not filtered by student.
   */
  protected readonly searchCut = computed(
    () =>
      this.studentIds() !== undefined &&
      matchingStudents(this.students(), this.applied().search).length > MAX_STUDENT_IDS,
  );

  // --- Movements ---

  private readonly listKey = computed(() =>
    JSON.stringify([
      this.window(),
      this.types(),
      this.studentIds(),
      this.direction(),
      this.amountRange(),
    ]),
  );

  /** Zero-based page; back to the first one when a filter changes. */
  protected readonly page = linkedSignal<string, number>({
    source: this.listKey,
    computation: () => 0,
  });

  /**
   * The server pages the list whatever the filters, but a purchase against a chest: only Mercado's
   * sales tell them apart. The list then reads the whole period and cuts its own pages.
   */
  private readonly serverPaged = computed(() => !this.needsSales());

  /** What the table reads, without the page: the export reads every page of it. */
  private readonly baseQuery = computed<StaffMovementsQuery | undefined>(() => {
    const courseId = this.course();
    const window = this.window();
    const searching = !!this.applied().search.trim();
    if (!courseId || !window || this.nobodyMatched()) return undefined;
    // The search needs the roster to know which ids to ask for.
    if (searching && !this.roster.hasValue()) return undefined;
    return {
      courseId,
      window,
      types: this.types(),
      direction: this.direction(),
      range: this.amountRange(),
      studentIds: this.studentIds(),
    };
  });

  /**
   * What the table reads: the page open, or the whole period when the server cannot page it.
   * The same query is not read again when the roster or the language rebuild it.
   */
  private readonly query = computed<StaffMovementsQuery | undefined>(
    () => {
      const base = this.baseQuery();
      if (!base) return undefined;
      return this.serverPaged() ? { ...base, page: this.page(), size: this.pageSize() } : base;
    },
    { equal: (a, b) => JSON.stringify(a) === JSON.stringify(b) },
  );

  protected readonly movements = this.economy.movementsResource(this.query);

  /** The last page read: a reload keeps it in place instead of blanking the table. */
  private readonly lastPage = linkedSignal<
    StaffMovementsRead | undefined,
    StaffMovementsRead | undefined
  >({
    source: () => valueOr(this.movements, undefined),
    computation: (value, previous) => value ?? previous?.value,
  });

  /** The transactions read, one row each: the page open, or every one of the period. */
  private readonly transactions = computed<StaffMovement[]>(() =>
    this.nobodyMatched()
      ? []
      : joinStaffTransactions(toStaffMovements(this.lastPage()?.content ?? [])),
  );

  /**
   * The transactions the types show, with the amounts each one shows. The direction and the amount
   * are not looked at again: the server compared the net coins, which no single part shows.
   */
  private readonly filtered = computed(() =>
    applyTypes(this.transactions(), this.types(), this.chestOrders()),
  );

  /** Transactions of the list: the server counts them when it pages, the screen otherwise. */
  protected readonly total = computed(() => {
    const read = this.lastPage();
    return read?.paged && !this.nobodyMatched() ? read.totalElements : this.filtered().length;
  });

  /** Transactions the totals bar counts; null until the movements are first read, never a 0. */
  protected readonly totalsMovements = computed(() =>
    this.view().ready || this.nobodyMatched() ? this.view().total : null,
  );

  /** Transactions read when the read of the whole period was cut: it has more than that. */
  protected readonly truncatedAt = computed(() =>
    this.lastPage()?.cut ? this.transactions().length : null,
  );

  /** The page shown; the last one when a reload left fewer pages than the one open. */
  protected readonly shownPage = computed(() =>
    Math.min(this.page(), Math.max(Math.ceil(this.total() / this.pageSize()) - 1, 0)),
  );

  /** Transactions of the page shown: the server's page as it came, or a slice of the period. */
  private readonly ledger = computed(() => {
    if (this.lastPage()?.paged) return this.filtered();
    const start = this.shownPage() * this.pageSize();
    return this.filtered().slice(start, start + this.pageSize());
  });

  /**
   * A read is on its way: the movements, or the sales that name what each purchase bought and tell
   * a chest from a purchase. The list waits for both, so no title changes under the eyes.
   */
  protected readonly loading = computed(() => this.movements.isLoading() || this.sales.isLoading());
  protected readonly firstLoad = computed(
    () =>
      !this.nobodyMatched() &&
      !this.searchUnavailable() &&
      !this.view().ready &&
      !this.movements.error() &&
      !!this.window(),
  );

  private readonly loadError = computed(() => {
    const error = this.movements.error();
    return error ? toAccountingLoadError(error) : null;
  });

  protected readonly errorDescription = computed(() => {
    const kind = this.loadError()?.kind;
    if (!kind) return '';
    return this.i18n.t(generalErrorMessageKey(kind) ?? 'accounting.movements.loadErrorDescription');
  });

  protected readonly forbidden = computed(
    () =>
      !this.canView() ||
      this.loadError()?.kind === 'forbidden' ||
      isMarketForbidden(this.catalog.error()),
  );

  // --- What other services say about the rows ---

  /**
   * The sales of the period, read once for every page, filter and export of it: another page
   * never waits for Mercado again, and the titles of its purchases are there with its rows.
   */
  private readonly salesQuery = computed<{ courseId: string; window: SalesWindow } | undefined>(
    () => {
      const courseId = this.course();
      const { from, to } = this.applied();
      return courseId && this.window()
        ? { courseId, window: periodSalesWindow(from, to) }
        : undefined;
    },
    { equal: (a, b) => JSON.stringify(a) === JSON.stringify(b) },
  );

  /** What each direct purchase of the period bought, and whether it was a chest. */
  private readonly sales = this.economy.salesResource(this.salesQuery);
  /** The sales read, kept through a quiet failure (see `listQuiet`). */
  private readonly salesValue = heldValue(this.sales, () => this.listQuiet);

  /**
   * The sales could not be read, and the filter depends on them: a chest that gave an item reads
   * as a purchase, so "Compras" may show it and "Cofres" may leave it out.
   */
  protected readonly salesFailed = computed(
    () => !!this.sales.error() && this.needsSales() && !this.listQuiet.hidden(),
  );

  /** The sales of the period by order; empty while they are read or when they failed. */
  private readonly salesByOrder = computed(
    () => this.salesValue()?.byOrder ?? new Map<string, BackendSale>(),
  );

  /**
   * The period has more sales than a read takes, and the filter depends on them: the chests
   * among the rest read as purchases.
   */
  protected readonly salesCut = computed(() => !!this.salesValue()?.cut && this.needsSales());

  /** Chest orders of the period: Accounting pays a chest as a purchase. */
  private readonly chestOrders = computed(() => chestOrdersOf(this.salesByOrder()));

  private readonly rows = computed<StaffMovementRow[]>(() =>
    this.toRows(this.ledger(), this.salesByOrder(), this.chestOrders()),
  );

  /** What the table shows: its rows and total, from one settled read (see `heldView`). */
  protected readonly view = heldView(() => ({
    loading: this.loading(),
    next: {
      rows: this.rows(),
      total: this.total(),
      ready: !!this.lastPage() || this.nobodyMatched(),
    },
  }));

  /** Every page of the period is being read for the export: the button says so. */
  protected readonly exporting = signal(false);

  /** What is typed in the search, the dates or the amount is not applied yet (see `DEBOUNCE_MS`). */
  private readonly awaitingPause = computed(() => {
    const applied = this.applied();
    const range = this.amountRange();
    const typed = amountRangeOf(this.minAmount(), this.maxAmount());
    return (
      this.search() !== applied.search ||
      this.fromDay() !== applied.from ||
      this.toDay() !== applied.to ||
      typed.min !== range.min ||
      typed.max !== range.max
    );
  });

  /**
   * There is something to export, read with what the fields say and with valid dates: a file asked
   * during the pause of typing would have the filters of before.
   */
  protected readonly canExport = computed(
    () =>
      !this.awaitingPause() &&
      !this.loading() &&
      !this.exporting() &&
      this.filtered().length > 0 &&
      !this.rangeError(),
  );

  // --- Every movement of one student, in the side panel ---

  /** The student whose whole history is open; null while the panel is closed. */
  protected readonly historyStudent = signal<{
    id: string;
    name: string;
    studentNumber: string | null;
  } | null>(null);

  /** Zero-based page of the panel; back to the first one for another student. */
  protected readonly historyPage = linkedSignal<string | undefined, number>({
    source: () => this.historyStudent()?.id,
    computation: () => 0,
  });

  /**
   * A page of the whole course of the student, whatever the period and the filters: the panel
   * answers "what did this student do", and leaves the table behind it as it was.
   */
  private readonly historyQuery = computed<StaffMovementsQuery | undefined>(
    () => {
      const courseId = this.course();
      const student = this.historyStudent();
      return courseId && student
        ? {
            courseId,
            window: {},
            types: [],
            studentIds: [student.id],
            page: this.historyPage(),
            size: this.pageSize(),
          }
        : undefined;
    },
    { equal: (a, b) => JSON.stringify(a) === JSON.stringify(b) },
  );

  protected readonly history = this.economy.movementsResource(this.historyQuery);

  /** The last page read of the student: another page or a reload keeps it in place meanwhile. */
  private readonly historyRead = linkedSignal<
    { student: string | undefined; read: StaffMovementsRead | undefined },
    StaffMovementsRead | undefined
  >({
    source: () => ({
      student: this.historyStudent()?.id,
      read: valueOr(this.history, undefined),
    }),
    computation: ({ student, read }, previous) =>
      read ?? (previous && previous.source.student === student ? previous.value : undefined),
  });

  private readonly historyTransactions = computed<StaffMovement[]>(() =>
    joinStaffTransactions(toStaffMovements(this.historyRead()?.content ?? [])),
  );

  /**
   * What the purchases of the student bought, and which ones were chests: the sales of that
   * student in the whole course, read once with the panel, as its movements are.
   */
  private readonly historySales = this.economy.salesResource(
    computed<{ courseId: string; window: SalesWindow } | undefined>(
      () => {
        const courseId = this.course();
        const student = this.historyStudent();
        return courseId && student ? { courseId, window: { studentId: student.id } } : undefined;
      },
      { equal: (a, b) => JSON.stringify(a) === JSON.stringify(b) },
    ),
  );
  private readonly historySalesValue = heldValue(this.historySales, () => this.historyQuiet);
  private readonly historySalesByOrder = computed(
    () => this.historySalesValue()?.byOrder ?? new Map<string, BackendSale>(),
  );

  /** The sales could not be read: some chests of the student may read as purchases. */
  protected readonly historySalesFailed = computed(
    () => !!this.historySales.error() && !this.historyQuiet.hidden(),
  );

  private readonly historyFiltered = computed(() =>
    applyFilter(this.historyTransactions(), 'all', chestOrdersOf(this.historySalesByOrder())),
  );

  /** Transactions of the student in the whole course, as the server counts them. */
  protected readonly historyTotal = computed(() => this.historyRead()?.totalElements ?? 0);

  protected readonly historyShownPage = computed(() =>
    Math.min(this.historyPage(), Math.max(Math.ceil(this.historyTotal() / this.pageSize()) - 1, 0)),
  );

  /** Transactions of the page of the panel, one row each. */
  private readonly historyRows = computed<StaffMovementRow[]>(() => {
    const sales = this.historySalesByOrder();
    return this.toRows(this.historyFiltered(), sales, chestOrdersOf(sales));
  });

  /**
   * What the panel shows, from one settled read as the table does (see `heldView`). A reload
   * after an adjustment keeps what is shown; another student starts over, with the skeleton.
   */
  protected readonly historyView = heldView(() => ({
    key: this.historyStudent()?.id,
    loading: this.historyLoading(),
    next: { rows: this.historyRows(), total: this.historyTotal(), ready: !!this.historyRead() },
  }));

  /** The page of the student, or the sales that name its purchases, is on its way. */
  protected readonly historyLoading = computed(
    () => this.history.isLoading() || this.historySales.isLoading(),
  );

  /** Balance and coins of the student in the whole course: one page cannot add them up. */
  protected readonly historySummary = this.economy.studentSummaryResource(() => {
    const courseId = this.course();
    const studentId = this.historyStudent()?.id;
    return courseId && studentId ? { courseId, studentId } : undefined;
  });
  private readonly historySummaryValue = heldValue(this.historySummary, () => this.historyQuiet);
  protected readonly historyFigures = computed(() => {
    const summary = this.historySummaryValue();
    return {
      balance: summary?.totalBalance ?? null,
      earned: summary?.coinsEarned ?? null,
      spent: summary?.coinsSpent ?? null,
    };
  });

  /** The first read of a student: the skeleton, not the list of the one shown before. */
  protected readonly historyFirstLoad = computed(
    () => this.historyLoading() && !this.historyView().ready,
  );

  protected readonly historyErrorDescription = computed(() => {
    const error = this.history.error();
    if (!error) return '';
    const kind = toAccountingLoadError(error).kind;
    return this.i18n.t(generalErrorMessageKey(kind) ?? 'accounting.movements.loadErrorDescription');
  });

  protected readonly historySubtitle = computed(() => {
    const student = this.historyStudent();
    if (!student) return '';
    return student.studentNumber
      ? this.i18n.t('accounting.staffEconomy.history.subtitleWithNumber', {
          number: student.studentNumber,
        })
      : this.i18n.t('accounting.staffEconomy.history.subtitle');
  });

  /** Student of the open row, while their breakdown is not read yet. One call per student. */
  private readonly breakdownStudent = signal<string | null>(null);
  private readonly breakdown = this.grades.studentBreakdown(() => {
    const cohortId = this.course();
    const studentId = this.breakdownStudent();
    return cohortId && studentId ? { cohortId, studentId } : undefined;
  });
  private readonly readStudents = new Set<string>();

  /** Challenge title by attempt id in lower case, growing as students are opened. */
  protected readonly challengeTitles = signal<ReadonlyMap<string, string>>(new Map());

  // --- Who made a manual adjustment ---

  /** Only rows of a manual adjustment name a person: without one, nobody else is read. */
  private readonly namesPeople = computed(() =>
    [...this.transactions(), ...this.historyTransactions()].some(
      movement => !!movement.requestedBy,
    ),
  );

  /**
   * Every participant of the course, professors included. Someone who is not one (an admin
   * outside the cohort) reads as their role, and so does everybody when this read fails.
   */
  private readonly people = this.economy.rosterResource(
    () => (this.namesPeople() ? this.course() : undefined),
    null,
  );
  private readonly personById = computed(
    () =>
      new Map((valueOr(this.people, undefined) ?? []).map(person => [person.userId, person.name])),
  );

  // --- Credit adjustment, in its side panel ---

  /** An archived cohort takes no adjustment (the backend answers 409 anyway). */
  private readonly archived = computed(
    () => this.cohortContext.cohort()?.id === this.courseId() && this.cohortContext.isArchived(),
  );

  /**
   * What the person may adjust. Accounting decides who: the professor assigned to the cohort and
   * the admin get it, anyone else a 403, so the button simply does not show.
   */
  protected readonly policy = this.economy.coinGrantPolicyResource(() =>
    this.course() && !this.archived() ? this.course() : undefined,
  );
  protected readonly policyValue = computed(() => valueOr(this.policy, undefined));

  protected readonly canAdjust = computed(() => !!this.policyValue() && !this.archived());

  protected readonly adjustOpen = signal(false);
  protected readonly adjustMode = signal<CoinAdjustmentMode>('credit');
  /** Students the panel opens with: the one of a history, or nobody. */
  protected readonly adjustPreselected = signal<readonly string[]>([]);
  /**
   * The adjustment came from the history of one student: it is for that student only, and the
   * panel offers nobody else.
   */
  protected readonly adjustLocked = signal(false);

  /** Accounts of the course read while the panel is open: an adjustment only reaches active ones. */
  private readonly adjustAccountsCourse = computed(() =>
    this.adjustOpen() ? this.course() : undefined,
  );
  protected readonly adjustAccounts = this.economy.activeAccountsResource(
    this.adjustAccountsCourse,
  );
  /**
   * The students the panel offers: participants of the course with an active account in it, and
   * only the student of the history when the adjustment came from there.
   */
  protected readonly adjustStudents = computed(() => {
    const active = valueOr(this.adjustAccounts, undefined);
    if (!active) return [];
    const only = this.adjustLocked() ? new Set(this.adjustPreselected()) : null;
    return this.students().filter(
      student => active.has(student.userId) && (!only || only.has(student.userId)),
    );
  });
  protected readonly adjustListLoading = computed(
    () => this.roster.isLoading() || this.adjustAccounts.isLoading(),
  );
  protected readonly adjustListFailed = computed(
    () => !!this.roster.error() || !!this.adjustAccounts.error(),
  );

  /** Reads again whatever half of the list failed. */
  protected reloadAdjustList(): void {
    if (this.roster.error()) this.roster.reload();
    if (this.adjustAccounts.error()) this.adjustAccounts.reload();
  }

  /** Confirming and sending the adjustment, shared with the audit tab of the ADMIN. */
  protected readonly flow = inject(CoinGrantFlow);

  /** What the confirmation says; read by the tests. */
  protected readonly confirmMessage = this.flow.confirmMessage;
  /** Why the last adjustment failed; read by the tests. */
  protected readonly grantFailure = this.flow.failure;

  /** The panel stays while a grant is in flight: it closes once it has the answer. */
  protected readonly canCloseAdjust = (): boolean => !this.flow.busy();

  // --- Cards ---

  protected readonly summary = this.economy.summaryResource(() => {
    const courseId = this.course();
    const window = this.window();
    return courseId && window ? { courseId, window } : undefined;
  });
  protected readonly summaryValue = heldValue(this.summary, () => this.listQuiet);
  /** Coins of the period from the summary, never added up from the rows: those may be cut. */
  protected readonly totalsEarned = computed(() => this.summaryValue()?.coins.earned ?? null);
  protected readonly totalsSpent = computed(() => this.summaryValue()?.coins.spent ?? null);

  /**
   * The movements change while the page is open: a challenge pays coins or spends a life. When the
   * back says the attempts of the course changed, the page reads the table, its cards and the open
   * history again in the background, keeping its page, filters and the rows on screen meanwhile.
   * No polling: the shared stream pushes the change (and reloads once after a reconnection).
   */
  private readonly watchChanges = inject(ResourceInvalidationService).watch(
    'course-attempts',
    () => {
      const courseId = this.course();
      return courseId ? { courseId } : null;
    },
    () => this.reloadInBackground(),
  );

  /** What the list reads, and what a push reads again. */
  private readonly listResources = (): readonly QuietResource[] => [
    this.movements,
    this.sales,
    this.summary,
  ];
  /** What the panel of a student reads, and what a push reads again while it is open. */
  private readonly historyResources = (): readonly QuietResource[] => [
    this.history,
    this.historySales,
    this.historySummary,
  ];

  /**
   * The reads a push makes by itself (see `quietReads`): no spinner, no `aria-busy`, the table stays
   * reachable, and a failure keeps what is shown instead of the error.
   */
  private readonly listQuiet = quietReads(this.listResources);
  private readonly historyQuiet = quietReads(this.historyResources);

  /** A read the person asked for is on its way: the spinner, the status and the inert table. */
  protected readonly busy = computed(() => this.loading() && !this.listQuiet.hidden());
  protected readonly historyBusy = computed(
    () => this.historyLoading() && !this.historyQuiet.hidden(),
  );

  /** The list failed in a read the person asked for; a quiet one keeps the rows instead. */
  protected readonly listFailed = computed(
    () => !!this.movements.error() && !this.listQuiet.hidden(),
  );
  protected readonly summaryFailed = computed(
    () => !!this.summary.error() && !this.listQuiet.hidden(),
  );
  protected readonly historyFailed = computed(
    () => !!this.history.error() && !this.historyQuiet.hidden(),
  );
  protected readonly historySummaryFailed = computed(
    () => !!this.historySummary.error() && !this.historyQuiet.hidden(),
  );

  protected readonly catalog = this.catalogService.catalogResource(this.course);
  protected readonly catalogFailed = computed(
    () => !!this.catalog.error() && !isMarketForbidden(this.catalog.error()),
  );
  /** Sales of the store since it opened: the coins Mercado really charged, whatever the prices now. */
  protected readonly storeSales = this.economy.storeSalesResource(this.course);

  /** The offers of today and what they sold, read from Mercado. */
  protected readonly catalogFigures = computed<CatalogFigures | undefined>(() => {
    const raw = valueOr(this.catalog, undefined);
    if (!raw) return undefined;
    const now = new Date();
    const offers = raw.map(mapOffer);
    return {
      offers: offers.length,
      active: offers.filter(offer => publicationState(offer, now) === 'ACTIVE').length,
      unitsSold: offers.reduce((sum, offer) => sum + (offer.unitsSold || 0), 0),
      // Without the answer of Mercado it reads as a dash: it is never estimated.
      coinsSpent: valueOr(this.storeSales, undefined)?.totalCoinsSpent ?? null,
    };
  });

  private readonly main = viewChild<ElementRef<HTMLElement>>('main');

  constructor() {
    effect(onCleanup => {
      const next = { search: this.search(), from: this.fromDay(), to: this.toDay() };
      const timer = setTimeout(() => this.applied.set(next), DEBOUNCE_MS);
      onCleanup(() => clearTimeout(timer));
    });
    effect(onCleanup => {
      const range = amountRangeOf(this.minAmount(), this.maxAmount());
      const timer = setTimeout(() => this.amountRange.set(range), DEBOUNCE_MS);
      onCleanup(() => clearTimeout(timer));
    });
    // A reload (an adjustment, a voided grant) can leave fewer pages than the one open: the server
    // answers an empty page past the end, so the list goes back to its last page and asks again.
    effect(() => {
      const last = lastPageOf(valueOr(this.movements, undefined));
      if (last !== null && untracked(this.page) > last) this.page.set(last);
    });
    effect(() => {
      const last = lastPageOf(valueOr(this.history, undefined));
      if (last !== null && untracked(this.historyPage) > last) this.historyPage.set(last);
    });
    effect(() => {
      const breakdown = valueOr(this.breakdown, undefined);
      if (!breakdown) return;
      this.readStudents.add(breakdown.studentId);
      untracked(() => {
        const titles = new Map(this.challengeTitles());
        for (const challenge of breakdown.challenges) {
          const title = withoutIds(challenge.title);
          for (const attempt of challenge.attempts) {
            if (title) titles.set(attempt.attemptId.toLowerCase(), title);
          }
        }
        this.challengeTitles.set(titles);
      });
    });
  }

  /** A new rows-per-page size restarts both pagers on their first page. */
  protected setPageSize(size: number): void {
    this.pageSize.set(size);
    this.page.set(0);
    this.historyPage.set(0);
  }

  protected pickPeriod(value: string): void {
    const period = ECONOMY_PERIODS.find(candidate => candidate === value);
    if (!period) return;
    this.period.set(period);
    if (period === 'custom') return;
    const { from, to } = periodDays(period);
    this.fromDay.set(from);
    // The whole course has no "to" of its own: the field shows today, which covers it all.
    this.toDay.set(period === 'course' ? courseLastDay() : to);
  }

  /** Typing a day leaves the preset behind. */
  protected pickDay(bound: 'from' | 'to', day: string): void {
    (bound === 'from' ? this.fromDay : this.toDay).set(day);
    this.period.set('custom');
  }

  protected pickTypes(values: readonly string[]): void {
    this.types.set(MOVEMENT_FILTER_NAMES.filter(name => name !== 'all' && values.includes(name)));
  }

  protected pickDirection(value: string): void {
    this.direction.set(value === 'credit' || value === 'debit' ? value : 'all');
  }

  /** A link of a card narrows the table and takes the reader to it. */
  protected pickFromCard(filter: MovementFilter): void {
    this.types.set(filter === 'all' ? [] : [filter]);
    this.main()?.nativeElement.scrollIntoView({ block: 'start' });
  }

  /** Every filter back to its start value; the panel stays as it is. */
  protected clearFilters(): void {
    this.types.set([]);
    this.search.set('');
    this.direction.set('all');
    this.minAmount.set('');
    this.maxAmount.set('');
    // Not after the pause of typing: the list would be read twice.
    this.amountRange.set(OPEN_AMOUNT_RANGE);
    this.pickPeriod('course');
  }

  protected onOpened(movement: StaffMovementRow | null): void {
    // A row without a challenge leaves the read in flight alone: it may be the one the panel asked.
    if (movement?.attemptId && !this.readStudents.has(movement.studentId)) {
      this.breakdownStudent.set(movement.studentId);
    }
  }

  /** Opens the side panel with every movement of the student of a row. */
  protected openHistory(movement: StaffMovementRow): void {
    this.historyStudent.set({
      id: movement.studentId,
      name: movement.student,
      studentNumber: movement.studentNumber,
    });
    // Their challenges name the rows of the panel: read them now, not when a row opens.
    if (!this.readStudents.has(movement.studentId)) {
      this.breakdownStudent.set(movement.studentId);
    }
  }

  protected closeHistory(): void {
    this.historyStudent.set(null);
  }

  protected reloadHistory(): void {
    this.history.reload();
    this.historySummary.reload();
    this.historySales.reload();
  }

  /**
   * Reads again what a pushed change may have moved. A read already in flight finishes first and
   * then reads once more (`reloadAfterWrite`), so a change that lands mid-read is never lost.
   */
  private reloadInBackground(): void {
    this.listQuiet.run(() => {
      for (const resource of this.listResources()) reloadAfterWrite(resource, this.injector);
    });
    if (this.historyStudent()) {
      this.historyQuiet.run(() => {
        for (const resource of this.historyResources()) reloadAfterWrite(resource, this.injector);
      });
    }
  }

  protected reloadSales(): void {
    this.sales.reload();
  }

  /**
   * Downloads every transaction the filters show, not only the page open, as a CSV file. When the
   * server pages the list, it reads every page of the period first (and the sales that name what
   * the purchases bought); otherwise the whole period is already read and the file has the same
   * rows as the list, cut where the list is.
   */
  protected exportCsv(): void {
    if (!this.canExport()) return;
    const query = this.baseQuery();
    if (!this.lastPage()?.paged || !query) {
      this.writeCsv(this.filtered(), this.salesByOrder(), this.chestOrders());
      return;
    }
    // What the list has at the click: its filters, and the sales of the period, already read for
    // every page. Changing a filter while the pages are read does not change the file.
    const types = this.types();
    const sales = this.salesByOrder();
    const chests = this.chestOrders();
    const salesFailed = !!this.sales.error();
    const salesCut = !!valueOr(this.sales, undefined)?.cut;
    this.exporting.set(true);
    this.economy
      .movements(query)
      .pipe(
        finalize(() => this.exporting.set(false)),
        takeUntilDestroyed(this.destroyRef),
      )
      .subscribe({
        next: read => {
          const transactions = joinStaffTransactions(toStaffMovements(read.content));
          this.writeCsv(applyTypes(transactions, types, chests), sales, chests);
          // The paged list shows none of these notices: without a word the file would differ.
          if (read.cut) {
            this.toast.warning(
              this.i18n.t('accounting.staffEconomy.export.cut', {
                count: String(transactions.length),
              }),
            );
          }
          if (salesFailed) this.toast.warning(this.i18n.t('accounting.staffEconomy.salesFailed'));
          else if (salesCut) this.toast.warning(this.i18n.t('accounting.staffEconomy.salesCut'));
        },
        error: (error: unknown) => {
          const kind = toAccountingLoadError(error).kind;
          this.toast.error(
            this.i18n.t(generalErrorMessageKey(kind) ?? 'accounting.staffEconomy.export.failed'),
          );
        },
      });
  }

  /** Writes the CSV of the transactions given, as the rows of the table show them. */
  private writeCsv(
    items: readonly FilteredMovement[],
    sales: ReadonlyMap<string, BackendSale>,
    chestOrders: ReadonlySet<string>,
  ): void {
    const rows = this.toRows(items, sales, chestOrders);
    const locale = this.i18n.locale();
    const data = rows.map<StaffExportRow>((row, index) => ({
      date: formatInstant(row.occurredAt, EXPORT_DATE_TIME, locale, ARGENTINA_TIME_ZONE),
      student: row.student,
      legajo: row.studentNumber ?? '',
      type: this.i18n.t(`accounting.staffEconomy.chip.${row.chip.label}`),
      movement: row.title,
      amount: coinsAmountOf(items[index]) ?? '',
      balance: coinsBalanceAfter(items[index].movement) ?? '',
    }));
    const columns: CsvColumn<StaffExportRow>[] = EXPORT_COLUMNS.map(key => ({
      key,
      header: this.i18n.t(`accounting.staffEconomy.export.col.${key}`),
    }));
    const filePrefix = this.i18n.t('accounting.staffEconomy.export.filenamePrefix');
    this.exporter.exportToCsv(data, `${filePrefix}-${argentinaDay(new Date())}`, columns);
  }

  protected openAdjust(preselected: readonly string[] = [], locked = false): void {
    // Every opening is a new adjustment: it starts empty and never reuses a past grant id.
    this.flow.reset();
    this.adjustMode.set('credit');
    this.adjustPreselected.set(preselected);
    this.adjustLocked.set(locked);
    this.adjustOpen.set(true);
  }

  /**
   * From the history of one student to the adjustment, for that student only: nobody else can be
   * picked. The history closes: one side panel at a time.
   */
  protected adjustHistoryStudent(): void {
    const student = this.historyStudent();
    if (!student) return;
    this.closeHistory();
    this.openAdjust([student.id], true);
  }

  protected closeAdjust(): void {
    if (this.flow.busy()) return;
    this.adjustOpen.set(false);
    this.flow.cancel();
  }

  /** The panel asks to send: confirm first, with the summary of what goes out. */
  protected askConfirm(draft: CoinAdjustmentDraft): void {
    this.flow.ask(draft);
  }

  protected cancelConfirm(): void {
    this.flow.cancel();
  }

  /** Sends the confirmed draft, with the grant id of the same draft when it is a retry. */
  protected confirmGrant(): void {
    const students = new Map(this.students().map(student => [student.userId, student]));
    this.flow.confirm(this.course() ?? '', {
      studentName: id => students.get(id)?.name ?? null,
      refreshPolicy: () => this.policy.reload(),
      done: () => this.adjustOpen.set(false),
      applied: () => {
        this.movements.reload();
        this.summary.reload();
        if (this.historyStudent()) this.reloadHistory();
      },
    });
  }

  /** The rows of some transactions, with who made them and what they are called. */
  private toRows(
    ledger: readonly FilteredMovement[],
    sales: ReadonlyMap<string, BackendSale>,
    chests: ReadonlySet<string>,
  ): StaffMovementRow[] {
    this.i18n.lang();
    const students = this.studentById();
    const people = this.personById();
    return ledger.map(({ movement, amounts }) => {
      const student = students.get(movement.studentId);
      const sale = sales.get(movement.orderRef?.toLowerCase() ?? '') ?? null;
      return {
        ...movement,
        student: student?.name ?? this.i18n.t('accounting.staffEconomy.unknownStudent'),
        studentNumber: student?.studentNumber ?? null,
        sale,
        requester: movement.requestedBy ? (people.get(movement.requestedBy) ?? null) : null,
        chip: chipOf(movement, chests),
        amounts,
        title: this.legsTitle(movement) ?? this.saleTitle(sale) ?? this.ownTitle(movement),
      };
    });
  }

  /**
   * Title of a joined transaction, from what it gave: "Escudo ×2" for the items, or the title of
   * the life it bought. Null when the movement moved one ledger only.
   */
  private legsTitle(movement: StaffMovement): string | null {
    // A challenge or a reversal keeps its own title: only a purchase is named after what it gave.
    if (!isOrderRef(movement.transactionRef)) return null;
    const legs = movement.legs ?? [];
    const items = legs.flatMap(leg =>
      leg.resource === 'items' && leg.itemName
        ? [
            this.i18n.t('accounting.staffEconomy.purchaseTitle', {
              item: leg.itemName,
              units: leg.amount ?? 1,
            }),
          ]
        : [],
    );
    if (items.length) return items.join(', ');
    const life = legs.find(leg => leg.resource === 'lives');
    return life ? this.ownTitle(life) : null;
  }

  /** Title of a direct purchase from what Mercado says it sold; null until it answers. */
  private saleTitle(sale: BackendSale | null): string | null {
    return sale?.itemName
      ? this.i18n.t('accounting.staffEconomy.purchaseTitle', {
          item: sale.itemName,
          units: sale.units,
        })
      : null;
  }

  private ownTitle(movement: StaffMovement): string {
    return this.i18n.t(movement.titleKey, { item: movement.itemName ?? '' });
  }
}
