import { ChangeDetectionStrategy, Component, computed, inject, input, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { of } from 'rxjs';

import { GenericButton, GenericItemIcon, GenericSkeleton, GenericStat } from '@2026-p4-fe/ui';

import { TPipe } from '../../../../core/i18n';
import { EconomicAccountNow } from '../../../challenges/data-access/attempt-economic-breakdown.models';
import {
  AttemptLifeOutcomeState,
  lifeOutcomePendingBodyKey,
} from '../../../challenges/data-access/attempt-life-outcome.models';
import { AttemptLifeOutcomeService } from '../../../challenges/data-access/attempt-life-outcome.service';
import { AccountingApiService } from '../../data-access/accounting-http/accounting-api.service';

interface OutcomeQuery {
  readonly attemptId: string;
  readonly ready: boolean;
  readonly expectedRevision: number | null;
  readonly externallyProvided: boolean;
  readonly reloadNonce: number;
}

/**
 * Whether a finished attempt cost the student a life, read from Motor's authoritative
 * `/attempts/{attemptId}/life-outcome` endpoint (or received via `[lifeOutcome]` from a container
 * that already resolved it before revealing the review).
 *
 * It never infers confirmation from `approved`, absence in the Accounting ledger, `life_at_stake`,
 * `rewards_suppressed`, `subtract_live`, timeouts, or errors.
 *
 * Reads nothing until `ready` is true.
 */
@Component({
  selector: 'app-attempt-life',
  imports: [GenericButton, GenericItemIcon, GenericSkeleton, GenericStat, TPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (summary() && life(); as outcome) {
      @if (inline()) {
        <!-- One line for the summary: the balance after the attempt and what happened to it. -->
        <span class="life-inline">
          <generic-item-icon kind="heart" [size]="28" aria-hidden="true" />
          <strong class="life-inline-value">
            {{
              inlineBalance()
                ? balanceWithoutMax()
                  ? currentLivesOnly()
                  : currentLives()
                : outcome === 'lost'
                  ? summaryLostValue()
                  : outcome === 'kept'
                    ? '+1'
                    : '—'
            }}
          </strong>
          @if (inlineBalance()) {
            <span class="life-inline-hint">{{ summaryHintKey() | t }}</span>
          } @else {
            <!-- The sentence stays for screen readers: the "Vidas" label and the figure say it. -->
            <span class="life-inline-hint is-sr">{{ summaryHintKey() | t }}</span>
          }
          @if (accountError()) {
            <generic-button variant="quiet" size="sm" (click)="retryAccount()">
              {{ 'common.actions.retry' | t }}
            </generic-button>
          }
        </span>
      } @else {
        <div class="life-summary">
          <span class="life-icon" aria-hidden="true">
            <generic-item-icon kind="heart" [size]="26" />
          </span>
          <div>
            <span class="life-label">{{ 'attemptRewards.lives' | t }}</span>
            <strong class="life-value">{{ currentLives() }}</strong>
            <span class="life-hint">
              {{
                (outcome === 'lost'
                  ? lostHintKey()
                  : outcome === 'kept'
                    ? 'attemptRewards.lifeKept'
                    : 'attemptRewards.lifeUnknown'
                ) | t
              }}
            </span>
            @if (accountError()) {
              <div class="account-error" role="alert">
                <span class="account-error-text">{{ 'attemptRewards.accountError' | t }}</span>
                <generic-button variant="quiet" size="sm" (click)="retryAccount()">
                  {{ 'common.actions.retry' | t }}
                </generic-button>
              </div>
            }
          </div>
        </div>
      }
    } @else {
      @switch (life()) {
        @case ('lost') {
          <generic-stat
            layout="inline"
            itemKind="heart"
            tone="danger"
            [label]="'attemptRewards.lives' | t"
            [value]="statLostValue()"
            [hint]="lostHintKey() | t"
          />
        }
        @case ('kept') {
          <generic-stat
            layout="inline"
            itemKind="heart"
            tone="success"
            [label]="'attemptRewards.lives' | t"
            [value]="summaryKeptValue()"
            [hint]="'attemptRewards.lifeKept' | t"
          />
        }
        @case ('unknown') {
          <generic-stat
            layout="inline"
            itemKind="heart"
            tone="neutral"
            [label]="'attemptRewards.lives' | t"
            value="—"
            [hint]="'attemptRewards.lifeUnknown' | t"
          />
          @if (lifeOutcome() === null && ready()) {
            <generic-button variant="quiet" size="sm" (click)="retry()">
              {{ 'common.actions.retry' | t }}
            </generic-button>
          }
        }
        @default {
          @if (ready()) {
            <div role="status" [attr.aria-label]="pendingBodyKey() | t">
              @if (hasPendingReason()) {
                <p class="life-pending-reason">{{ pendingBodyKey() | t }}</p>
              } @else {
                <generic-skeleton class="placeholder" variant="text" [lines]="2" />
              }
            </div>
          }
        }
      }
    }
  `,
  styleUrl: './attempt-life.component.css',
})
export class AttemptLifeComponent {
  /** Course whose current life balance is shown in the summary. */
  readonly courseId = input<string | null>(null);
  readonly attemptId = input.required<string>();
  /** True once Motor may have settled the attempt result. */
  readonly ready = input(false);
  readonly summary = input(false);
  /** With `summary`, draws the lives in one line instead of the boxed block. */
  readonly inline = input(false);
  /** With `summary` and `inline`, shows the current course balance and the outcome instead of the delta. */
  readonly inlineBalance = input(false);
  /** With inlineBalance, shows only the current lives, without "/ max". */
  readonly balanceWithoutMax = input(false);
  /** Retained for template compatibility; never used to infer life confirmation. */
  readonly startedAt = input<string | null>(null);
  /** Retained for template compatibility; never used to infer life confirmation. */
  readonly completedAt = input<string | null>(null);
  /** Retained for template compatibility; never used to infer life confirmation. */
  readonly approved = input(false);
  /** Expected `result_revision` from Motor's academic result when available. */
  readonly expectedRevision = input<number | null>(null);
  /** Pre-resolved life outcome state from a parent container, avoiding duplicate requests. */
  readonly lifeOutcome = input<AttemptLifeOutcomeState | null>(null);
  /** Pre-resolved current account balance from the economic breakdown, avoiding `/accounts/me`. */
  readonly accountNow = input<EconomicAccountNow | null>(null);
  /** Staff views must read the reviewed student, never the signed-in person's account. */
  readonly staffView = input(false);
  readonly studentId = input<string | null>(null);

  private readonly lifeOutcomeService = inject(AttemptLifeOutcomeService);
  private readonly accounting = inject(AccountingApiService);
  private readonly account = this.accounting.myAccountResource(() =>
    !this.staffView() && this.summary() && this.ready() && this.accountNow() === null
      ? (this.courseId() ?? undefined)
      : undefined,
  );
  private readonly studentAccount = this.accounting.studentAccountResource(() => {
    const courseId = this.courseId();
    const studentId = this.studentId();
    return this.staffView() && this.summary() && this.ready() && courseId && studentId
      ? { courseId, studentId }
      : undefined;
  });
  private readonly activeAccount = computed(() =>
    this.staffView() ? this.studentAccount : this.account,
  );
  private readonly resolvedAccount = computed(() => {
    const resource = this.activeAccount();
    return this.accountNow() ?? (resource.hasValue() ? resource.value() : null);
  });
  protected readonly currentLivesOnly = computed(() => {
    const account = this.resolvedAccount();
    return account?.currentLives == null ? '—' : String(account.currentLives);
  });
  protected readonly currentLives = computed(() => {
    const account = this.resolvedAccount();
    if (account?.currentLives == null) return '—';
    return account.maxLives == null
      ? `${account.currentLives}`
      : `${account.currentLives} / ${account.maxLives}`;
  });
  protected readonly accountError = computed(
    () =>
      this.accountNow() === null &&
      this.summary() &&
      this.ready() &&
      Boolean(this.courseId()) &&
      !this.activeAccount().isLoading() &&
      Boolean(this.activeAccount().error()),
  );
  private readonly reloadNonce = signal(0);

  private readonly query = computed<OutcomeQuery>(() => ({
    attemptId: this.attemptId().trim(),
    ready: this.ready(),
    expectedRevision: this.expectedRevision(),
    externallyProvided: this.lifeOutcome() !== null,
    reloadNonce: this.reloadNonce(),
  }));

  private readonly outcomeResource = rxResource<AttemptLifeOutcomeState | null, OutcomeQuery>({
    params: () => this.query(),
    stream: ({ params }) => {
      if (!params.ready || params.externallyProvided || !params.attemptId) {
        return of(null);
      }
      return this.lifeOutcomeService.resolve(params.attemptId, {
        expectedRevision: params.expectedRevision,
      });
    },
  });

  protected readonly resolvedOutcome = computed<AttemptLifeOutcomeState | null>(() => {
    if (!this.ready()) return null;
    const external = this.lifeOutcome();
    if (external !== null) return external;
    return this.outcomeResource.hasValue() ? (this.outcomeResource.value() ?? null) : null;
  });

  protected readonly hasPendingReason = computed(() => {
    const outcome = this.resolvedOutcome();
    return outcome?.kind === 'pending' && outcome.pendingReason !== null;
  });

  protected readonly pendingBodyKey = computed(() => {
    const outcome = this.resolvedOutcome();
    return outcome?.kind === 'pending' && outcome.pendingReason
      ? lifeOutcomePendingBodyKey(outcome)
      : 'attemptRewards.lifeLoading';
  });

  protected readonly lifeGain = computed(() => {
    const outcome = this.resolvedOutcome();
    return (
      outcome?.kind === 'confirmed' &&
      outcome.outcome === 'no-loss' &&
      outcome.lifeDelta !== null &&
      outcome.lifeDelta > 0
    );
  });

  protected readonly summaryHintKey = computed(() => {
    const outcome = this.life();
    const gained = this.lifeGain();
    if (this.staffView()) {
      if (outcome === 'lost') return 'attemptRewards.staffLifeLost';
      if (outcome === 'kept') {
        return gained ? 'attemptRewards.staffLifeGained' : 'attemptRewards.staffLifeKept';
      }
      return 'attemptRewards.staffLifeUnknown';
    }
    if (outcome === 'lost') return this.lostHintKey();
    if (outcome === 'kept') {
      return gained ? 'attemptRewards.lifeGained' : 'attemptRewards.lifeKept';
    }
    return 'attemptRewards.lifeUnknown';
  });

  protected readonly lostHintKey = computed(() => {
    const outcome = this.resolvedOutcome();
    return outcome?.kind === 'confirmed' && outcome.lifeDelta === null
      ? 'attemptRewards.lifeLostUnknownAmount'
      : 'attemptRewards.lifeLost';
  });

  protected readonly summaryLostValue = computed(() => {
    const outcome = this.resolvedOutcome();
    if (outcome?.kind === 'confirmed' && outcome.lifeDelta === null) return '—';
    const magnitude =
      outcome?.kind === 'confirmed' && outcome.outcome === 'loss' && outcome.lifeDelta !== null
        ? Math.abs(outcome.lifeDelta)
        : 1;
    return `-${magnitude}`;
  });

  protected readonly statLostValue = computed(() => {
    const outcome = this.resolvedOutcome();
    if (outcome?.kind === 'confirmed' && outcome.lifeDelta === null) return '—';
    const magnitude =
      outcome?.kind === 'confirmed' && outcome.outcome === 'loss' && outcome.lifeDelta !== null
        ? Math.abs(outcome.lifeDelta)
        : 1;
    return `−${magnitude}`;
  });

  protected readonly summaryKeptValue = computed(() => {
    const outcome = this.resolvedOutcome();
    if (outcome?.kind === 'confirmed' && outcome.lifeDelta === null) return '—';
    if (
      outcome?.kind === 'confirmed' &&
      outcome.outcome === 'no-loss' &&
      outcome.lifeDelta !== null &&
      outcome.lifeDelta > 0
    ) {
      return `+${outcome.lifeDelta}`;
    }
    return '0';
  });

  /**
   * `lost` on explicit `CONFIRMED_LOSS` (`life_delta < 0`), `kept` on explicit `CONFIRMED_NO_LOSS`
   * (`life_delta >= 0`), `null` while waiting (`PENDING` or in-flight), and `unknown` on timeout,
   * transport error, 404/unavailable, stale revision, or rejected payload.
   */
  protected readonly life = computed((): 'lost' | 'kept' | 'unknown' | null => {
    if (!this.ready()) return null;
    const external = this.lifeOutcome();
    if (external === null) {
      if (this.outcomeResource.isLoading()) return null;
      if (this.outcomeResource.error()) return 'unknown';
    }
    const outcome = this.resolvedOutcome();
    if (!outcome || outcome.kind === 'pending') return null;
    if (outcome.kind === 'confirmed') {
      if (outcome.outcome === 'unknown') return 'unknown';
      return outcome.outcome === 'loss' ? 'lost' : 'kept';
    }
    return 'unknown';
  });

  retry(): void {
    this.reloadNonce.update(value => value + 1);
  }

  retryAccount(): void {
    this.activeAccount().reload();
  }
}
