import { provideHttpClient } from '@angular/common/http';
import {
  HttpTestingController,
  provideHttpClientTesting,
  type TestRequest,
} from '@angular/common/http/testing';
import { TestBed } from '@angular/core/testing';
import { vi } from 'vitest';

import { provideFakeI18n, provideSpanishI18n } from '../../../core/i18n/i18n-testing';
import { ToastService } from '../../../core/services/toast.service';
import type { CoinAdjustmentDraft } from './coin-adjustment';
import { CoinGrantFlow, type CoinGrantFlowHooks } from './coin-grant-flow';

const draft = (amount = 10): CoinAdjustmentDraft => ({
  mode: 'credit',
  recipients: { target: 'SELECTED', studentIds: ['s1', 's2'] },
  amount,
  concept: {
    code: 'CLASS_PARTICIPATION',
    label: 'Participación en clase',
    operations: ['CREDIT'],
    requiresReason: false,
  },
});

describe('CoinGrantFlow', () => {
  let flow: CoinGrantFlow;
  let http: HttpTestingController;
  let calls: string[];

  const hooks: CoinGrantFlowHooks = {
    studentName: id => (id === 's2' ? 'Gómez, Luis' : null),
    refreshPolicy: () => calls.push('policy'),
    done: () => calls.push('done'),
    applied: () => calls.push('applied'),
  };

  function send(next: CoinAdjustmentDraft): TestRequest {
    flow.ask(next);
    flow.confirm('c1', hooks);
    return http.expectOne(request => request.url.endsWith('/courses/c1/coin-grants'));
  }

  const grantIdOf = (request: TestRequest): unknown =>
    (request.request.body as Record<string, unknown>)['grantId'];

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideFakeI18n(),
        CoinGrantFlow,
      ],
    });
    flow = TestBed.inject(CoinGrantFlow);
    http = TestBed.inject(HttpTestingController);
    calls = [];
  });

  it('retries a lost adjustment with its grant id, and a changed one with a new id', () => {
    const first = send(draft());
    const id = grantIdOf(first);
    first.flush(null, { status: 503, statusText: 'Unavailable' });
    expect(flow.failure()).toEqual({ kind: 'retry' });

    const retry = send(draft());
    expect(grantIdOf(retry)).toBe(id);
    retry.flush(null, { status: 503, statusText: 'Unavailable' });

    expect(grantIdOf(send(draft(20)))).not.toBe(id);
  });

  it('closes when everybody got it, and lists who was left out otherwise', () => {
    send(draft()).flush({
      operation: 'CREDIT',
      amount: 10,
      appliedCount: 1,
      skippedCount: 1,
      skipped: [{ studentId: 's2', reason: 'ACCOUNT_INACTIVE' }],
    });
    expect(calls).toEqual(['applied']);
    expect(flow.skipped()).toEqual([
      {
        id: 's2',
        name: 'Gómez, Luis',
        reasonKey: 'accounting.coinAdjustment.skipped.reason.ACCOUNT_INACTIVE',
      },
    ]);

    send(draft(5)).flush({
      operation: 'CREDIT',
      amount: 5,
      appliedCount: 2,
      skippedCount: 0,
      skipped: [],
    });
    expect(calls).toEqual(['applied', 'applied', 'done']);
  });

  it('reads the policy again when the cap changed under the panel', () => {
    send(draft()).flush(
      { status: 422, code: 'ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED' },
      { status: 422, statusText: 'Unprocessable' },
    );
    expect(calls).toEqual(['policy']);
    expect(flow.failure()).toEqual({ kind: 'amountLimit' });
  });

  it('forgets the last adjustment on reset', () => {
    const first = send(draft());
    const id = grantIdOf(first);
    first.flush(null, { status: 503, statusText: 'Unavailable' });
    flow.reset();
    expect(flow.failure()).toBeNull();
    expect(grantIdOf(send(draft()))).not.toBe(id);
  });

  it('says who could not get it and why when Accounting refuses it whole, for a debit too', () => {
    send({ ...draft(), mode: 'debit' }).flush(
      { status: 422, code: 'ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS' },
      { status: 422, statusText: 'Unprocessable' },
    );
    // Busy, with nothing to say yet, until it knows who and why.
    expect(flow.busy()).toBe(true);
    expect(flow.failure()).toBeNull();
    expect(flow.resultMode()).toBe('debit');

    const balances = (status: string): TestRequest =>
      http.expectOne(
        request =>
          request.url.endsWith('/courses/c1/accounts/balances') &&
          request.params.get('status') === status,
      );
    const active = balances('ACTIVE');
    expect(active.request.params.getAll('student_id')).toEqual(['s1', 's2']);
    active.flush({
      content: [{ studentId: 's1', totalBalance: 5, availableBalance: 3, reservedBalance: 2 }],
    });
    balances('INACTIVE').flush({ content: [{ studentId: 's2' }] });

    expect(flow.busy()).toBe(false);
    expect(flow.failure()).toEqual({ kind: 'noEligible' });
    expect(flow.skipped().map(student => [student.id, student.reasonKey])).toEqual([
      ['s1', 'accounting.coinAdjustment.skipped.reason.INSUFFICIENT_AVAILABLE_BALANCE'],
      ['s2', 'accounting.coinAdjustment.skipped.reason.ACCOUNT_INACTIVE'],
    ]);
  });

  it('lists every student as "could not be applied" when the accounts cannot be read', () => {
    send(draft()).flush(
      { status: 422, code: 'ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS' },
      { status: 422, statusText: 'Unprocessable' },
    );
    // One read failing is enough: the other is dropped with it.
    http
      .match(r => r.url.endsWith('/accounts/balances'))[0]
      .flush(null, { status: 503, statusText: 'Unavailable' });
    expect(flow.busy()).toBe(false);
    expect(flow.failure()).toEqual({ kind: 'noEligible' });
    expect(flow.skipped().map(student => student.reasonKey)).toEqual([
      'accounting.coinAdjustment.skipped.reason.unknown',
      'accounting.coinAdjustment.skipped.reason.unknown',
    ]);
  });

  it('uses singular and plural forms in Spanish confirm and success messages (R2)', () => {
    TestBed.resetTestingModule();
    const toast = { success: vi.fn(), error: vi.fn() };
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(),
        provideHttpClientTesting(),
        provideSpanishI18n(),
        { provide: ToastService, useValue: toast },
        CoinGrantFlow,
      ],
    });
    const esFlow = TestBed.inject(CoinGrantFlow);
    const esHttp = TestBed.inject(HttpTestingController);

    const singleDraft: CoinAdjustmentDraft = {
      ...draft(1),
      recipients: { target: 'SINGLE', studentIds: ['s1'] },
    };
    esFlow.ask(singleDraft);
    expect(esFlow.confirmMessage()).toContain('1 moneda a 1 alumno');
    expect(esFlow.confirmMessage()).not.toContain('1 monedas');
    expect(esFlow.confirmMessage()).not.toContain('1 alumnos');

    esFlow.confirm('c1', hooks);
    esHttp
      .expectOne(r => r.url.endsWith('/courses/c1/coin-grants'))
      .flush({
        operation: 'CREDIT',
        amount: 1,
        appliedCount: 1,
        skippedCount: 0,
        skipped: [],
      });
    expect(toast.success).toHaveBeenCalledWith('Se acreditó 1 moneda a 1 alumno.');

    esFlow.ask(draft(10));
    expect(esFlow.confirmMessage()).toContain('10 monedas a 2 alumnos');
  });
});
