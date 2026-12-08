import { HttpErrorResponse } from '@angular/common/http';

import { ApiError } from '../../../core/models/problem-details.model';
import {
  coinGrantRecipients,
  conceptsFor,
  draftFingerprint,
  keepsGrantId,
  modesOf,
  needsFreshPolicy,
  parseCoinAmount,
  recipientsProblem,
  explainNoEligible,
  skipReasonKey,
  toCoinGrantFailure,
  toCoinGrantRequest,
  type CoinAdjustmentDraft,
  type CoinGrantOperation,
  type CoinGrantConcept,
  type CoinGrantFailureKind,
  type CoinGrantPolicy,
} from './coin-adjustment';

const apiError = (status: number, code?: string, fields: string[] = []): ApiError =>
  new ApiError(
    {
      type: 'about:blank',
      title: 'x',
      status,
      detail: '',
      instance: '',
      requestId: '',
      code,
      errors: fields.map(field => ({ field, code: 'VALIDATION_INVALID', params: {} })),
    },
    null,
  );

const PARTICIPATION: CoinGrantConcept = {
  code: 'CLASS_PARTICIPATION',
  label: 'Participación en clase',
  operations: ['CREDIT'],
  requiresReason: false,
};
const CORRECTION: CoinGrantConcept = {
  code: 'CREDIT_CORRECTION',
  label: 'Corrección de una acreditación',
  operations: ['DEBIT'],
  requiresReason: false,
};
const OTHER: CoinGrantConcept = {
  code: 'OTHER',
  label: 'Otro motivo',
  operations: ['CREDIT', 'DEBIT'],
  requiresReason: true,
};

const policy = (overrides: Partial<CoinGrantPolicy> = {}): CoinGrantPolicy => ({
  allowedTargets: ['SINGLE', 'SELECTED'],
  debitEnabled: true,
  maxAmount: 100,
  maxStudents: null,
  concepts: [PARTICIPATION, CORRECTION, OTHER],
  ...overrides,
});

const draft = (overrides: Partial<CoinAdjustmentDraft> = {}): CoinAdjustmentDraft => ({
  mode: 'credit',
  recipients: { target: 'SELECTED', studentIds: ['b', 'a'] },
  amount: 50.5,
  concept: PARTICIPATION,
  ...overrides,
});

describe('policy helpers', () => {
  it('offers the debit tab only when the policy enables it', () => {
    expect(modesOf(policy())).toEqual(['credit', 'debit']);
    expect(modesOf(policy({ debitEnabled: false }))).toEqual(['credit']);
  });

  it('gives each tab the concepts of its operation', () => {
    expect(conceptsFor(policy(), 'credit').map(c => c.code)).toEqual([
      'CLASS_PARTICIPATION',
      'OTHER',
    ]);
    expect(conceptsFor(policy(), 'debit').map(c => c.code)).toEqual(['CREDIT_CORRECTION', 'OTHER']);
  });

  it('checks the selection against the allowed targets and the cap of students', () => {
    expect(recipientsProblem(0, policy())).toBeNull();
    expect(recipientsProblem(1, policy({ allowedTargets: ['SELECTED'] }))).toBe('targetNotAllowed');
    expect(recipientsProblem(2, policy({ allowedTargets: ['SINGLE'] }))).toBe('targetNotAllowed');
    expect(recipientsProblem(3, policy({ maxStudents: 2 }))).toBe('tooManyStudents');
    expect(recipientsProblem(2, policy({ maxStudents: 2 }))).toBeNull();
  });
});

describe('parseCoinAmount', () => {
  it('takes whole coins only', () => {
    expect(parseCoinAmount('50')).toEqual({ value: 50 });
    expect(parseCoinAmount(' 12 ')).toEqual({ value: 12 });
  });

  it('says why an amount cannot be sent', () => {
    expect(parseCoinAmount('')).toEqual({ problem: 'required' });
    expect(parseCoinAmount('50,50')).toEqual({ problem: 'format' });
    expect(parseCoinAmount('50.5')).toEqual({ problem: 'format' });
    expect(parseCoinAmount('1.000')).toEqual({ problem: 'format' });
    expect(parseCoinAmount('1e3')).toEqual({ problem: 'format' });
    expect(parseCoinAmount('abc')).toEqual({ problem: 'format' });
    expect(parseCoinAmount('0')).toEqual({ problem: 'positive' });
    expect(parseCoinAmount('-5')).toEqual({ problem: 'positive' });
  });

  it('compares the amount per student with the cap, inclusive', () => {
    expect(parseCoinAmount('100', 100)).toEqual({ value: 100 });
    expect(parseCoinAmount('101', 100)).toEqual({ problem: 'tooLarge' });
  });
});

describe('coinGrantRecipients', () => {
  it('sends one student as SINGLE and several as SELECTED, without repeats', () => {
    expect(coinGrantRecipients(['a'])).toEqual({ target: 'SINGLE', studentIds: ['a'] });
    expect(coinGrantRecipients(['a', 'b', 'a'])).toEqual({
      target: 'SELECTED',
      studentIds: ['a', 'b'],
    });
  });
});

describe('toCoinGrantRequest', () => {
  it('sends the operation and the concept, with no reason for a concept of the list', () => {
    expect(toCoinGrantRequest('g1', draft())).toEqual({
      grantId: 'g1',
      operation: 'CREDIT',
      amount: 50.5,
      concept: 'CLASS_PARTICIPATION',
      target: 'SELECTED',
      studentIds: ['b', 'a'],
    });
  });

  it('sends the written reason with "Otro motivo", also in a debit', () => {
    const request = toCoinGrantRequest(
      'g2',
      draft({ mode: 'debit', concept: OTHER, reason: 'Texto', amount: 10 }),
    );
    expect([request.operation, request.amount, request.concept, request.reason]).toEqual([
      'DEBIT',
      10,
      'OTHER',
      'Texto',
    ]);
  });
});

describe('draftFingerprint', () => {
  it('is the same for the same students in another order', () => {
    const reordered = draft({ recipients: { target: 'SELECTED', studentIds: ['a', 'b'] } });
    expect(draftFingerprint('c1', draft())).toBe(draftFingerprint('c1', reordered));
  });

  it('changes with the amount, the operation, the concept, the reason or the course', () => {
    const base = draftFingerprint('c1', draft());
    expect(draftFingerprint('c1', draft({ amount: 51 }))).not.toBe(base);
    expect(draftFingerprint('c1', draft({ mode: 'debit' }))).not.toBe(base);
    expect(draftFingerprint('c1', draft({ concept: OTHER, reason: 'x' }))).not.toBe(base);
    expect(draftFingerprint('c1', draft({ concept: OTHER, reason: 'y' }))).not.toBe(
      draftFingerprint('c1', draft({ concept: OTHER, reason: 'x' })),
    );
    expect(draftFingerprint('c2', draft())).not.toBe(base);
  });
});

describe('toCoinGrantFailure', () => {
  it('reads the business codes', () => {
    const cases: [string, Exclude<CoinGrantFailureKind, 'validation'>][] = [
      ['ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED', 'archived'],
      ['ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS', 'noEligible'],
      ['ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED', 'amountLimit'],
      ['ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW', 'overflow'],
      ['ACCOUNTING_COIN_GRANT_DEBIT_DISABLED', 'debitDisabled'],
      ['ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED', 'targetNotAllowed'],
      ['ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS', 'tooManyStudents'],
      ['ACCOUNTING_COIN_GRANT_ID_CONFLICT', 'idConflict'],
    ];
    for (const [code, kind] of cases) {
      expect(toCoinGrantFailure(apiError(422, code))).toEqual({ kind });
    }
  });

  it('points a validation error at the fields of the panel', () => {
    expect(
      toCoinGrantFailure(apiError(400, 'VALIDATION_ERROR', ['amount', 'concept', 'student_ids'])),
    ).toEqual({ kind: 'validation', fields: ['amount', 'concept', 'students'] });
  });

  it('reads the code and the fields of the raw body Accounting sends today', () => {
    const raw = (error: object): HttpErrorResponse =>
      new HttpErrorResponse({ status: error['status' as keyof object], error });
    expect(
      toCoinGrantFailure(raw({ status: 422, code: 'ACCOUNTING_COIN_GRANT_DEBIT_DISABLED' })),
    ).toEqual({ kind: 'debitDisabled' });
    expect(
      toCoinGrantFailure(
        raw({ status: 400, code: 'VALIDATION_ERROR', errors: [{ field: 'reason', code: 'x' }] }),
      ),
    ).toEqual({ kind: 'validation', fields: ['reason'] });
  });

  it('falls back on the status, and a lost answer is a retry', () => {
    expect(toCoinGrantFailure(apiError(403))).toEqual({ kind: 'forbidden' });
    expect(toCoinGrantFailure(apiError(404))).toEqual({ kind: 'disabled' });
    expect(toCoinGrantFailure(apiError(503))).toEqual({ kind: 'retry' });
    expect(toCoinGrantFailure(new HttpErrorResponse({ status: 0 }))).toEqual({ kind: 'retry' });
  });

  it('drops the grant id only after an id conflict', () => {
    expect(keepsGrantId({ kind: 'idConflict' })).toBe(false);
    expect(keepsGrantId({ kind: 'retry' })).toBe(true);
    expect(keepsGrantId({ kind: 'amountLimit' })).toBe(true);
  });

  it('reads the policy again when it changed under the panel', () => {
    expect(needsFreshPolicy({ kind: 'amountLimit' })).toBe(true);
    expect(needsFreshPolicy({ kind: 'debitDisabled' })).toBe(true);
    expect(needsFreshPolicy({ kind: 'retry' })).toBe(false);
  });
});

describe('skipReasonKey', () => {
  it('translates the known reasons and never shows a raw one', () => {
    expect(skipReasonKey('INSUFFICIENT_AVAILABLE_BALANCE')).toBe(
      'accounting.coinAdjustment.skipped.reason.INSUFFICIENT_AVAILABLE_BALANCE',
    );
    expect(skipReasonKey('SOMETHING_NEW')).toBe('accounting.coinAdjustment.skipped.reason.unknown');
  });
});

describe('explainNoEligible', () => {
  const concept = {
    code: 'OTHER',
    label: 'Otro motivo',
    operations: ['CREDIT', 'DEBIT'] as CoinGrantOperation[],
    requiresReason: true,
  };
  const accounts = {
    active: new Map([
      ['rich', { studentId: 'rich', totalBalance: 50, availableBalance: 50, reservedBalance: 0 }],
      ['poor', { studentId: 'poor', totalBalance: 10, availableBalance: 4, reservedBalance: 6 }],
    ]),
    inactive: new Set(['gone']),
  };
  const draftOf = (mode: 'credit' | 'debit'): CoinAdjustmentDraft => ({
    mode,
    amount: 5,
    concept,
    reason: 'x',
    recipients: { target: 'SELECTED' as const, studentIds: ['rich', 'poor', 'gone', 'none'] },
  });

  it('applies the rules Accounting leaves a student out by', () => {
    expect(explainNoEligible(draftOf('debit'), accounts).map(item => item.reason)).toEqual([
      'unknown',
      'INSUFFICIENT_AVAILABLE_BALANCE',
      'ACCOUNT_INACTIVE',
      'ACCOUNT_NOT_FOUND',
    ]);
  });

  it('never blames the balance of a credit', () => {
    expect(explainNoEligible(draftOf('credit'), accounts)[1].reason).toBe('unknown');
  });
});
