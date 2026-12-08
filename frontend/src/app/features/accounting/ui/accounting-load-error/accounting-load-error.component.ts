import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';

import { GenericButton, GenericEmptyState } from '@2026-p4-fe/ui';

import {
  generalErrorMessageKey,
  type AccountingLoadError,
  type AccountingLoadErrorKind,
} from '../../data-access/accounting-error';
import { TPipe, type I18nParams } from '../../../../core/i18n';

/**
 * Whether retrying can help, for each kind of failure. A failure common to every service shows
 * the message of the HTTP interceptor under `accounting.errors.general.title`; the rest keep
 * their copy in `accounting.errors.<kind>`. This component only shows failed reads, so
 * retrying an internal error is safe.
 */
const RETRY: Record<AccountingLoadErrorKind, boolean> = {
  'session-expired': false,
  forbidden: false,
  'no-account': false,
  provisioning: true,
  inactive: false,
  busy: true,
  unavailable: true,
  'client-error': false,
  unknown: true,
};

/**
 * Failed read of the economy page: a translated explanation of the failure and a retry when
 * it can help. It never shows the backend message nor the request id; the page logs the latter.
 */
@Component({
  selector: 'app-accounting-load-error',
  imports: [TPipe, GenericButton, GenericEmptyState],
  template: `
    <generic-empty-state
      [title]="copy().titleKey | t"
      [description]="copy().descriptionKey | t: copy().params"
    >
      @if (copy().retry) {
        <generic-button action variant="ghost" size="sm" (click)="retry.emit()">
          {{ 'accounting.errors.retry' | t }}
        </generic-button>
      }
    </generic-empty-state>
  `,
  styleUrl: './accounting-load-error.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AccountingLoadErrorComponent {
  readonly error = input.required<AccountingLoadError>();
  readonly retry = output<void>();

  protected readonly copy = computed(() => {
    const { kind, retryAfterSeconds } = this.error();
    const generalKey = generalErrorMessageKey(kind);
    if (generalKey !== undefined) {
      return {
        titleKey: 'accounting.errors.general.title',
        descriptionKey: generalKey,
        params: {},
        retry: RETRY[kind],
      };
    }
    // A busy account says how long to wait when the answer brings it.
    const params: I18nParams =
      kind === 'busy' && retryAfterSeconds !== undefined ? { seconds: retryAfterSeconds } : {};
    return {
      titleKey: `accounting.errors.${kind}.title`,
      descriptionKey: `accounting.errors.${kind}.${'seconds' in params ? 'wait' : 'description'}`,
      params,
      retry: RETRY[kind],
    };
  });
}
