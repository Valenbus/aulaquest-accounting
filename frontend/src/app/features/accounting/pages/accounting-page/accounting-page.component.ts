import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  effect,
  inject,
  linkedSignal,
  signal,
  untracked,
  type WritableSignal,
  viewChild,
} from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { takeUntilDestroyed, toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';

import {
  GenericBadge,
  GenericButton,
  GenericButtonStyle,
  GenericEmptyState,
  GenericIcon,
  GenericItemIcon,
  GenericSectionCard,
  GenericSkeleton,
  GenericTitle,
} from '@2026-p4-fe/ui';

import { map } from 'rxjs';

import {
  AccountingApiService,
  MOVEMENTS_PAGE_SIZE,
} from '../../data-access/accounting-http/accounting-api.service';
import type { OwnMovementsQuery } from '../../data-access/accounting-http/accounting-api.service';
import {
  CUSTOM_PERIOD,
  customWindow,
  filterMovements,
  hasChallengeMovements,
  isMovementResourceFilter,
  isUnchanged,
  itemsToWalletMovements,
  joinWalletTransactions,
  mergeMovements,
  movementParts,
  netXp,
  isMovementScope,
  orderOrigins,
  periodMonths,
  periodStart,
  scopeMovements,
  toWalletMovements,
} from '../../data-access/accounting-movements';
import type {
  MovementDirection,
  MovementPeriod,
  MovementResourceFilter,
  MovementScope,
  WalletMovement,
} from '../../data-access/accounting-movements';
import type {
  BackendEquipSelectionItem,
  BackendHistoryPage,
  BackendOwnMovement,
} from '../../data-access/accounting-http/backend-accounting.dto';
import { MAX_PAGES_PER_READ } from '../../data-access/read-all-pages';
import { isBonusPart } from '../../data-access/movement-transactions';
import { oldestStart, splitLedgers, xpForPage } from '../../data-access/wallet-page';
import type { XpStretch } from '../../data-access/wallet-page';
import {
  equipmentRejectionKey,
  equipmentSaveErrorKey,
  toAccountingLoadError,
} from '../../data-access/accounting-error';
import type {
  AccountingLoadError,
  AccountingLoadErrorKind,
} from '../../data-access/accounting-error';
import type { CourseRef } from '../../data-access/accounting.models';
import { CourseAccountingService } from '../../data-access/course-accounting.service';
import { AccountingService } from '../../data-access/accounting.service';
import { RoadmapXpApiService } from '../../data-access/roadmap-http/roadmap-xp-api.service';
import type { BackendXpMovement } from '../../data-access/roadmap-http/roadmap-xp-api.service';
import { lastAccessedCourseId } from '../../../courses/data-access/course-access.util';
import { scrollContainerOf } from '../../../../core/utils/scroll-to-top';
import { toItemLedgerEntries, withItemOrigins } from '../../data-access/item-ledger';
import { MovementChallengeService, toChallengeTitles } from '../../data-access/movement-challenge';
import {
  EMPTY_ORDER_INDEX,
  MovementItemService,
  orderReadFailed,
  toMovementItem,
} from '../../data-access/movement-item';
import type { MarketOrderIndex } from '../../data-access/movement-item';
import { aiCreditsAvailable } from '../../data-access/ai-credits-balance';
import { shownDecimalText } from '../../data-access/shown-figure';
import { CourseAiCreditsService } from '../../../courses/data-access/course-ai-credits.service';
import { formatCreditDecimal } from '../../../../shared/ai-credits/data-access/ai-credit-format';
import { AccountingLoadErrorComponent } from '../../ui/accounting-load-error/accounting-load-error.component';
import { AccountingSkeletonComponent } from '../../ui/accounting-skeleton/accounting-skeleton.component';
import { EconomyInventoryComponent } from '../../ui/economy-inventory/economy-inventory.component';
import { isBagRow, type BagRow } from '../../data-access/equip-layout';
import { economyPath } from '../../../../core/layout/economy-nav/economy-nav.component';
import { EconomyStatsComponent } from '../../ui/economy-stats/economy-stats.component';
import { ITEM_LEDGER_ROWS } from '../../ui/item-ledger/item-ledger.component';
import { StudentWalletHeroComponent } from '../../ui/student-wallet-hero/student-wallet-hero.component';
import { WalletInventoryPanelComponent } from '../../ui/wallet-inventory-panel/wallet-inventory-panel.component';
import { WalletMovementsComponent } from '../../ui/wallet-movements/wallet-movements.component';
import { ResourceAmountComponent } from '../../ui/resource-amount/resource-amount.component';
import { BreadcrumbService } from '../../../../core/layout/breadcrumb/breadcrumb.service';
import { SystemSettingsService } from '../../../../core/config/system-settings';
import { RegionalFormatService } from '../../../../core/format';
import {
  PAGE_SIZE,
  PAGE_SIZE_STORAGE_PREFIX,
  persistedPageSize,
} from '../../../../core/pagination';
import { valueOr } from '../../../../core/http';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { LoggerService } from '../../../../core/logger/logger.service';
import { OrganizationScopedStorageService } from '../../../../core/organization/organization-scoped-storage.service';
import { safeReturnUrl } from '../../../../core/utils/safe-return-url';
import { BackLinkComponent } from '../../../../shared/ui/back-link/back-link.component';

/**
 * Course with the most coins, or `undefined` when none has any.
 * @param balances balances of the student's courses
 */
export function richestCourseId(
  balances: readonly { courseId: string; coins: number }[],
): string | undefined {
  let richest: { courseId: string; coins: number } | undefined;
  for (const course of balances) if (course.coins > (richest?.coins ?? 0)) richest = course;
  return richest?.courseId;
}

/**
 * XP movements requested in one page: the most Roadmap serves (it clamps a larger size). Its
 * history takes no time window, so the whole page is read and narrowed to the period here; when
 * the period holds more, `xpTruncatedAt` says so.
 */
const XP_PAGE_SIZE = 200;

/**
 * Transactions the wallet reads to show {@link RECENT_COUNT}: the ones that changed nothing are
 * left out of its card, so it reads some to spare.
 */
const RECENT_READ_SIZE = 20;

/** The coins a student pays in an auction: what the list of auctions asks for. */
const AUCTION_TYPES = ['AUCTION_WIN_DEBIT', 'AUCTION_LOSING_BID_DEBIT'] as const;

/**
 * Where the rows per page of the list are kept. Written out, because this page outlives its tabs
 * and the address it was built on may be the one of another tab.
 */
const LIST_SIZE_KEY = `${PAGE_SIZE_STORAGE_PREFIX}:/accounting/movements:${PAGE_SIZE.dense}`;

/** Ledger each resource of the filter asks Accounting for; the XP is Roadmap's. */
const LEDGER_OF: Readonly<Partial<Record<MovementResourceFilter, BackendOwnMovement['resource']>>> =
  { coins: 'COINS', lives: 'LIVES', items: 'ITEMS' };

/** What the full list shows at once, built from one settled read. */
interface ListView {
  rows: readonly WalletMovement[];
  /** Transactions the server counts when it pages; null when the list was read whole. */
  total: number | null;
  /** False until the first read settles: the skeleton shows. */
  ready: boolean;
}

const NO_LIST: ListView = { rows: [], total: null, ready: false };

/** Session storage entry of the last course seen on the page (see `selected`). */
const COURSE_STORAGE_FEATURE = 'accounting';
const COURSE_STORAGE_KEY = 'course';

/** Movements and auctions the wallet shows before "Ver más" leads to the full list. */
const RECENT_COUNT = 5;

/** Load failures logged as errors: the service failed or the front sent a bad request. */
const LOGGED_AS_ERROR: ReadonlySet<AccountingLoadErrorKind> = new Set([
  'unknown',
  'unavailable',
  'client-error',
]);

/** Set in this browser once the hint to the second row of the wallet was shown. */
const MORE_BELOW_SEEN_KEY = 'tpi-accounting-more-below-seen';

/** Whether this browser already showed the hint to the second row of the wallet. */
function moreBelowSeen(): boolean {
  try {
    return localStorage.getItem(MORE_BELOW_SEEN_KEY) === '1';
  } catch {
    return false;
  }
}

function markMoreBelowSeen(): void {
  try {
    localStorage.setItem(MORE_BELOW_SEEN_KEY, '1');
  } catch {
    /* storage blocked: the hint may show again on the next visit */
  }
}

/** Section of Economía a route of this page shows. */
type AccountingView = 'wallet' | 'movements' | 'inventory';

/** One read of the own movements; undefined while none has come. */
type MovementsRead = BackendHistoryPage<BackendOwnMovement> | undefined;

/**
 * A read of the movements that outlives its resource while the course stays the same: the new read
 * replaces it as soon as it comes, and changing course drops it. It is kept per course only, not
 * per period, although the reads ask for `periodQuery()`: after changing the period in the
 * movements, coming back to the wallet shows the rows of the former period for a moment, until the
 * new read replaces them.
 * @param courseId course on screen
 * @param read current value of the resource, undefined while it reads or when it is off
 */
function keptForCourse(
  courseId: () => string | undefined,
  read: () => MovementsRead,
): WritableSignal<MovementsRead> {
  return linkedSignal<{ courseId: string | undefined; read: MovementsRead }, MovementsRead>({
    source: () => ({ courseId: courseId(), read: read() }),
    computation: (current, previous) =>
      current.read ??
      (previous && previous.source.courseId === current.courseId ? previous.value : undefined),
  });
}

/**
 * Container page: economy of the current user. A course switcher drives the
 * lives / coins / XP strip, the wallet (latest movements and auctions + compact inventory),
 * the full list of movements and the full inventory with drag and drop. "Tienda" leads to
 * the market of the course.
 */
@Component({
  selector: 'app-accounting-page',
  imports: [
    BackLinkComponent,
    TPipe,
    NgTemplateOutlet,
    RouterLink,
    GenericBadge,
    GenericButton,
    GenericButtonStyle,
    GenericEmptyState,
    GenericIcon,
    GenericItemIcon,
    GenericSectionCard,
    AccountingLoadErrorComponent,
    AccountingSkeletonComponent,
    GenericSkeleton,
    GenericTitle,
    EconomyInventoryComponent,
    EconomyStatsComponent,
    StudentWalletHeroComponent,
    ResourceAmountComponent,
    WalletInventoryPanelComponent,
    WalletMovementsComponent,
  ],
  templateUrl: './accounting-page.component.html',
  styleUrl: './accounting-page.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AccountingPageComponent {
  private readonly data = inject(CourseAccountingService);
  /** Balances of every course, to open the one with coins when no course was used yet. */
  private readonly balances = inject(AccountingService).userAccounting;
  private readonly api = inject(AccountingApiService);
  private readonly movementItems = inject(MovementItemService);
  private readonly movementChallenges = inject(MovementChallengeService);
  private readonly roadmapXp = inject(RoadmapXpApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly i18n = inject(I18nPort);
  private readonly format = inject(RegionalFormatService);
  private readonly systemSettings = inject(SystemSettingsService);
  private readonly destroyRef = inject(DestroyRef);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly logger = inject(LoggerService);
  private readonly storage = inject(OrganizationScopedStorageService);

  protected readonly movementsPath = computed(() => economyPath(null, 'movements'));

  protected readonly walletPath = computed(() => economyPath(null, 'wallet'));

  /** Cohorts of the student in Course: the list of courses the page offers. */
  protected readonly cohorts = this.data.cohorts;

  /**
   * Section of the route: the wallet, the full list of movements or the inventory. One route
   * matches all three (`accountingViewMatcher`), so switching tabs keeps this page and its data.
   */
  protected readonly view = toSignal(
    this.route.paramMap.pipe(
      map((params): AccountingView => (params.get('view') as AccountingView | null) ?? 'wallet'),
    ),
    { initialValue: 'wallet' },
  );
  protected readonly isInventory = computed(() => this.view() === 'inventory');
  protected readonly isMovements = computed(() => this.view() === 'movements');
  /** The wallet itself, the only view with the summary strip. */
  private readonly isWallet = computed(() => this.view() === 'wallet');

  /** Movements the full list shows (`?scope=auctions` for the auctions only). */
  protected readonly scope = toSignal(
    this.route.queryParamMap.pipe(
      map((params): MovementScope => {
        const scope = params.get('scope');
        return isMovementScope(scope) ? scope : 'all';
      }),
    ),
    { initialValue: 'all' },
  );
  /** Resource the full list opens filtered by (`?resource=`), set by the stats shortcuts. */
  private readonly resourceParam = toSignal(
    this.route.queryParamMap.pipe(
      map((params): MovementResourceFilter => {
        const resource = params.get('resource');
        return isMovementResourceFilter(resource) ? resource : 'all';
      }),
    ),
    { initialValue: 'all' },
  );

  protected readonly section = computed(() => {
    switch (this.view()) {
      case 'inventory':
        return {
          label: this.label('accounting.page.inventory'),
          href: economyPath(null, 'inventory'),
        };
      case 'movements':
        return {
          label: this.label(
            this.scope() === 'auctions' ? 'accounting.page.auctions' : 'accounting.page.movements',
          ),
          href: this.movementsPath(),
        };
      default:
        return { label: this.label('accounting.page.wallet'), href: this.walletPath() };
    }
  });
  constructor() {
    // Billetera is a global section: the course is in the switcher, not in the trail.
    inject(BreadcrumbService).bindPageCrumbs(() => [{ label: this.section().label }]);
    // The screen never shows the request id: it goes to the logs, where support finds the case.
    // The effects run after construction, once the errors below are defined.
    effect(() => this.logLoadError('courses', this.coursesError()));
    effect(() => this.logLoadError('course', this.courseError()));
    // Coming back without `?course=` (the menu, a reload of the bare page) reopens this course.
    effect(() => {
      const courseId = this.activeCourseId();
      if (!courseId) return;
      this.rememberedCourse.set(courseId);
      this.storage.setSessionItem(COURSE_STORAGE_FEATURE, COURSE_STORAGE_KEY, courseId);
    });
    // The course pill of the topbar reads the course from the URL, so the address always names the
    // course the page shows, also when it was resolved from the last one seen.
    effect(() => {
      const courseId = this.activeCourseId();
      if (!courseId || courseId === this.courseParam()) return;
      void this.router.navigate([], {
        relativeTo: this.route,
        queryParams: { course: courseId },
        queryParamsHandling: 'merge',
        replaceUrl: true,
      });
    });

    // One page draws the three views, so the shell keeps the scroll of the view left behind
    // (e.g. "Ver más" at the bottom of the wallet): each new view starts at its top.
    let shownView: AccountingView | null = null;
    effect(() => {
      const view = this.view();
      const scroller = scrollContainerOf(this.host.nativeElement);
      if (shownView !== null && shownView !== view && typeof scroller.scrollTo === 'function') {
        scroller.scrollTo({ top: 0 });
      }
      shownView = view;
    });

    // The second row of the wallet is still below the screen until the top of its first card
    // comes in (a little over the bottom edge, where the hint sits). Once the student reaches it,
    // the hint is done for good.
    effect(onCleanup => {
      const row = this.lowerRow()?.nativeElement;
      if (!row || typeof IntersectionObserver === 'undefined') {
        this.lowerRowBelow.set(false);
        // Leaving the wallet after the hint was shown: it does not come back on the way back.
        this.moreBelowPending.set(!moreBelowSeen());
        return;
      }
      const observer = new IntersectionObserver(
        ([entry]) => {
          this.lowerRowBelow.set(!entry.isIntersecting && entry.boundingClientRect.top > 0);
          if (entry.isIntersecting) this.moreBelowPending.set(false);
        },
        { rootMargin: '0px 0px -64px 0px' },
      );
      observer.observe(row);
      onCleanup(() => observer.disconnect());
    });
    effect(() => {
      if (this.showMoreBelow()) markMoreBelowSeen();
    });
    // A reload can leave fewer pages than the one open: the list goes back to its last one.
    effect(() => {
      const read = valueOr(this.pageResource, undefined);
      if (!read || read.page < read.totalPages) return;
      const last = Math.max(read.totalPages - 1, 0);
      if (untracked(this.page) > last) this.page.set(last);
    });
  }

  /** First card of the second row of the wallet (the latest movements). */
  private readonly lowerRow = viewChild<string, ElementRef<HTMLElement>>('lowerRow', {
    read: ElementRef,
  });
  /** True while the second row of the wallet is below the screen. */
  private readonly lowerRowBelow = signal(false);
  /** False once the hint has done its job: shown in an earlier visit, or the row was reached. */
  private readonly moreBelowPending = signal(!moreBelowSeen());
  /** The hint to the second row: only on the first visit, until the student gets there. */
  protected readonly showMoreBelow = computed(
    () => this.moreBelowPending() && this.lowerRowBelow(),
  );

  /**
   * Ends the hint once the focus goes into the cards: whoever tabs through them reaches the second
   * row on their own, and the hint held at the bottom could cover what has the focus.
   */
  protected endMoreBelow(): void {
    this.moreBelowPending.set(false);
  }

  /** Scrolls to the second row of the wallet and moves the focus there, as the hint goes away. */
  protected showLowerRow(): void {
    const row = this.lowerRow()?.nativeElement;
    if (!row) return;
    const reduce =
      typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
    row.scrollIntoView({ behavior: reduce ? 'auto' : 'smooth', block: 'start' });
    row.focus({ preventScroll: true });
  }
  /**
   * Period of the full list. The wallet reads its latest movements and auctions from the same
   * query, so it goes back to three months whenever the tab changes; the page is kept across
   * tabs, and the period picked in Movimientos would otherwise narrow the wallet too.
   */
  protected readonly period = linkedSignal<AccountingView, MovementPeriod>({
    source: this.view,
    computation: () => '3',
  });
  /**
   * Days of the custom period (`yyyy-mm-dd`), only used while the period is `custom`. "To" starts
   * on today in the platform zone (SYS-02), the one the cap of `customWindow` and the days of the
   * list use, so only "from" is left to pick.
   */
  protected readonly rangeFrom = linkedSignal<AccountingView, string>({
    source: this.view,
    computation: () => '',
  });
  protected readonly rangeTo = linkedSignal<AccountingView, string>({
    source: this.view,
    // Untracked: the zone is read once, so a change of the settings keeps the day picked.
    computation: () => untracked(() => this.format.todayKey()),
  });
  /** The course lives in the URL (`?course=`) so wallet and inventory share it and links keep it. */
  private readonly courseParam = toSignal(
    this.route.queryParamMap.pipe(map(params => params.get('course'))),
    { initialValue: null },
  );
  /** Screen the backpack was opened from (`?returnTo=`): the challenge's entry question sends it. */
  private readonly returnParam = toSignal(
    this.route.queryParamMap.pipe(map(params => params.get('returnTo'))),
    { initialValue: null },
  );
  /**
   * Row of the challenge the backpack was opened from (`?row=`). The entry question sends it next
   * to `returnTo`, but it stands on its own: an address with only the row still places by it.
   */
  private readonly rowParam = toSignal(
    this.route.queryParamMap.pipe(map(params => params.get('row'))),
    { initialValue: null },
  );
  /**
   * The row of the challenge the student left: an item equipped here goes first to a row that
   * serves that challenge (`firstFreeSlot`). Only a row the backpack has, and only for the course
   * it was opened for, like the way back.
   */
  protected readonly preferredRow = computed((): BagRow | null => {
    const row = this.rowParam();
    const asked = this.courseParam();
    const sameCourse = !!asked && this.activeCourseId() === asked;
    return sameCourse && isBagRow(row) ? row : null;
  });
  /**
   * The way back to the challenge the student left to equip items, in the inventory only. The
   * address travels in the URL, so only an internal path is followed (`safeReturnUrl`).
   */
  protected readonly returnUrl = computed(() => {
    const asked = this.courseParam();
    const sameCourse = !!asked && this.activeCourseId() === asked;
    return sameCourse ? safeReturnUrl(this.returnParam()) : null;
  });

  /** Link of "Volver al desafío", shown in the inventory only. */
  protected readonly challengeLink = computed(() => {
    const url = this.isInventory() ? this.returnUrl() : null;
    return url ? this.router.parseUrl(url) : null;
  });

  /**
   * The challenge the student came from, as it travels between the views of the page (wallet,
   * movements, inventory), so a detour through the movements loses neither the way back nor the
   * row its items go to. Each goes on by itself: only an internal path, and only a row the
   * backpack has. Changing the course drops both (`onCourseChange`).
   */
  private returnQuery(): { returnTo?: string; row?: string } {
    const url = safeReturnUrl(this.returnParam());
    const row = this.rowParam();
    const asked = this.courseParam();
    const sameCourse = !!asked && this.activeCourseId() === asked;
    return {
      ...(sameCourse && url ? { returnTo: url } : {}),
      ...(sameCourse && isBagRow(row) ? { row } : {}),
    };
  }

  /**
   * Course last seen on this page in the tab, kept per organization and account. A signal, not a
   * one-time read: the menu link to the bare page reuses this component.
   */
  private readonly rememberedCourse = signal(
    this.storage.getSessionItem(COURSE_STORAGE_FEATURE, COURSE_STORAGE_KEY),
  );

  /**
   * The course named by the URL; without one (or if it disappeared), the course opened last (so
   * Billetera, opened from inside a course, shows that course), then the one last seen in the tab,
   * then the one with the most coins, and only then the first one. With several courses and none
   * of those, it waits for the balances (`choosingCourse`) instead of settling on the first one,
   * which the URL would then keep.
   */
  protected readonly selected = computed((): CourseRef | undefined => {
    const courses = this.data.courses();
    const preferred =
      courses.find(c => c.courseId === this.courseParam()) ??
      courses.find(c => c.courseId === lastAccessedCourseId()) ??
      courses.find(c => c.courseId === this.rememberedCourse());
    if (preferred || courses.length < 2) return preferred ?? courses[0];
    if (this.balances.isLoading()) return undefined;
    const richest = richestCourseId(valueOr(this.balances, undefined)?.courses ?? []);
    return courses.find(c => c.courseId === richest) ?? courses[0];
  });

  /** The page waits for the balances to pick the course (see `selected`). */
  protected readonly choosingCourse = computed(
    () => !this.selected() && this.data.courses().length > 0,
  );

  /**
   * The same in the global page when every course of the student is archived. A course that is
   * only not offered yet keeps "Sin cursos": its economy is not closed.
   */
  protected readonly allCoursesArchived = computed(() => {
    if (this.selected()) return false;
    const cohorts = valueOr(this.cohorts, undefined)?.content ?? [];
    return cohorts.length > 0 && cohorts.every(cohort => cohort.status === 'ARCHIVED');
  });

  /** A computed so the filter below only resets when the id changes, not on every refresh. */
  private readonly activeCourseId = computed(() => this.selected()?.courseId);

  /** Accounting of the picked course, read from Accounting and Roadmap. */
  protected readonly accounting = this.data.courseAccounting(() => this.activeCourseId());
  protected readonly course = this.accounting.value;

  /** True while the last equipment selection is being saved. */
  protected readonly savingEquipment = signal(false);
  /** Message key of the last save that did not go through; cleared when the course or tab changes. */
  protected readonly equipmentError = linkedSignal<
    { courseId: string | undefined; view: AccountingView },
    string | null
  >({
    source: () => ({ courseId: this.activeCourseId(), view: this.view() }),
    computation: () => null,
  });

  /**
   * The drawer with the movements of the items, opened from the header of the inventory. It closes
   * when the course or the view changes: one page draws the three views, so a drawer left open
   * would otherwise come back open when the student returns to the backpack.
   */
  protected readonly ledgerOpen = linkedSignal<
    { courseId: string | undefined; view: AccountingView },
    boolean
  >({
    source: () => ({ courseId: this.activeCourseId(), view: this.view() }),
    computation: () => false,
  });

  /** Why the list of courses could not be read, explained without the backend message. */
  protected readonly coursesError = computed(() => {
    const error = this.cohorts.error();
    return error ? toAccountingLoadError(error) : undefined;
  });
  /** Why the picked course could not be read: no account yet, forbidden or unavailable. */
  protected readonly courseError = computed(() => {
    // Course cohorts failures are already logged through `coursesError`; do not log them twice.
    const error = this.accounting.accountingError();
    return error ? toAccountingLoadError(error) : undefined;
  });

  /**
   * Narrowed by the stats shortcuts through `?resource=`; goes back to it (or "all") whenever the
   * course, the tab or the scope changes, however it changed. The page outlives its tabs, so a
   * resource picked in the full list would otherwise narrow the next list opened from the wallet
   * (the auctions, with "Vidas" still picked, would read as empty).
   */
  protected readonly resourceFilter = linkedSignal<
    {
      courseId: string | undefined;
      view: AccountingView;
      scope: MovementScope;
      resource: MovementResourceFilter;
    },
    MovementResourceFilter
  >({
    source: () => ({
      courseId: this.activeCourseId(),
      view: this.view(),
      scope: this.scope(),
      resource: this.resourceParam(),
    }),
    computation: ({ resource }) => resource,
  });

  /** Window of the custom range, or why it cannot be asked for yet; undefined for a fixed period. */
  private readonly customRange = computed(() => {
    const period = this.period();
    return period === CUSTOM_PERIOD
      ? customWindow(this.rangeFrom(), this.rangeTo(), this.systemSettings.settings().timeZone)
      : undefined;
  });
  /** Why the custom range is not asked for yet, for the list to explain it. */
  protected readonly rangeProblem = computed(() => {
    const range = this.customRange();
    return typeof range === 'string' ? range : undefined;
  });

  /** Window of the picked period; undefined while a custom range is incomplete or invalid. */
  private readonly movementsWindow = computed(() => {
    const period = this.period();
    if (period === CUSTOM_PERIOD) {
      const range = this.customRange();
      return typeof range === 'string' ? undefined : range;
    }
    return { from: periodStart(periodMonths(period)) };
  });

  /** Course and period every read of movements asks for. */
  private readonly periodQuery = computed(() => {
    const courseId = this.activeCourseId();
    const window = this.movementsWindow();
    return courseId && window ? { courseId, ...window } : undefined;
  });

  // --- Filters and page of the full list

  /** Direction and search of the full list; like the resource, they start over with each tab. */
  protected readonly direction = linkedSignal<AccountingView, MovementDirection>({
    source: this.view,
    computation: () => 'all',
  });
  protected readonly search = linkedSignal<AccountingView, string>({
    source: this.view,
    computation: () => '',
  });
  protected readonly pageSize = persistedPageSize(PAGE_SIZE.dense, LIST_SIZE_KEY);
  /**
   * Accounting cannot apply the filter, so the list is read whole: the search reads translated
   * titles and the XP is Roadmap's.
   */
  private readonly readsWhole = computed(
    () => this.search().trim() !== '' || this.resourceFilter() === 'xp',
  );
  private readonly pageKey = computed(() =>
    JSON.stringify([
      this.view(),
      this.listId(),
      this.resourceFilter(),
      this.direction(),
      this.readsWhole(),
      this.period(),
      this.rangeFrom(),
      this.rangeTo(),
      this.pageSize(),
    ]),
  );
  /** Zero-based page of transactions; back to the first one when a filter changes. */
  protected readonly page = linkedSignal<string, number>({
    source: this.pageKey,
    computation: () => 0,
  });

  /** What the full list asks Accounting, without the page. */
  private readonly listQuery = computed((): OwnMovementsQuery | undefined => {
    const period = this.periodQuery();
    if (!period || !this.isMovements()) return undefined;
    const ledger = LEDGER_OF[this.resourceFilter()];
    return {
      ...period,
      direction: this.direction(),
      ...(ledger ? { resources: [ledger] } : {}),
      ...(this.scope() === 'auctions' ? { types: AUCTION_TYPES } : {}),
    };
  });

  // --- Reads: each view asks for what it shows

  private readonly pageResource = this.api.myMovementsResource(() => {
    const query = this.listQuery();
    return query && !this.readsWhole()
      ? { ...query, page: this.page(), size: this.pageSize() }
      : undefined;
  });
  private readonly wholeResource = this.api.allMyMovementsResource(() =>
    this.readsWhole() ? this.listQuery() : undefined,
  );
  /**
   * XP that moved nothing in Accounting is listed by when it was recorded, so only in the list of
   * every movement: any other filter is about what Accounting moved.
   */
  private readonly listsXpAlone = computed(
    () =>
      this.scope() === 'all' &&
      this.direction() === 'all' &&
      (this.resourceFilter() === 'all' || this.resourceFilter() === 'xp'),
  );
  /** The transaction before the page open, which ends the stretch of time whose XP it lists. */
  private readonly beforeResource = this.api.myMovementsResource(() => {
    const query = this.listQuery();
    const page = this.page();
    return query && page > 0 && !this.readsWhole() && this.listsXpAlone() && this.hasXp()
      ? { ...query, page: page * this.pageSize() - 1, size: 1 }
      : undefined;
  });
  private readonly summaryResource = this.api.myEconomySummaryResource(() =>
    this.isMovements() && this.showsTotals() ? this.periodQuery() : undefined,
  );
  /** Latest transactions of coins and lives, for the wallet. */
  private readonly recentResource = this.api.myMovementsResource(() => {
    const period = this.periodQuery();
    return period && this.isWallet()
      ? { ...period, resources: ['COINS', 'LIVES'], page: 0, size: RECENT_READ_SIZE }
      : undefined;
  });
  /** Latest auctions, apart: the latest transactions may hold none. */
  private readonly auctionsResource = this.api.myMovementsResource(() => {
    const period = this.periodQuery();
    return period && this.isWallet()
      ? { ...period, types: AUCTION_TYPES, page: 0, size: RECENT_COUNT }
      : undefined;
  });
  /**
   * The last read of each card, kept for the course while it reads again (see `keptForCourse`).
   * Leaving the wallet (to the movements or the backpack) turns both reads off, so coming back
   * would blank the cards into skeletons for a moment; they keep what they showed and update in
   * place instead.
   */
  private readonly recentRead = keptForCourse(this.activeCourseId, () =>
    valueOr(this.recentResource, undefined),
  );
  private readonly auctionsRead = keptForCourse(this.activeCourseId, () =>
    valueOr(this.auctionsResource, undefined),
  );
  /**
   * Latest transactions with an item, whatever the period, for the drawer beside the equipment.
   * Each comes whole, so the coins that say where an item came from come with it.
   */
  protected readonly itemMovements = this.api.myMovementsResource(() => {
    const courseId = this.activeCourseId();
    return courseId && this.isInventory()
      ? { courseId, resources: ['ITEMS'], page: 0, size: ITEM_LEDGER_ROWS }
      : undefined;
  });

  /** Every row read for the view open, whichever read brought it. */
  private readonly readRows = computed(() =>
    splitLedgers(
      [
        this.pageResource,
        this.wholeResource,
        this.recentResource,
        this.auctionsResource,
        this.itemMovements,
      ].flatMap(resource => valueOr(resource, undefined)?.content ?? []),
    ),
  );

  /**
   * The own orders of the course, from Mercado: Accounting pays a chest and a pack of AI credits
   * as a purchase, so only Mercado tells them apart. Without it they read as purchases.
   */
  private readonly marketOrdersResource = this.movementItems.marketOrdersResource(() =>
    this.hasDirectPurchases() ? this.activeCourseId() : undefined,
  );

  /**
   * Only a direct purchase can be a chest: without one, Mercado is not asked. Once seen it stays
   * true for the course, or every page without a purchase would read all the orders again.
   */
  private readonly hasDirectPurchases = linkedSignal<
    { courseId: string | undefined; seen: boolean },
    boolean
  >({
    source: () => {
      const { coins, items } = this.readRows();
      return {
        courseId: this.activeCourseId(),
        seen:
          coins.some(entry => entry.movementType === 'DIRECT_PURCHASE_DEBIT') ||
          items.some(entry => entry.movementType === 'ACQUIRED'),
      };
    },
    computation: ({ courseId, seen }, previous) =>
      seen || (previous?.source.courseId === courseId && !!previous?.value),
  });
  private readonly marketOrders = computed(
    (): MarketOrderIndex => valueOr(this.marketOrdersResource, undefined) ?? EMPTY_ORDER_INDEX,
  );
  private readonly chestOrders = computed(() => this.marketOrders().chests);
  private readonly aiCreditOrders = computed(() => this.marketOrders().aiCredits);

  /**
   * The student's AI credits, from LLM, read only for the wallet: they are LLM's, not Accounting's,
   * like the XP is Roadmap's. Only the V1 summary, the same read as "Mis créditos de IA", so both
   * figures match (tpi-llm#531). The read is quiet and a failure only leaves the credits out.
   */
  private readonly aiCreditsSummary = inject(CourseAiCreditsService).myCreditsResource(() =>
    this.isWallet() ? this.activeCourseId() : undefined,
  );
  /**
   * Credits the student can use now, as the cell shows them (past the cap they read "999.999+"),
   * or null when LLM gives no figure to trust. The cap reads the text, never a number.
   */
  protected readonly aiCredits = computed(() => {
    const available = aiCreditsAvailable(valueOr(this.aiCreditsSummary, undefined));
    const locale = this.i18n.locale();
    return available === null
      ? null
      : shownDecimalText(available, text => formatCreditDecimal(text, locale));
  });
  /** "Mis créditos de IA" of the course on screen, where LLM explains the figure. */
  protected readonly aiCreditsLink = computed(() => {
    const courseId = this.activeCourseId();
    return courseId ? ['/courses', courseId, 'my-ai-credits'] : null;
  });

  /**
   * The own XP movements, from Roadmap. Its history takes no period, so the whole page is read
   * once per course and narrowed here. A failure leaves the XP out of the list instead of breaking
   * it: the two ledgers are Accounting's.
   */
  private readonly xpResource = this.roadmapXp.myXpHistoryResource(() => {
    const courseId = this.activeCourseId();
    return courseId ? { courseId, size: XP_PAGE_SIZE } : undefined;
  });

  /** XP movements of the period: Roadmap cannot narrow them, so the window is applied here. */
  private readonly xpMovements = computed((): readonly BackendXpMovement[] => {
    const window = this.movementsWindow();
    // `valueOr`, not `value()`: a failed read would throw here and take the ledgers down with it.
    const rows = valueOr(this.xpResource, undefined)?.data ?? [];
    if (!window) {
      return [];
    }
    // A fixed period is open-ended ("from" alone); only a custom range closes it with a "to".
    const from = Date.parse(window.from);
    const to = 'to' in window ? Date.parse(window.to) : undefined;
    return rows.filter(entry => {
      const at = Date.parse(entry.recordedAt);
      return !Number.isNaN(at) && at >= from && (to === undefined || at < to);
    });
  });

  /** There is XP to place among the pages of Accounting. */
  private readonly hasXp = computed(() => this.xpMovements().length > 0);

  /**
   * Whether the titles of the challenges are needed. It is decided once the movements and the XP
   * history answered, and it stays true once it was: they clear while they read again (another
   * page, course or period), and a flip to false would restart the read of the attempts and
   * cancel the one in flight. The attempts are the student's own, not of a course, so one read per visit to
   * the page serves every course and period.
   */
  private readonly needsChallengeTitles = linkedSignal<boolean, boolean>({
    source: () =>
      !this.listReading() &&
      !this.movementsLoading() &&
      !this.xpResource.isLoading() &&
      hasChallengeMovements(this.readRows().coins, this.readRows().lives, this.xpMovements()),
    computation: (needed, previous) => needed || (previous?.value ?? false),
  });

  /**
   * The own attempts of Motor, read only when a challenge movement was seen: the ledgers and the
   * XP history keep the attempt id and no name. Its failure answers an empty page, so the
   * movements keep the name of their kind.
   */
  private readonly attemptsResource = this.movementChallenges.attemptsResource(() =>
    this.needsChallengeTitles(),
  );
  private readonly challengeTitles = computed(() =>
    toChallengeTitles(this.attemptsResource.value()?.content ?? []),
  );

  /** Rows of some transactions and their XP, one per transaction. */
  private walletRows(
    read: readonly BackendOwnMovement[],
    xp: readonly BackendXpMovement[],
    withItems = true,
  ): WalletMovement[] {
    const translate = (key: string, params?: Record<string, string>): string =>
      this.label(key, params);
    const { coins, lives, items } = splitLedgers(read);
    const ledger = withItemOrigins(
      toItemLedgerEntries(withItems ? items : []),
      orderOrigins(coins, this.chestOrders()),
    );
    return joinWalletTransactions(
      mergeMovements(
        toWalletMovements(coins, lives, translate, this.challengeTitles(), xp),
        itemsToWalletMovements(ledger, translate),
      ),
      translate,
      this.chestOrders(),
      this.aiCreditOrders(),
    );
  }

  /**
   * Latest item transactions shown under the backpack, as the full list filtered by items shows
   * them: each comes whole from Accounting, with its XP. The drawer has no period, so the XP is
   * looked up in all that Roadmap served.
   */
  protected readonly inventoryItemMovements = computed(() => {
    const read = valueOr(this.itemMovements, undefined)?.content ?? [];
    const history = valueOr(this.xpResource, undefined)?.data ?? [];
    return filterMovements(this.walletRows(read, xpForPage(read, history, null)), 'items', '');
  });

  /** Latest movements of the wallet, newest first; a life purchase is one of them, not two. */
  protected readonly recentMovements = computed(() => {
    const read = this.recentRead();
    if (!read) return [];
    const xp = xpForPage(read.content, this.xpMovements(), {
      from: read.totalPages > 1 ? oldestStart(read.content) : undefined,
    });
    // The items have their own card and the full list.
    return (
      this.walletRows(read.content, xp, false)
        // A transaction that changed nothing (a grade correction worth 0) is noise here; the full list keeps it.
        .filter(movement => !isUnchanged(movement))
        .slice(0, RECENT_COUNT)
    );
  });
  /** Latest auctions paid, newest first. */
  protected readonly recentAuctions = computed(() => {
    const { coins } = splitLedgers(this.auctionsRead()?.content ?? []);
    const movements = toWalletMovements(coins, [], (key, params) => this.label(key, params));
    return scopeMovements(movements, 'auctions').slice(0, RECENT_COUNT);
  });

  /** The stretch of time whose XP alone the page open lists; null when it lists none. */
  private readonly xpStretch = computed((): XpStretch | null => {
    if (!this.listsXpAlone()) return null;
    if (this.readsWhole()) return {};
    const read = valueOr(this.pageResource, undefined);
    if (!read) return null;
    const from = read.page + 1 < read.totalPages ? oldestStart(read.content) : undefined;
    if (read.page === 0) return { from };
    const before = valueOr(this.beforeResource, undefined)?.content;
    const to = before ? oldestStart(before) : undefined;
    // Without the end of the stretch the XP of the newer pages would show here again.
    return to === undefined ? null : { from, to, before };
  });

  /** The full list of the read on screen: a page of the server, or the period read whole. */
  private readonly list = computed((): ListView => {
    const whole = this.readsWhole();
    const read = valueOr(whole ? this.wholeResource : this.pageResource, undefined);
    if (!read) return NO_LIST;
    // The auctions are coins alone: no XP is part of one.
    const xp =
      this.scope() === 'auctions'
        ? []
        : xpForPage(read.content, this.xpMovements(), this.xpStretch());
    return {
      rows: this.walletRows(read.content, xp),
      total: whole ? null : read.totalElements,
      ready: true,
    };
  });

  /** A read of the full list is on its way. */
  private readonly listReading = computed(
    () =>
      this.pageResource.isLoading() ||
      this.wholeResource.isLoading() ||
      this.beforeResource.isLoading(),
  );
  /** Which list the full list is (course and scope): another one starts on its first page. */
  protected readonly listId = computed(() => `${this.activeCourseId() ?? ''}:${this.scope()}`);
  /**
   * What the full list shows: while another page or filter is read it keeps what it has, so the
   * pager keeps the focus and no row mixes two reads. Another list starts over.
   */
  protected readonly listView = linkedSignal<
    { next: ListView; loading: boolean; id: string },
    ListView
  >({
    source: () => ({ next: this.list(), loading: this.listReading(), id: this.listId() }),
    computation: ({ next, loading, id }, previous) => {
      if (!loading) return next;
      return previous?.source.id === id ? previous.value : NO_LIST;
    },
  });
  /** The XP is not waited for: it loads beside the list, which grows when it lands. */
  protected readonly listLoading = computed(() => this.listReading() && !this.listView().ready);
  protected readonly listRefreshing = computed(() => this.listReading() && this.listView().ready);
  /** The page for the pager, which follows the one asked for at once; null for a list read whole. */
  protected readonly serverPage = computed(() => {
    const { total } = this.listView();
    return total === null ? null : { index: this.page(), total };
  });
  /** Only Accounting can break the list: Roadmap owns the XP and the list works without it. */
  protected readonly listError = computed(
    () => !!this.pageResource.error() || !!this.wholeResource.error(),
  );

  /**
   * The transaction before the page could not be read: the page stands, but the XP that moved
   * nothing in Accounting cannot be placed on it, so a notice says it apart from `listError`.
   */
  protected readonly xpPlacementError = computed(() => !!this.beforeResource.error());

  /** The totals are of every movement of the period, so the list of auctions has none. */
  protected readonly showsTotals = computed(() => this.scope() === 'all');
  protected readonly totals = computed(() => valueOr(this.summaryResource, undefined) ?? null);
  protected readonly totalsError = computed(() => !!this.summaryResource.error());
  protected readonly xpNet = computed(() => netXp(this.xpMovements()));

  /** Transactions read when a list read whole was cut at the cap. */
  protected readonly truncatedAt = computed(() => {
    const read = valueOr(this.wholeResource, undefined);
    return read && read.totalPages > MAX_PAGES_PER_READ
      ? MAX_PAGES_PER_READ * MOVEMENTS_PAGE_SIZE
      : null;
  });
  /** XP rows read when Roadmap has more inside the period than the page it serves. */
  protected readonly xpTruncatedAt = computed(() => {
    const xp = valueOr(this.xpResource, undefined);
    const window = this.movementsWindow();
    if (!xp || !window || !this.showsTotals() || xp.pagination.totalItems <= xp.data.length) {
      return null;
    }
    // Newest first: older than the period at the end, so the period is complete.
    const oldest = xp.data.at(-1);
    return oldest && Date.parse(oldest.recordedAt) < Date.parse(window.from)
      ? null
      : xp.data.length;
  });

  /**
   * The two cards of the wallet wait for each other, only the first time: with an earlier read of
   * the course they keep it on screen while the new one comes.
   */
  protected readonly movementsLoading = computed(
    () =>
      (this.recentResource.isLoading() && !this.recentRead()) ||
      (this.auctionsResource.isLoading() && !this.auctionsRead()),
  );
  protected readonly movementsError = computed(
    () => !!this.recentResource.error() || !!this.auctionsResource.error(),
  );

  /**
   * Logs a failed read with what support needs to find it in the Accounting logs. Only the
   * failures nobody expects are errors, the level production emits; the states the page explains
   * to the student (no account yet, expired session...) are warnings, so they do not flood it.
   */
  private logLoadError(read: 'courses' | 'course', error: AccountingLoadError | undefined): void {
    if (error) {
      const level = LOGGED_AS_ERROR.has(error.kind) ? 'error' : 'warn';
      this.logger[level](`[Accounting] The ${read} could not be loaded`, error);
    }
  }
  /** Movement whose detail is open in the full list. */
  private readonly openMovement = signal<WalletMovement | null>(null);
  /**
   * Mercado order of the open purchase, read when it opens. Not when the row already carries the
   * item it bought: the item ledger said it, and Mercado would only repeat it.
   */
  private readonly openOrder = this.movementItems.orderResource(() => {
    const movement = this.openMovement();
    return movement?.legs?.some(leg => leg.item) ? undefined : (movement?.orderId ?? undefined);
  });
  /** Item the open purchase bought; null while it loads, or when Mercado does not find it. */
  protected readonly openItem = computed(() => {
    const order = this.openOrder.hasValue() ? this.openOrder.value() : undefined;
    return order ? toMovementItem(order) : null;
  });
  protected readonly openItemLoading = computed(() => this.openOrder.isLoading());
  /** The order of the open purchase could not be read, so its detail says it. */
  protected readonly openItemFailed = computed(() => orderReadFailed(this.openOrder.error()));

  protected onMovementOpened(movement: WalletMovement | null): void {
    this.openMovement.set(movement);
  }

  /** Translation that follows the active language. */
  private label(key: string, params?: Record<string, string>): string {
    this.i18n.lang();
    return this.i18n.t(key, params);
  }

  /** Query params of the full list of movements, keeping the course. */
  protected movementsParams(scope: MovementScope): Record<string, string> {
    const courseId = this.activeCourseId();
    return {
      ...(courseId ? { course: courseId } : {}),
      ...(scope === 'auctions' ? { scope } : {}),
      ...this.returnQuery(),
    };
  }

  /** Query params of the movements of coins, opened from the card of the balance. */
  protected coinsMovementsParams(): Record<string, string> {
    return { ...this.movementsParams('all'), resource: 'coins' };
  }

  /** Second line of a movement of the wallet: when it happened (the title already names its kind). */
  protected movementMeta(movement: WalletMovement): string {
    return this.format.dateTime(movement.occurredAt);
  }

  /** What a row moved, one entry per resource: the XP, coins and life of a challenge. */
  protected parts(movement: WalletMovement): readonly WalletMovement[] {
    return movementParts(movement);
  }

  /** True when the part is a daily goal or streak bonus: it carries a visible "Bono" tag. */
  protected isBonus(movement: WalletMovement): boolean {
    return isBonusPart(movement.kind);
  }

  /** Unit written after the amount of a movement, in singular or plural. */
  protected movementUnit(movement: WalletMovement): string {
    const one = Math.abs(movement.amount) === 1;
    // A bonus says so to a screen reader too: "monedas de bono", "XP de bono".
    if (this.isBonus(movement)) {
      return movement.resource === 'xp'
        ? this.label('accounting.movements.units.xpBonus')
        : this.label(`accounting.movements.units.${one ? 'coinBonusOne' : 'coinBonusOther'}`);
    }
    // XP is XP, one or many; the other two have a singular and a plural.
    if (movement.resource === 'xp') {
      return this.label('accounting.movements.units.xp');
    }
    const unit = movement.resource === 'lives' ? 'life' : 'coin';
    return this.label(`accounting.movements.units.${unit}${one ? 'One' : 'Other'}`);
  }

  protected goToInventory(): void {
    const courseId = this.activeCourseId();
    void this.router.navigate([economyPath(null, 'inventory')], {
      queryParams: {
        ...(courseId ? { course: courseId } : {}),
        ...this.returnQuery(),
      },
    });
  }

  protected goToMarket(): void {
    const courseId = this.activeCourseId();
    if (courseId) {
      void this.router.navigate(['/courses', courseId, 'market']);
    }
  }

  protected reloadCourse(): void {
    this.accounting.reload();
  }

  /**
   * Saves the whole equipment selection of the backpack, each instance with its row. The answer
   * says which instances are equipped now and in which row, so only the items change state,
   * through their signals: rejected ones go back to their group. A failed save asks for the inventory again, keeping the page on screen.
   */
  protected saveEquipment(items: BackendEquipSelectionItem[]): void {
    const courseId = this.activeCourseId();
    if (!courseId) return;
    this.savingEquipment.set(true);
    this.equipmentError.set(null);
    this.api
      .replaceMyEquipment(courseId, items)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: result => {
          this.savingEquipment.set(false);
          if (result.rejected.length > 0) {
            this.equipmentError.set(equipmentRejectionKey(result.rejected));
          }
          this.accounting.applyEquipped(result.items);
          // A rejected unit means this screen was behind: a challenge may have spent it.
          if (result.rejected.length > 0) this.accounting.reloadItems();
        },
        error: (error: unknown) => {
          this.savingEquipment.set(false);
          this.equipmentError.set(equipmentSaveErrorKey(error));
          this.accounting.reloadItems();
        },
      });
  }

  /** Shortcut of the stats strip of the wallet: opens the full list filtered by the resource. */
  protected filterBy(resource: MovementResourceFilter): void {
    void this.router.navigate([this.movementsPath()], {
      queryParams: {
        ...this.movementsParams('all'),
        ...(resource === 'all' ? {} : { resource }),
      },
    });
  }

  /** Reads again the two cards of the wallet. */
  protected reloadMovements(): void {
    this.recentResource.reload();
    this.auctionsResource.reload();
  }

  /** Reads again the full list. */
  protected reloadList(): void {
    this.pageResource.reload();
    this.wholeResource.reload();
    this.beforeResource.reload();
  }

  /** Reads again only the transaction before the page: the rows shown are good. */
  protected reloadXpPlacement(): void {
    this.beforeResource.reload();
  }

  protected reloadTotals(): void {
    this.summaryResource.reload();
  }
}
