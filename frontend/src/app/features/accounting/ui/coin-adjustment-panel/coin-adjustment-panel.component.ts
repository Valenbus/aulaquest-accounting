import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  inject,
  input,
  linkedSignal,
  model,
  output,
  signal,
} from '@angular/core';

import {
  GenericAvatar,
  GenericButton,
  GenericCallout,
  GenericCheckbox,
  GenericIcon,
  GenericIconButton,
  GenericInput,
  GenericSearchField,
  GenericSelect,
  GenericSkeleton,
  GenericTabs,
  GenericTextarea,
  type GenericSelectOption,
  type GenericTabItem,
} from '@2026-p4-fe/ui';

import { AppNumberPipe, RegionalFormatService } from '../../../../core/format';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { foldText } from '../../../../core/utils/fold-text';
import {
  MAX_COIN_GRANT_REASON,
  coinGrantRecipients,
  conceptsFor,
  modesOf,
  parseCoinAmount,
  recipientsProblem,
  type CoinAdjustmentDraft,
  type CoinAdjustmentMode,
  type CoinGrantFailure,
  type CoinGrantPolicy,
} from '../../data-access/coin-adjustment';
import type { StaffStudent } from '../../data-access/staff-economy';

/** A student the last adjustment left out, with the reason already as an i18n key. */
export interface SkippedStudent {
  id: string;
  name: string;
  reasonKey: string;
}

/**
 * Body of the "Ajuste de crédito" side panel: why, how much and who. Both tabs show the same
 * form; the policy of the cohort says which tabs, reasons, cap and ways of picking students
 * hold. The search filters the list without touching the selection, and the panel emits a
 * draft: the page confirms it and sends it. The host creates it on open, so every adjustment
 * starts from an empty form.
 */
@Component({
  selector: 'app-coin-adjustment-panel',
  imports: [
    AppNumberPipe,
    GenericAvatar,
    GenericButton,
    GenericCallout,
    GenericCheckbox,
    GenericIcon,
    GenericIconButton,
    GenericInput,
    GenericSearchField,
    GenericSelect,
    GenericSkeleton,
    GenericTabs,
    GenericTextarea,
    TPipe,
  ],
  templateUrl: './coin-adjustment-panel.component.html',
  styleUrl: './coin-adjustment-panel.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CoinAdjustmentPanelComponent {
  private readonly i18n = inject(I18nPort);
  private readonly format = inject(RegionalFormatService);

  /** What the person may do on the cohort. */
  readonly policy = input.required<CoinGrantPolicy>();
  /** Students of the course: the list to pick from. */
  readonly students = input.required<readonly StaffStudent[]>();
  readonly rosterLoading = input(false);
  readonly rosterFailed = input(false);
  /** An adjustment is in flight: nothing can be sent or changed until it answers. */
  readonly busy = input(false);
  /** Why the last adjustment failed; null when it did not. */
  readonly failure = input<CoinGrantFailure | null>(null);
  /** Students the last adjustment left out; empty when it reached everybody. */
  readonly skipped = input<readonly SkippedStudent[]>([]);

  /**
   * Tab of the adjustment the failure and the skipped belong to. They stay on that tab: the other
   * one is another movement and starts clean. Null shows them on any tab.
   */
  readonly resultMode = input<CoinAdjustmentMode | null>(null);

  /** Whether the result is of the tab open. */
  private readonly resultHere = computed(() => {
    const owner = this.resultMode();
    return owner === null || owner === this.mode();
  });
  protected readonly shownFailure = computed(() => (this.resultHere() ? this.failure() : null));
  protected readonly shownSkipped = computed(() => (this.resultHere() ? this.skipped() : []));
  /**
   * The failure notice of the tab. "Nobody could get it" never shows: the list of who was left out
   * and why says it, and the flow always hands that list with it.
   */
  protected readonly visibleFailure = computed(() => {
    const failure = this.shownFailure();
    return failure?.kind === 'noEligible' ? null : failure;
  });

  /** Whether the list of who was left out is open; each new answer starts it closed. */
  protected readonly skippedOpen = linkedSignal({ source: this.skipped, computation: () => false });
  /** Students already picked when the panel opens, e.g. the one whose history it came from. */
  readonly preselected = input<readonly string[]>([]);
  /**
   * The adjustment is for the preselected students and nobody else, e.g. the one whose history it
   * came from: the host passes only them as `students`, shown without a search or a checkbox.
   */
  readonly locked = input(false);

  readonly mode = model<CoinAdjustmentMode>('credit');

  readonly submitted = output<CoinAdjustmentDraft>();
  readonly cancelled = output<void>();
  readonly retryRoster = output<void>();

  protected readonly maxReason = MAX_COIN_GRANT_REASON;

  // --- Tabs ---

  protected readonly tabs = computed<GenericTabItem[]>(() => {
    this.i18n.lang();
    return modesOf(this.policy()).map(id => ({
      id,
      label: this.i18n.t(`accounting.coinAdjustment.tabs.${id}`),
    }));
  });

  // --- Reason ---

  /** Code of the chosen concept; empty until one is picked. */
  protected readonly conceptCode = signal('');
  protected readonly description = signal('');
  protected readonly descriptionTouched = signal(false);

  private readonly concepts = computed(() => conceptsFor(this.policy(), this.mode()));

  /** The labels come from the policy: they are what the student reads, never with an amount. */
  protected readonly conceptOptions = computed<GenericSelectOption[]>(() =>
    this.concepts().map(concept => ({ value: concept.code, label: concept.label })),
  );

  protected readonly concept = computed(
    () => this.concepts().find(concept => concept.code === this.conceptCode()) ?? null,
  );

  protected readonly needsDescription = computed(() => !!this.concept()?.requiresReason);

  // --- Amount ---

  protected readonly amountText = signal('');
  protected readonly amountTouched = signal(false);

  /**
   * Keeps whatever the person typed so invalid values (decimals, negative numbers, values over the
   * policy cap) display an inline error message instead of being reverted silently.
   */
  protected typeAmount(text: string): void {
    this.amountText.set(text);
  }
  protected readonly maxAmount = computed(() => this.policy().maxAmount);
  private readonly parsedAmount = computed(() =>
    parseCoinAmount(this.amountText(), this.maxAmount()),
  );
  private readonly amount = computed(() => {
    const parsed = this.parsedAmount();
    return 'value' in parsed ? parsed.value : null;
  });

  // --- Students ---

  protected readonly search = signal('');
  /** A search is on: the list shows its results and "select all" steps aside. */
  protected readonly searching = computed(() => !!foldText(this.search()));
  /**
   * Starts with the students the host picked (one, from their history); the person changes it,
   * unless the list is locked.
   */
  private readonly selected = linkedSignal<ReadonlySet<string>>(() => new Set(this.preselected()));

  protected readonly visible = computed(() => {
    const needle = foldText(this.search());
    if (!needle) return this.students();
    return this.students().filter(
      student =>
        foldText(student.name ?? '').includes(needle) ||
        foldText(student.studentNumber ?? '').includes(needle),
    );
  });

  /**
   * The selected students the adjustment can reach: once the list is read, only those in it. A
   * preselected student with no active account in the course (their history still lists them) is
   * never counted or sent, whatever the selection holds.
   */
  private readonly picked = computed<ReadonlySet<string>>(() => {
    const selected = this.selected();
    if (this.rosterLoading() || this.rosterFailed()) return selected;
    const ids = new Set(this.students().map(student => student.userId));
    return new Set([...selected].filter(id => ids.has(id)));
  });

  protected readonly selectedCount = computed(() => this.picked().size);

  protected readonly allSelected = computed(() => {
    const students = this.students();
    const selected = this.selected();
    return students.length > 0 && students.every(student => selected.has(student.userId));
  });

  protected isSelected(id: string): boolean {
    return this.selected().has(id);
  }

  protected toggle(id: string, checked: boolean): void {
    const next = new Set(this.selected());
    if (checked) next.add(id);
    else next.delete(id);
    this.selected.set(next);
  }

  /** Checks or unchecks every student of the course: it only shows without a search. */
  protected toggleAll(checked: boolean): void {
    this.selected.set(
      checked ? new Set(this.students().map(student => student.userId)) : new Set<string>(),
    );
  }

  // --- Validation ---

  /**
   * The send button stays disabled until the form is complete, and the footer says what is
   * missing: a field only complains about what was typed wrong, or what the backend pointed at.
   */
  private readonly serverFields = computed(() => {
    const failure = this.shownFailure();
    return failure?.kind === 'validation' ? failure.fields : [];
  });

  private readonly recipientsProblem = computed(() =>
    recipientsProblem(this.selectedCount(), this.policy()),
  );

  protected readonly studentsError = computed(() => {
    const problem = this.recipientsProblem();
    if (problem === 'targetNotAllowed') {
      return this.i18n.t(
        this.selectedCount() === 1
          ? 'accounting.coinAdjustment.students.singleNotAllowed'
          : 'accounting.coinAdjustment.students.selectedNotAllowed',
      );
    }
    if (problem === 'tooManyStudents') {
      const max = this.policy().maxStudents ?? 0;
      return this.i18n.t(
        max === 1
          ? 'accounting.coinAdjustment.students.tooManyOne'
          : 'accounting.coinAdjustment.students.tooMany',
        { max },
      );
    }
    return this.serverFields().includes('students')
      ? this.i18n.t('accounting.coinAdjustment.students.required')
      : '';
  });

  protected readonly conceptError = computed(() =>
    this.serverFields().includes('concept')
      ? this.i18n.t('accounting.coinAdjustment.reason.conceptInvalid')
      : '',
  );

  protected readonly amountError = computed(() => {
    const parsed = this.parsedAmount();
    if ('problem' in parsed) {
      if (parsed.problem === 'required') {
        if (this.amountTouched()) {
          return this.i18n.t('accounting.coinAdjustment.amount.errors.required');
        }
      } else {
        return this.i18n.t(`accounting.coinAdjustment.amount.errors.${parsed.problem}`, {
          max: this.money(this.maxAmount()),
        });
      }
    }
    return this.serverFields().includes('amount')
      ? this.i18n.t('accounting.coinAdjustment.amount.errors.server')
      : '';
  });

  protected readonly descriptionTooLong = computed(
    () => this.needsDescription() && this.description().length > this.maxReason,
  );

  protected readonly descriptionError = computed(() => {
    if (this.descriptionTooLong()) {
      return this.i18n.t('accounting.coinAdjustment.reason.descriptionTooLong', {
        max: this.maxReason,
      });
    }
    if (this.needsDescription() && this.descriptionTouched() && !this.description().trim()) {
      return this.i18n.t('accounting.coinAdjustment.reason.descriptionRequired');
    }
    return this.serverFields().includes('reason')
      ? this.i18n.t('accounting.coinAdjustment.reason.descriptionRequired')
      : '';
  });

  /**
   * Everything still missing to send, in the order of the form; empty when it is complete. It is
   * listed right above the send button, so the person knows what turns it on.
   */
  protected readonly missingKeys = computed(() => {
    const keys: string[] = [];
    if (!this.concept()) keys.push('concept');
    if (this.needsDescription()) {
      if (!this.description().trim()) keys.push('description');
      else if (this.description().length > this.maxReason) keys.push('descriptionTooLong');
    }
    if (this.amount() === null) keys.push('amount');
    // Locked, nobody can be picked: the list says why its student cannot get the adjustment.
    if (this.selectedCount() === 0 && !this.locked()) keys.push('students');
    return keys.map(key => `accounting.coinAdjustment.missing.${key}`);
  });

  /** Amount × selected students: the cap is per student, not on this total. */
  protected readonly total = computed(() => {
    const amount = this.amount();
    return amount === null ? null : amount * this.selectedCount();
  });

  protected readonly canSubmit = computed(
    () =>
      !this.busy() &&
      // Nobody is sent to until the list says who has an active account.
      !this.rosterLoading() &&
      !this.rosterFailed() &&
      this.selectedCount() > 0 &&
      !this.missingKeys().length &&
      !this.recipientsProblem(),
  );

  constructor() {
    // A student who left the list while the panel was open cannot be picked any longer. Only
    // once the list is read: while it loads, it is empty and would drop the preselected ones.
    effect(() => {
      if (this.rosterLoading() || this.rosterFailed()) return;
      const ids = new Set(this.students().map(student => student.userId));
      const selected = this.selected();
      if ([...selected].some(id => !ids.has(id))) {
        this.selected.set(new Set([...selected].filter(id => ids.has(id))));
      }
    });
    // A policy read again may turn the debit off: the panel goes back to crediting.
    effect(() => {
      if (!modesOf(this.policy()).includes(this.mode())) this.mode.set('credit');
    });
  }

  /** Each tab has its own reasons, so the chosen one goes away. */
  protected pickMode(id: string): void {
    const mode = modesOf(this.policy()).find(candidate => candidate === id);
    if (!mode || mode === this.mode()) return;
    this.mode.set(mode);
    this.conceptCode.set('');
    this.description.set('');
    this.descriptionTouched.set(false);
    this.amountTouched.set(false);
  }

  protected pickConcept(code: string): void {
    this.conceptCode.set(code);
    this.descriptionTouched.set(false);
  }

  protected submit(): void {
    const amount = this.amount();
    const concept = this.concept();
    if (!this.canSubmit() || amount === null || !concept || this.descriptionTooLong()) return;
    this.submitted.emit({
      mode: this.mode(),
      recipients: coinGrantRecipients(this.picked()),
      amount,
      concept,
      ...(concept.requiresReason ? { reason: this.description().trim() } : {}),
    });
  }

  private money(value: number): string {
    return this.format.number(value, '1.0-2');
  }
}
