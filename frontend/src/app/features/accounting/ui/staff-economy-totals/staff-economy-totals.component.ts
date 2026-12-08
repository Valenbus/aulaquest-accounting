import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';

import { GenericButton, GenericCallout, GenericStat } from '@2026-p4-fe/ui';

import { I18nPort, TPipe } from '../../../../core/i18n';

/**
 * Totals of a list of movements: how many transactions it has, and the coins credited, used and
 * their net. The page shows those of the period above its table; the panel of a student shows
 * those of the student, after the coins balance they have now. A missing figure reads as a dash,
 * never as 0. The sign and the label carry the meaning, so the color of a figure is never the only
 * cue.
 */
@Component({
  selector: 'app-staff-economy-totals',
  imports: [GenericButton, GenericCallout, GenericStat, TPipe],
  templateUrl: './staff-economy-totals.component.html',
  styleUrl: './staff-economy-totals.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StaffEconomyTotalsComponent {
  private readonly i18n = inject(I18nPort);

  /** Transactions of the filtered period; null while they are first read. */
  readonly movements = input.required<number | null>();
  /** Coins credited in the period; null when the summary is not available. */
  readonly earned = input.required<number | null>();
  /** Coins used in the period, as a positive amount; null when the summary is not available. */
  readonly spent = input.required<number | null>();
  /**
   * Coins balance of a student, shown first and without a sign; null reads as a dash. Left out
   * (undefined), the figure is not shown: a period has no balance of its own.
   */
  readonly balance = input<number | null | undefined>(undefined);
  /** The summary could not be read: no figure is shown, only the notice and its retry. */
  readonly failed = input(false);

  readonly retry = output<void>();

  protected readonly net = computed(() => {
    const earned = this.earned();
    const spent = this.spent();
    return earned === null || spent === null ? null : earned - spent;
  });

  /** A count, without a sign. */
  protected count(value: number | null): string {
    return value === null ? '—' : this.number(value);
  }

  /** "+21.050", "−5.448": the sign of the value, or the one given for an amount always positive. */
  protected signed(value: number | null, sign?: '+' | '−'): string {
    if (value === null) return '—';
    if (value === 0) return '0';
    return `${sign ?? (value > 0 ? '+' : '−')}${this.number(Math.abs(value))}`;
  }

  // The same format as the table and the cards of this screen.
  private number(value: number): string {
    return new Intl.NumberFormat(this.i18n.locale()).format(value);
  }
}
