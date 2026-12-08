import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { RegionalFormatService } from '../../../core/format';
import { I18nPort } from '../../../core/i18n';
import { ToastService } from '../../../core/services/toast.service';
import {
  draftFingerprint,
  explainNoEligible,
  keepsGrantId,
  needsFreshPolicy,
  skipReasonKey,
  toCoinGrantFailure,
  toCoinGrantRequest,
  type CoinAdjustmentDraft,
  type CoinAdjustmentMode,
  type CoinGrantFailure,
  type CoinGrantResponse,
} from './coin-adjustment';
import { StaffEconomyService } from './staff-economy.service';

/** A student an adjustment left out, with the reason already as an i18n key. */
export interface GrantSkippedStudent {
  id: string;
  name: string;
  reasonKey: string;
}

/** What the host of the flow does around a grant: the names, a fresh policy, closing, reloading. */
export interface CoinGrantFlowHooks {
  /** Name of a student, to say who was left out. */
  studentName(id: string): string | null;
  /** The policy changed under the panel: the host reads it again. */
  refreshPolicy(): void;
  /** Every student got it: the host closes the panel. */
  done(): void;
  /** The ledger changed: the host reads what it shows again. */
  applied(): void;
}

/**
 * Confirming and sending a manual coin adjustment, shared by every screen that offers the panel.
 * The grant id of a draft is kept while the same draft is retried (a timeout, a 503, a second
 * click), so Accounting never applies it twice; another draft gets a new one. Provide it in the
 * component that hosts the panel: its state lives as long as that screen.
 */
@Injectable()
export class CoinGrantFlow {
  private readonly economy = inject(StaffEconomyService);
  private readonly i18n = inject(I18nPort);
  private readonly format = inject(RegionalFormatService);
  private readonly toast = inject(ToastService);
  private readonly destroyRef = inject(DestroyRef);

  private grant: { id: string; fingerprint: string } | null = null;
  /** Counts the sends: a late detail of an earlier one is dropped. */
  private sends = 0;

  readonly pending = signal<CoinAdjustmentDraft | null>(null);
  readonly busy = signal(false);
  readonly failure = signal<CoinGrantFailure | null>(null);
  readonly skipped = signal<readonly GrantSkippedStudent[]>([]);
  /** Tab of the draft the failure and the skipped belong to: the other tab does not show them. */
  readonly resultMode = signal<CoinAdjustmentMode | null>(null);

  readonly confirmMode = computed(() => this.pending()?.mode ?? 'credit');

  readonly confirmMessage = computed(() => {
    this.i18n.lang();
    const draft = this.pending();
    if (!draft) return '';
    const count = draft.recipients.studentIds.length;
    return this.i18n.t(`accounting.coinAdjustment.confirm.message.${draft.mode}`, {
      coins: this.coinsLabel(draft.amount),
      students: this.studentsLabel(count),
      amount: this.money(draft.amount),
      count,
      total: this.money(draft.amount * count),
      // "Otro motivo" reads as what was written: that is what the student gets.
      reason: draft.concept.requiresReason ? (draft.reason ?? '') : draft.concept.label,
    });
  });

  /** A new adjustment: nothing of the last one stays, not even its grant id. */
  reset(): void {
    this.grant = null;
    this.pending.set(null);
    this.failure.set(null);
    this.skipped.set([]);
    this.resultMode.set(null);
  }

  ask(draft: CoinAdjustmentDraft): void {
    if (!this.busy()) this.pending.set(draft);
  }

  cancel(): void {
    this.pending.set(null);
  }

  /** Sends the draft waiting for confirmation, to the course it belongs to. */
  confirm(courseId: string, hooks: CoinGrantFlowHooks): void {
    const draft = this.pending();
    this.pending.set(null);
    if (!draft || !courseId || this.busy()) return;

    const fingerprint = draftFingerprint(courseId, draft);
    if (this.grant?.fingerprint !== fingerprint) {
      this.grant = { id: crypto.randomUUID(), fingerprint };
    }
    const send = ++this.sends;
    this.busy.set(true);
    this.failure.set(null);
    this.skipped.set([]);
    this.resultMode.set(draft.mode);
    this.economy
      .grantCoins(courseId, toCoinGrantRequest(this.grant.id, draft))
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: response => this.granted(response, hooks),
        error: (error: unknown) => {
          const failure = toCoinGrantFailure(error);
          // Nobody could get it: the panel waits for the list of who and why, told all at once.
          if (failure.kind === 'noEligible') this.explain(send, courseId, draft, hooks);
          else this.failed(failure, hooks);
        },
      });
  }

  private granted(response: CoinGrantResponse, hooks: CoinGrantFlowHooks): void {
    this.busy.set(false);
    hooks.applied();
    if (response.appliedCount > 0) {
      const mode = response.operation === 'DEBIT' ? 'debit' : 'credit';
      const suffix = response.amount === 1 ? 'One' : '';
      this.toast.success(
        this.i18n.t(`accounting.coinAdjustment.success.${mode}${suffix}`, {
          coins: this.coinsLabel(response.amount),
          students: this.studentsLabel(response.appliedCount),
          amount: this.money(response.amount),
          count: response.appliedCount,
        }),
      );
    }
    if (!response.skippedCount && response.appliedCount > 0) {
      hooks.done();
      return;
    }
    // Some students were left out: not an error, the rest got it. The panel says who and why.
    this.skipped.set(this.named(response.skipped, hooks));
    if (!response.appliedCount) this.failure.set({ kind: 'noEligible' });
  }

  /**
   * Nobody could receive it, and that 422 names nobody: the accounts of the students say who and
   * why, with the rules Accounting applies. The panel stays busy until the list is ready, so it
   * shows it whole; without the accounts every student reads "could not be applied".
   */
  private explain(
    send: number,
    courseId: string,
    draft: CoinAdjustmentDraft,
    hooks: CoinGrantFlowHooks,
  ): void {
    // error-toast-exempt: the refusal is already told; the accounts only add who and why.
    this.economy
      .draftAccounts(courseId, draft.recipients.studentIds)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: accounts => this.refusedWhole(send, explainNoEligible(draft, accounts), hooks),
        error: () =>
          this.refusedWhole(
            send,
            draft.recipients.studentIds.map(studentId => ({ studentId, reason: 'unknown' })),
            hooks,
          ),
      });
  }

  private refusedWhole(
    send: number,
    skipped: readonly { studentId: string; reason: string }[],
    hooks: CoinGrantFlowHooks,
  ): void {
    if (send !== this.sends) return;
    this.failed({ kind: 'noEligible' }, hooks);
    this.skipped.set(this.named(skipped, hooks));
  }

  private named(
    skipped: readonly { studentId: string; reason: string }[],
    hooks: CoinGrantFlowHooks,
  ): GrantSkippedStudent[] {
    return skipped.map(student => ({
      id: student.studentId,
      name:
        hooks.studentName(student.studentId) ??
        this.i18n.t('accounting.staffEconomy.unknownStudent'),
      reasonKey: skipReasonKey(student.reason),
    }));
  }

  private failed(failure: CoinGrantFailure, hooks: CoinGrantFlowHooks): void {
    this.busy.set(false);
    // A reused id with other data is a bug of ours: the next confirmation gets a new one.
    if (!keepsGrantId(failure)) this.grant = null;
    // The admin may have lowered the cap or turned something off: the form follows the new policy.
    if (needsFreshPolicy(failure)) hooks.refreshPolicy();
    if (failure.kind === 'forbidden') {
      // error-toast-exempt: the panel closes on a 403, so the toast is the only place left to say it.
      this.toast.error(this.i18n.t('accounting.coinAdjustment.errors.forbidden'));
      hooks.done();
      return;
    }
    this.failure.set(failure);
  }

  private money(value: number): string {
    // Whole coins: no decimals to show.
    return this.format.number(value, '1.0-0');
  }

  private coinsLabel(amount: number): string {
    return this.i18n.t(
      amount === 1
        ? 'accounting.coinAdjustment.units.coinOne'
        : 'accounting.coinAdjustment.units.coinMany',
      { count: this.money(amount) },
    );
  }

  private studentsLabel(count: number): string {
    return this.i18n.t(
      count === 1
        ? 'accounting.coinAdjustment.units.studentOne'
        : 'accounting.coinAdjustment.units.studentMany',
      { count },
    );
  }
}
