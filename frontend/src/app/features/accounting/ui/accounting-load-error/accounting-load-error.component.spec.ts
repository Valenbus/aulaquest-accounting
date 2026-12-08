import { ComponentFixture, TestBed } from '@angular/core/testing';

import type { AccountingLoadError } from '../../data-access/accounting-error';
import { ERROR_MESSAGES } from '../../../../core/models/problem-details.model';
import { AccountingLoadErrorComponent } from './accounting-load-error.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';

describe('AccountingLoadErrorComponent', () => {
  let fixture: ComponentFixture<AccountingLoadErrorComponent>;
  let host: HTMLElement;

  const show = (error: AccountingLoadError): void => {
    fixture.componentRef.setInput('error', error);
    fixture.detectChanges();
  };
  const retryButton = (): HTMLElement | undefined =>
    Array.from(host.querySelectorAll<HTMLElement>('generic-button')).find(b =>
      b.textContent?.includes('Reintentar'),
    );

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideSpanishI18n()] });
    fixture = TestBed.createComponent(AccountingLoadErrorComponent);
    host = fixture.nativeElement as HTMLElement;
  });

  it('explains a missing account without a useless retry', () => {
    show({ kind: 'no-account', status: 404, code: 'ACCOUNTING_ACCOUNT_NOT_FOUND' });

    expect(host.textContent).toContain('Todavía no tenés cuenta en este curso');
    expect(retryButton()).toBeUndefined();
  });

  it('explains an account still being created and offers a retry', () => {
    show({ kind: 'provisioning', status: 404, code: 'ACCOUNTING_ACCOUNT_PROVISIONING' });

    expect(host.textContent).toContain('Tu cuenta se está creando');
    expect(retryButton()).toBeDefined();
  });

  it('explains a closed account without a retry', () => {
    show({ kind: 'inactive', status: 409, code: 'ACCOUNTING_ACCOUNT_INACTIVE' });

    expect(host.textContent).toContain('dada de baja');
    expect(retryButton()).toBeUndefined();
  });

  it('says how long to wait when the account is busy', () => {
    show({ kind: 'busy', status: 503, retryAfterSeconds: 2 });

    expect(host.textContent).toContain('Probá de nuevo en 2 segundos');
    expect(retryButton()).toBeDefined();
  });

  it('explains a busy account without a wait in general terms', () => {
    show({ kind: 'busy', status: 503 });

    expect(host.textContent).toContain('Probá de nuevo en unos segundos');
  });

  it('shows the interceptor message when the session expired, without a retry', () => {
    show({ kind: 'session-expired', status: 401 });

    expect(host.textContent).toContain(ERROR_MESSAGES['not-authenticated']);
    expect(retryButton()).toBeUndefined();
  });

  it('asks to report a front error, without a retry', () => {
    show({ kind: 'client-error', status: 400 });

    expect(host.textContent).toContain('avisale a tu docente');
    expect(retryButton()).toBeUndefined();
  });

  it('shows the interceptor message for a forbidden read, without a useless retry', () => {
    show({ kind: 'forbidden', status: 403 });

    expect(host.textContent).toContain('No pudimos cargar tu economía');
    expect(host.textContent).toContain(ERROR_MESSAGES['access-denied']);
    expect(retryButton()).toBeUndefined();
  });

  it('shows the interceptor message for an unavailable service', () => {
    show({ kind: 'unavailable', status: 503 });

    expect(host.textContent).toContain(ERROR_MESSAGES['service-unavailable']);
    expect(retryButton()).toBeDefined();
  });

  it('never shows the request id, even when the backend sent one', () => {
    const requestId = '3f2b9c1e-8a4d-4e7f-b0c2-9d1a6e5f7b33';
    show({ kind: 'unknown', status: 500, requestId });

    expect(host.textContent).toContain('Ocurrió un error inesperado');
    expect(host.textContent).not.toContain(requestId);
  });

  it('emits retry when the student retries', () => {
    const retried: unknown[] = [];
    fixture.componentInstance.retry.subscribe(() => retried.push(true));
    show({ kind: 'unavailable', status: 503 });

    retryButton()?.click();

    expect(retried.length).toBe(1);
  });
});
