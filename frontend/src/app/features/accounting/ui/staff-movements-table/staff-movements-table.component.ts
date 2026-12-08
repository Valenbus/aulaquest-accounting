import { NgTemplateOutlet } from '@angular/common';
import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  Injector,
  afterNextRender,
  computed,
  inject,
  input,
  linkedSignal,
  output,
  signal,
} from '@angular/core';

import {
  GenericAvatar,
  GenericBadge,
  GenericButtonStyle,
  GenericDataList,
  GenericDataValue,
  GenericIcon,
  GenericItemIcon,
  GenericTable,
  GenericTableCell,
  GenericTableRowDetail,
  type GenericDataItem,
  type GenericTableColumn,
  type GenericTableRow,
} from '@2026-p4-fe/ui';

import { formatInstant } from '../../../../core/format';
import { I18nPort, TPipe } from '../../../../core/i18n';
import {
  ARGENTINA_TIME_ZONE,
  coinsBalanceAfter,
  staffMovementParts,
  staffPartRank,
  type BackendSale,
  type StaffMovement,
} from '../../data-access/staff-economy';
import { MANUAL_GRANT_TYPES } from '../../data-access/without-ids';

/** A movement with what other services say about it: who, and what it is called. */
export interface StaffMovementRow extends StaffMovement {
  student: string;
  studentNumber: string | null;
  title: string;
  /** What a direct purchase bought, when Mercado answered. */
  sale: BackendSale | null;
  /** Name of who made a manual adjustment, when they take part in the course. */
  requester?: string | null;
  /** The parts the amount column shows; all of them when missing. The detail shows them all. */
  amounts?: readonly StaffMovement[];
}

/** Always this pattern, on a 24-hour clock: the handoff fixes it for this screen. */
const DATE_TIME = 'dd/MM/yyyy HH:mm';
/** The same pattern split in two, so the date cell takes two short lines instead of one long one. */
const DAY = 'dd/MM/yyyy';
const TIME = 'HH:mm';

/** A side of the amounts of a row: what came in, what went out, or both in one column. */
type AmountSide = 'in' | 'out' | 'all';

/**
 * How much the table shows, by its own width rather than the window's: on a desktop it shares the
 * page with the column of the cards, and the history of a student opens in a narrow drawer.
 * - `wide` (a desktop): every column, "Entrada" and "Salida" apart. Below `ROOMY_MIN` "Más info"
 *   keeps only its chevron on screen, and the stylesheet drops the avatar a little earlier.
 * - `medium` (a tablet): what came in and what went out share one "Monto" column.
 * - `narrow` (a phone): the day goes under the name of the student, and the balance into the
 *   detail; the movement and the amount keep their columns, so nothing scrolls sideways.
 */
type TableLayout = 'wide' | 'medium' | 'narrow';

/** Least width, in px, of the table that holds every column, the avatar and the text gone. */
const WIDE_MIN = 700;
/** Least width, in px, of the table that holds the medium layout without scrolling. */
const MEDIUM_MIN = 520;
/** Least width, in px, where "Más info" shows its text beside every column. */
const ROOMY_MIN = 1040;
/** Least width, in px, where the avatar fits beside the name with "Entrada" and "Salida" apart. */
const AVATAR_MIN = 820;
/** About what the column of the student takes: a list without it fits in that much less. */
const STUDENT_COLUMN = 140;

/** Roles a reversal can be asked by; another one leaves the field out. */
const REQUESTERS: ReadonlySet<string> = new Set(['PROFESSOR', 'ADMIN', 'GESTOR']);

/**
 * Movements of a course, read only: one row per movement, with its detail opening under it. No id
 * is ever shown, and a free text only in a reversal. The "Más info" button replaces the toggle of
 * the kit table so it sits on the right, like the list of movements of the student.
 */
@Component({
  selector: 'app-staff-movements-table',
  imports: [
    NgTemplateOutlet,
    GenericAvatar,
    GenericBadge,
    GenericButtonStyle,
    GenericDataList,
    GenericDataValue,
    GenericIcon,
    GenericItemIcon,
    GenericTable,
    GenericTableCell,
    GenericTableRowDetail,
    TPipe,
  ],
  templateUrl: './staff-movements-table.component.html',
  styleUrl: './staff-movements-table.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
  // The stylesheet decides with the same widths as the columns (`room`), never with a breakpoint of
  // its own: in the list of one student the room is wider than the box, by the student column.
  host: {
    '[class.narrow]': "layout() === 'narrow'",
    '[class.no-avatar]': '!avatarFits()',
  },
})
export class StaffMovementsTableComponent {
  private readonly i18n = inject(I18nPort);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private readonly injector = inject(Injector);

  readonly movements = input.required<readonly StaffMovementRow[]>();
  /** Challenge title by attempt id in lower case; a missing one leaves the field out. */
  readonly challengeTitles = input<ReadonlyMap<string, string>>(new Map());
  /**
   * False when every row is of one student, as in the list of a student: the column of the student
   * and the button to see all of their movements are left out.
   */
  readonly showStudent = input(true);
  /** Prefix of the ids of the rows, so two tables on one page never share an id. */
  readonly idPrefix = input('');

  /** The movement whose detail just opened, or null when it closed. */
  readonly opened = output<StaffMovementRow | null>();
  /** Asks for every movement of the student of a row, from the button of its detail. */
  readonly studentPicked = output<StaffMovementRow>();

  /** Width of the host in px; null until the browser measures it, and then the table shows it all. */
  private readonly width = signal<number | null>(null);

  /** The width the columns have: a list without the student column fits in that much less. */
  private readonly room = computed(() => {
    const width = this.width();
    return width === null ? null : width + (this.showStudent() ? 0 : STUDENT_COLUMN);
  });

  protected readonly layout = computed<TableLayout>(() => {
    const room = this.room();
    if (room === null || room >= WIDE_MIN) return 'wide';
    return room >= MEDIUM_MIN ? 'medium' : 'narrow';
  });

  /** True while "Más info" fits with its text beside every column. */
  protected readonly roomy = computed(() => {
    const room = this.room();
    return room === null || room >= ROOMY_MIN;
  });

  /** True while the avatar fits beside the name; below it the name keeps its room. */
  protected readonly avatarFits = computed(() => {
    const room = this.room();
    return room === null || room >= AVATAR_MIN;
  });

  /** Columns of the detail grid: fewer as the table narrows, so no value is squeezed. */
  protected readonly detailColumns = computed(() => {
    const layout = this.layout();
    if (layout === 'wide') return 4;
    return layout === 'medium' ? 3 : 2;
  });

  private readonly movementIds = computed(() =>
    this.movements()
      .map(movement => movement.id)
      .join(),
  );
  private readonly byId = computed(() => new Map(this.movements().map(m => [m.id, m])));
  /** The row of each movement, also of one joined under another (the life a reversal undid). */
  private readonly rowOf = computed(
    () =>
      new Map(
        this.movements().flatMap(row =>
          staffMovementParts(row).map(part => [part.id, row] as const),
        ),
      ),
  );

  /**
   * Key of the open row, as the kit keeps it. It closes when other movements arrive, not when the
   * same ones do: the page rebuilds them each time Mercado, the roster or the language answers.
   */
  protected readonly expanded = linkedSignal<string, string[]>({
    source: this.movementIds,
    computation: () => [],
  });
  protected readonly open = computed(() => this.byId().get(this.expanded()[0] ?? '') ?? null);

  protected readonly columns = computed<GenericTableColumn[]>(() => {
    this.i18n.lang();
    const header = (key: string): string => this.i18n.t(`accounting.staffEconomy.col.${key}`);
    const layout = this.layout();
    const amount: GenericTableColumn = { key: 'amount', header: header('amount'), align: 'right' };
    // The button of each row names itself: the column needs no title on screen.
    const more: GenericTableColumn = { key: 'more', header: '', align: 'right' };
    const movement: GenericTableColumn = { key: 'movement', header: header('movement') };
    if (layout === 'narrow') {
      // The day rides under the name; in the list of one student it keeps its own column.
      const who: GenericTableColumn = this.showStudent()
        ? { key: 'summary', header: header('student') }
        : { key: 'date', header: header('date') };
      return [who, movement, amount, more];
    }
    const sides: GenericTableColumn[] =
      layout === 'wide'
        ? [
            { key: 'in', header: header('in'), align: 'right' },
            { key: 'out', header: header('out'), align: 'right' },
          ]
        : [amount];
    return [
      { key: 'date', header: header('date') },
      ...(this.showStudent() ? [{ key: 'student', header: header('student') }] : []),
      movement,
      ...sides,
      { key: 'balance', header: header('balance'), align: 'right' },
      more,
    ];
  });

  constructor() {
    if (typeof ResizeObserver === 'undefined') return;
    const host = this.host.nativeElement;
    const observer = new ResizeObserver(() => this.width.set(host.clientWidth));
    observer.observe(host);
    inject(DestroyRef).onDestroy(() => observer.disconnect());
  }

  /** Only the keys: the cells read each movement by its key, so the same ones keep the same rows. */
  protected readonly rows = computed<GenericTableRow[]>(() => {
    const ids = this.movementIds();
    return ids ? ids.split(',').map(id => ({ id })) : [];
  });

  protected readonly fields = computed<GenericDataItem[]>(() => {
    const m = this.open();
    if (!m) return [];
    this.i18n.lang();
    const label = (key: string): string => this.i18n.t(`accounting.staffEconomy.detail.${key}`);
    const old = (key: string): string => this.i18n.t(`accounting.movements.detail.${key}`);
    const col = (key: string): string => this.i18n.t(`accounting.staffEconomy.col.${key}`);
    // The row cuts them to one line: here they read whole.
    const items: GenericDataItem[] = [{ label: col('detail'), value: m.title }];
    // What came in, what went out and the coins left, as the columns of the table say them. The
    // templates of the list draw them with their icons; the text is what a template stands for.
    const sideText = (side: 'in' | 'out'): string => {
      const parts = this.sideParts(m, side);
      return parts.length
        ? parts.map(part => `${this.signed(part.amount ?? 0)} ${this.unit(part)}`).join(' · ')
        : '—';
    };
    items.push(
      { key: 'in', label: col('in'), value: sideText('in') },
      { key: 'out', label: col('out'), value: sideText('out') },
      { key: 'balance', label: col('balance'), value: this.balanceOf(m) ?? '—' },
    );
    // What the transaction recorded without moving anything: a life given back at the maximum
    // is an entry of 0, and an unknown type has no amount. Neither side shows it, so it reads here.
    const still = this.stillParts(m);
    if (still.length) {
      items.push({
        key: 'still',
        label: label('unchanged'),
        value: still.map(part => `${part.amount ?? '—'} ${this.unit(part)}`).join(' · '),
      });
    }
    if (this.showStudent()) items.push({ label: col('student'), value: this.studentText(m) });
    const challenge = m.attemptId && this.challengeTitles().get(m.attemptId.toLowerCase());
    if (challenge) items.push({ label: label('challenge'), value: challenge });
    if (m.outcome) {
      items.push({ label: label('outcome'), value: label(m.outcome) });
    }
    // What the transaction bought, once each: a plain purchase reads its item once, whether Mercado
    // or the ledger of items names it. A chest reads the chest bought ("Cofre") and the item it
    // gave ("Ítem obtenido").
    const chest = m.chip.label === 'chest' || m.sale?.orderKind === 'CHEST';
    const acquired = new Set<string>();
    const addAcquired = (name: string | null | undefined, units: number, title: string): void => {
      const key = (name ?? '').trim().toLowerCase();
      if (key && acquired.has(key)) return;
      if (key) acquired.add(key);
      items.push({ label: title, value: `${name ?? old('itemFallback')} · ${this.units(units)}` });
    };
    if (m.sale) addAcquired(m.sale.itemName, m.sale.units, chest ? label('chest') : old('item'));
    for (const leg of m.legs ?? []) {
      if (leg.resource === 'items' && leg.movementType === 'ACQUIRED') {
        addAcquired(leg.itemName, leg.amount ?? 1, chest ? label('obtained') : old('item'));
      }
    }
    if (m.itemName && !acquired.has(m.itemName.trim().toLowerCase())) {
      items.push({ label: old('movedItem'), value: m.itemName });
    }
    for (const leg of m.legs ?? []) {
      // The charge a challenge spent or gave back.
      if (leg.resource === 'items' && leg.movementType !== 'ACQUIRED') {
        items.push({
          label: old('movedItem'),
          value: this.i18n.t(leg.titleKey, { item: leg.itemName ?? '' }),
        });
      }
    }
    if (m.charges) {
      items.push({
        label: label('charges'),
        value: this.i18n.t('accounting.staffEconomy.detail.chargesOf', {
          left: m.charges.left,
          max: m.charges.max,
        }),
      });
    }
    if (m.reason) items.push({ label: label('reason'), value: m.reason, wide: true });
    // Who asked a reversal, or made a manual adjustment: their name when they take part in the
    // course, else their role (an admin outside the cohort). Never their id.
    const role =
      m.requestedByRole && REQUESTERS.has(m.requestedByRole)
        ? label(`role.${m.requestedByRole}`)
        : null;
    const author = m.requester ?? role;
    if (author) {
      items.push({
        label: label(MANUAL_GRANT_TYPES.has(m.movementType) ? 'madeBy' : 'requestedBy'),
        value: author,
      });
    }
    // The lives left after a transaction that moved them; the coins left are the "Saldo" above.
    for (const part of staffMovementParts(m)) {
      if (part.after !== null && part.resource !== 'coins') {
        items.push({ label: label('livesAfter'), value: this.number(part.after) });
      }
    }
    items.push({ label: old('date'), value: this.when(m) });
    if (m.resource !== 'items') {
      items.push({
        label: old('status'),
        value: this.linkOf(m, 'reversedBy') ? old('reversed') : label('active'),
      });
    }
    // A text that takes the whole row (the reason) goes last: in the middle it would leave the
    // datum before it alone in its row, and the rest of that row empty.
    return [...items.filter(item => !item.wide), ...items.filter(item => item.wide)];
  });

  /** The row of a table row: the kit only carries flat rows, and this one has its key. */
  protected movement(row: GenericTableRow): StaffMovementRow | null {
    return this.byId().get(String(row['id'])) ?? null;
  }

  protected isOpen(id: string): boolean {
    return this.expanded()[0] === id;
  }

  protected toggle(movement: StaffMovementRow): void {
    const open = this.isOpen(movement.id) ? null : movement;
    this.expanded.set(open ? [open.id] : []);
    this.opened.emit(open);
  }

  /** Opens the other end of a reversal, which is on this page, and takes the focus to its row. */
  protected goTo(id: string): void {
    const target = this.rowOf().get(id);
    if (!target) return;
    this.expanded.set([target.id]);
    this.opened.emit(target);
    afterNextRender(
      () => {
        const button = this.host.nativeElement.querySelector<HTMLElement>(
          `[id="${this.idPrefix()}more-${target.id}"]`,
        );
        button?.scrollIntoView({ block: 'center' });
        button?.focus({ preventScroll: true });
      },
      { injector: this.injector },
    );
  }

  /**
   * The other end of a reversal of any part of the row: a joined row can be the reversal of a
   * whole challenge, or a purchase whose life was undone. Null when no part has one.
   */
  protected linkOf(movement: StaffMovementRow, kind: 'reversedBy' | 'reverts'): string | null {
    return staffMovementParts(movement).find(part => part[kind])?.[kind] ?? null;
  }

  /** True when the other end of a reversal is on this page, and in another row. */
  protected isLoaded(id: string, from: StaffMovementRow): boolean {
    const row = this.rowOf().get(id);
    return !!row && row !== from;
  }

  /** "Este movimiento se revirtió el …", without the day when the reversal is on another page. */
  protected linkedText(kind: 'reversed' | 'reverts', id: string): string {
    const other = this.rowOf().get(id);
    return other
      ? this.i18n.t(`accounting.staffEconomy.linked.${kind}At`, { date: this.when(other) })
      : this.i18n.t(`accounting.staffEconomy.linked.${kind}`);
  }

  protected when(movement: StaffMovementRow, pattern = DATE_TIME): string {
    return formatInstant(movement.occurredAt, pattern, this.i18n.locale(), ARGENTINA_TIME_ZONE);
  }

  protected day(movement: StaffMovementRow): string {
    return this.when(movement, DAY);
  }

  protected time(movement: StaffMovementRow): string {
    return this.when(movement, TIME);
  }

  /** Name and file number, the full text of a student cell that may be cut. */
  protected studentText(movement: StaffMovementRow): string {
    return movement.studentNumber
      ? `${movement.student} (${movement.studentNumber})`
      : movement.student;
  }

  /**
   * Coins of the student right after the transaction, formatted; null when it moved no coins. A
   * balance of 0 reads "0", so the template can tell it from null.
   */
  protected balanceOf(movement: StaffMovementRow): string | null {
    const balance = coinsBalanceAfter(movement);
    return balance === null ? null : this.number(balance);
  }

  protected signed(value: number): string {
    if (value === 0) return '0';
    return `${value > 0 ? '+' : '−'}${this.number(Math.abs(value))}`;
  }

  /**
   * What a row moved, one entry per ledger: the coins of a purchase and the item it gave. The row
   * shows what its filter picked; the detail shows everything.
   */
  protected parts(movement: StaffMovementRow, inline = false): readonly StaffMovement[] {
    const parts = inline && movement.amounts ? movement.amounts : staffMovementParts(movement);
    // The coins first, then the lives, then the items: the order that heads the row.
    return [...parts].sort((a, b) => staffPartRank(a) - staffPartRank(b));
  }

  /**
   * What came in (above 0), what went out (below 0), or both (`all`, the "Monto" column of the
   * narrower layouts), coins first.
   */
  protected sideParts(
    movement: StaffMovementRow,
    side: AmountSide,
    inline = false,
  ): readonly StaffMovement[] {
    return this.parts(movement, inline).filter(part => {
      const amount = part.amount ?? 0;
      if (side === 'all') return amount !== 0;
      return side === 'in' ? amount > 0 : amount < 0;
    });
  }

  /** The parts neither side shows: an amount of 0, or none at all (a type the front does not know). */
  protected stillParts(movement: StaffMovementRow): readonly StaffMovement[] {
    return this.parts(movement).filter(part => !part.amount);
  }

  /**
   * The amounts of one side of a row in two lines at most: what came in (above 0) or what went out
   * (below 0). The coins on top, everything else below; without coins the first amount takes the
   * top line. The row never grows past two lines, and a side that moved nothing has none.
   */
  protected lines(movement: StaffMovementRow, side: AmountSide): (readonly StaffMovement[])[] {
    const parts = this.sideParts(movement, side, true);
    if (!parts.length) return [];
    const coins = parts.filter(part => part.resource === 'coins');
    const top = coins.length ? coins : parts.slice(0, 1);
    const rest = parts.filter(part => !top.includes(part));
    return rest.length ? [top, rest] : [top];
  }

  protected unit(movement: StaffMovement): string {
    const one = Math.abs(movement.amount ?? 0) === 1;
    if (movement.item) {
      return this.i18n.t(
        `accounting.itemLedger.units.${movement.item.unit}${one ? 'One' : 'Other'}`,
      );
    }
    const name = movement.resource === 'lives' ? 'life' : 'coin';
    return this.i18n.t(`accounting.movements.units.${name}${one ? 'One' : 'Other'}`);
  }

  private number(value: number): string {
    return new Intl.NumberFormat(this.i18n.locale()).format(value);
  }

  private units(count: number): string {
    const unit = this.i18n.t(`accounting.itemLedger.units.unit${count === 1 ? 'One' : 'Other'}`);
    return `${this.number(count)} ${unit}`;
  }
}
