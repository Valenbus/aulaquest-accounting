import { HttpErrorResponse } from '@angular/common/http';

import { ApiError, httpStatusOf } from '../../../core/models/problem-details.model';

/**
 * Manual coin adjustment of a cohort (Accounting, `POST .../coin-grants`): the professor of the
 * cohort or an admin credits or debits coins to one or several students. What may be done comes
 * from the policy of the cohort (`GET .../coin-grants/policy`), never from rules written here.
 */
export type CoinAdjustmentMode = 'credit' | 'debit';

export const COIN_ADJUSTMENT_MODES: readonly CoinAdjustmentMode[] = ['credit', 'debit'];

export type CoinGrantOperation = 'CREDIT' | 'DEBIT';

export const OPERATION_BY_MODE: Readonly<Record<CoinAdjustmentMode, CoinGrantOperation>> = {
  credit: 'CREDIT',
  debit: 'DEBIT',
};

/** Largest amount Accounting takes whatever the policy says: no balance may go over it either. */
export const MAX_COIN_GRANT_AMOUNT = 9_999_999_999.99;

/** Longest free reason Accounting stores. */
export const MAX_COIN_GRANT_REASON = 100;

export type CoinGrantTarget = 'SINGLE' | 'SELECTED';

/** A reason of the policy. Its `label` is what the student reads, so it is shown as it comes. */
export interface CoinGrantConcept {
  code: string;
  label: string;
  operations: CoinGrantOperation[];
  /** "Otro motivo": the person writes the reason, and only then it travels. */
  requiresReason: boolean;
}

/** What the signed-in person may do on the cohort (the interceptor reads it in camelCase). */
export interface CoinGrantPolicy {
  allowedTargets: string[];
  debitEnabled: boolean;
  /** Per student, inclusive: 50 coins to 30 students pass a cap of 100. */
  maxAmount: number;
  /** Null: no cap on the number of students. */
  maxStudents: number | null;
  concepts: CoinGrantConcept[];
}

/** Tabs the policy enables: debiting can be turned off. */
export function modesOf(policy: CoinGrantPolicy): CoinAdjustmentMode[] {
  return policy.debitEnabled ? ['credit', 'debit'] : ['credit'];
}

/** Reasons of one tab: each concept says which operations it takes. */
export function conceptsFor(policy: CoinGrantPolicy, mode: CoinAdjustmentMode): CoinGrantConcept[] {
  const operation = OPERATION_BY_MODE[mode];
  return policy.concepts.filter(concept => concept.operations.includes(operation));
}

/** Why a typed amount cannot be sent. */
export type AmountProblem = 'required' | 'format' | 'positive' | 'tooLarge';

export type ParsedAmount = { value: number } | { problem: AmountProblem };

/** A whole amount: digits only, no sign, no decimals and no thousands separator. */
const AMOUNT_PATTERN = /^\d+$/;

/**
 * Reads the amount per student: a whole number of coins, more than zero and not over `max` (the
 * cap of the policy). The amount is positive for a debit too: the operation says the direction.
 */
export function parseCoinAmount(text: string, max = MAX_COIN_GRANT_AMOUNT): ParsedAmount {
  const trimmed = text.trim();
  if (!trimmed) return { problem: 'required' };
  if (!AMOUNT_PATTERN.test(trimmed)) {
    return { problem: trimmed.startsWith('-') ? 'positive' : 'format' };
  }
  const value = Number(trimmed);
  if (value <= 0) return { problem: 'positive' };
  if (value > Math.min(max, MAX_COIN_GRANT_AMOUNT)) return { problem: 'tooLarge' };
  return { value };
}

/** Who receives the adjustment, as Accounting takes it. */
export interface CoinGrantRecipients {
  target: CoinGrantTarget;
  studentIds: string[];
}

/**
 * Recipients from the selection: one student is `SINGLE`, more are `SELECTED`, also when they
 * came from "select all". `ALL_ACTIVE` is in the contract but turned off.
 */
export function coinGrantRecipients(selectedIds: Iterable<string>): CoinGrantRecipients {
  const studentIds = [...new Set(selectedIds)];
  return { target: studentIds.length === 1 ? 'SINGLE' : 'SELECTED', studentIds };
}

/** Why a selection cannot be sent under the policy. */
export type RecipientsProblem = 'targetNotAllowed' | 'tooManyStudents';

export function recipientsProblem(
  count: number,
  policy: CoinGrantPolicy,
): RecipientsProblem | null {
  if (count === 0) return null;
  if (!policy.allowedTargets.includes(count === 1 ? 'SINGLE' : 'SELECTED')) {
    return 'targetNotAllowed';
  }
  if (policy.maxStudents !== null && count > policy.maxStudents) return 'tooManyStudents';
  return null;
}

/** What the panel asks for, before the grant id is attached. */
export interface CoinAdjustmentDraft {
  mode: CoinAdjustmentMode;
  recipients: CoinGrantRecipients;
  amount: number;
  concept: CoinGrantConcept;
  /** Only for a concept that requires it. */
  reason?: string;
}

/** Body of `POST /accounting/courses/{courseId}/coin-grants` (the interceptor sends it in snake_case). */
export interface CoinGrantRequest extends CoinGrantRecipients {
  grantId: string;
  operation: CoinGrantOperation;
  amount: number;
  concept: string;
  reason?: string;
}

export function toCoinGrantRequest(grantId: string, draft: CoinAdjustmentDraft): CoinGrantRequest {
  return {
    grantId,
    operation: OPERATION_BY_MODE[draft.mode],
    amount: draft.amount,
    concept: draft.concept.code,
    // Any other concept with a reason is a 400.
    ...(draft.concept.requiresReason ? { reason: draft.reason ?? '' } : {}),
    ...draft.recipients,
  };
}

export interface CoinGrantResponse {
  grantId: string;
  courseId: string;
  operation: CoinGrantOperation;
  amount: number;
  target: CoinGrantTarget;
  appliedCount: number;
  totalAmount: number;
  applied: { studentId: string; ledgerEntryId: string; totalBalance: number }[];
  skippedCount: number;
  skipped: { studentId: string; reason: string }[];
  createdDatetime: string;
}

const SKIP_REASONS: ReadonlySet<string> = new Set([
  'ACCOUNT_INACTIVE',
  'ACCOUNT_NOT_FOUND',
  'INSUFFICIENT_AVAILABLE_BALANCE',
]);

/** i18n key of each reason a student was left out; an unknown one reads as generic. */
export function skipReasonKey(reason: string): string {
  return `accounting.coinAdjustment.skipped.reason.${SKIP_REASONS.has(reason) ? reason : 'unknown'}`;
}

/**
 * Most accounts one read of `.../accounts/balances` takes, and most `student_id` it accepts. A
 * read by student sends fewer, `MAX_STUDENT_IDS`, so its URL fits the gateway.
 */
export const COURSE_BALANCES_PAGE_SIZE = 100;

/** One account of `GET .../accounts/balances` (read in camelCase). */
export interface CourseBalance {
  studentId: string;
  totalBalance: number;
  availableBalance: number;
  reservedBalance: number;
}

/** Accounts of the students of a draft, as Accounting has them now. */
export interface DraftAccounts {
  /** Active account of each student that has one, with its coins. */
  active: ReadonlyMap<string, CourseBalance>;
  /** Students whose account in the course is inactive. */
  inactive: ReadonlySet<string>;
}

/**
 * Why each student of a draft could not receive it, when Accounting refused it whole because none
 * could (`NO_ELIGIBLE_STUDENTS`, which names nobody). The same rules Accounting applies to leave a
 * student out: no account, an inactive one, or, in a debit, fewer coins available than the amount.
 */
export function explainNoEligible(
  draft: CoinAdjustmentDraft,
  accounts: DraftAccounts,
): { studentId: string; reason: string }[] {
  return draft.recipients.studentIds.map(studentId => {
    const account = accounts.active.get(studentId);
    if (account) {
      const short = draft.mode === 'debit' && account.availableBalance < draft.amount;
      return { studentId, reason: short ? 'INSUFFICIENT_AVAILABLE_BALANCE' : 'unknown' };
    }
    return {
      studentId,
      reason: accounts.inactive.has(studentId) ? 'ACCOUNT_INACTIVE' : 'ACCOUNT_NOT_FOUND',
    };
  });
}

/**
 * Same request: retrying it must reuse its grant id, so Accounting never applies it twice. Any
 * change of students, amount, operation, concept or reason is another request.
 */
export function draftFingerprint(courseId: string, draft: CoinAdjustmentDraft): string {
  return JSON.stringify([
    courseId,
    draft.mode,
    draft.recipients.target,
    [...draft.recipients.studentIds].sort(),
    draft.amount,
    draft.concept.code,
    draft.concept.requiresReason ? (draft.reason ?? '') : null,
  ]);
}

/** Fields of the panel a validation error can point at. */
export type CoinGrantField = 'amount' | 'concept' | 'reason' | 'students';

/**
 * A failed adjustment, reduced to what the panel says. The text comes from
 * `accounting.coinAdjustment.errors.<kind>`; never from the backend.
 */
export type CoinGrantFailure =
  | { kind: 'validation'; fields: readonly CoinGrantField[] }
  | { kind: Exclude<CoinGrantFailureKind, 'validation'> };

export type CoinGrantFailureKind =
  | 'validation'
  | 'archived'
  | 'noEligible'
  | 'amountLimit'
  | 'overflow'
  | 'debitDisabled'
  | 'targetNotAllowed'
  | 'tooManyStudents'
  | 'idConflict'
  | 'forbidden'
  | 'session'
  | 'disabled'
  | 'retry';

/** Codes of the Accounting error catalog. */
const FAILURE_BY_CODE: Readonly<Record<string, Exclude<CoinGrantFailureKind, 'validation'>>> = {
  ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED: 'archived',
  ACCOUNTING_COIN_GRANT_ID_CONFLICT: 'idConflict',
  ACCOUNTING_COIN_GRANT_NO_ELIGIBLE_STUDENTS: 'noEligible',
  ACCOUNTING_COIN_GRANT_AMOUNT_LIMIT_EXCEEDED: 'amountLimit',
  ACCOUNTING_COIN_GRANT_BALANCE_OVERFLOW: 'overflow',
  ACCOUNTING_COIN_GRANT_DEBIT_DISABLED: 'debitDisabled',
  ACCOUNTING_COIN_GRANT_TARGET_NOT_ALLOWED: 'targetNotAllowed',
  ACCOUNTING_COIN_GRANT_TOO_MANY_STUDENTS: 'tooManyStudents',
};

const FIELD_BY_WIRE: Readonly<Record<string, CoinGrantField>> = {
  amount: 'amount',
  concept: 'concept',
  reason: 'reason',
  student_ids: 'students',
  studentIds: 'students',
  target: 'students',
};

/**
 * `code` and field errors of a failure. An Accounting error arrives today as an
 * `HttpErrorResponse` with the raw body (see `accounting-error.ts`); once the auth interceptor
 * recognises the common contract it arrives as an `ApiError`. Both are read.
 */
function contractOf(error: unknown): { code: string | null; fields: readonly unknown[] } {
  if (error instanceof ApiError) return { code: error.code, fields: error.errors };
  if (error instanceof HttpErrorResponse && isRecord(error.error)) {
    const body = error.error;
    return {
      code: typeof body['code'] === 'string' ? body['code'] : null,
      fields: Array.isArray(body['errors']) ? body['errors'] : [],
    };
  }
  return { code: null, fields: [] };
}

/** The `code` of an Accounting failure, whichever shape it arrived in; null without one. */
export function accountingErrorCode(error: unknown): string | null {
  return contractOf(error).code;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null;
}

/** Reads a failed adjustment by its `code`, then by its status; never by its message. */
export function toCoinGrantFailure(error: unknown): CoinGrantFailure {
  const { code, fields: wire } = contractOf(error);
  const known = code ? FAILURE_BY_CODE[code] : undefined;
  if (known) return { kind: known };
  const status = httpStatusOf(error);
  if (status === 400 || code === 'VALIDATION_ERROR') {
    const fields = new Set<CoinGrantField>();
    for (const item of wire) {
      const field = isRecord(item) && typeof item['field'] === 'string' ? item['field'] : '';
      if (FIELD_BY_WIRE[field]) fields.add(FIELD_BY_WIRE[field]);
    }
    return { kind: 'validation', fields: [...fields] };
  }
  if (status === 401) return { kind: 'session' };
  if (status === 403) return { kind: 'forbidden' };
  if (status === 404) return { kind: 'disabled' };
  return { kind: 'retry' };
}

/** A failure after which the same grant id must be sent again; only a conflict needs a new one. */
export function keepsGrantId(failure: CoinGrantFailure): boolean {
  return failure.kind !== 'idConflict';
}

/** The policy changed under the panel: read it again so the form shows what holds now. */
export function needsFreshPolicy(failure: CoinGrantFailure): boolean {
  return ['amountLimit', 'debitDisabled', 'targetNotAllowed', 'tooManyStudents'].includes(
    failure.kind,
  );
}
