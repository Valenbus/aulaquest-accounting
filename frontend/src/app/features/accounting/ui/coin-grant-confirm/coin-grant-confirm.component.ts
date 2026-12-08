import { ChangeDetectionStrategy, Component, input, output } from '@angular/core';

import { GenericConfirmModal } from '@2026-p4-fe/ui';

import { TPipe } from '../../../../core/i18n';
import type { CoinAdjustmentMode } from '../../data-access/coin-adjustment';

/**
 * The question before a manual coin adjustment is sent, the same on every screen that offers the
 * panel (the professor's economy page and the ADMIN audit tab). The message carries the reason as
 * it was written, which can be one long word: it wraps inside the modal instead of widening it.
 */
@Component({
  selector: 'app-coin-grant-confirm',
  standalone: true,
  imports: [GenericConfirmModal, TPipe],
  template: `
    <generic-confirm-modal
      [open]="open()"
      [title]="'accounting.coinAdjustment.confirm.title.' + mode() | t"
      [message]="message()"
      [confirmLabel]="'accounting.coinAdjustment.submit.' + mode() | t"
      [cancelLabel]="'accounting.coinAdjustment.confirm.back' | t"
      [destructive]="mode() === 'debit'"
      (confirmed)="confirmed.emit()"
      (cancelled)="cancelled.emit()"
    />
  `,
  styles: `
    :host {
      display: contents;
    }

    /* Inherited by the text of the modal: a long reason breaks instead of scrolling sideways. */
    generic-confirm-modal {
      overflow-wrap: anywhere;
    }
  `,
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class CoinGrantConfirmComponent {
  readonly open = input(false);
  readonly mode = input<CoinAdjustmentMode>('credit');
  /** What is about to happen, already in words: amount, students, total and reason. */
  readonly message = input('');

  readonly confirmed = output<void>();
  readonly cancelled = output<void>();
}
